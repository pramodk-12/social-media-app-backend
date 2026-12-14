package com.pramod.feed.graph;

import com.pramod.feed.cache.RedisBreaker;
import com.pramod.common.time.Timestamps;
import com.pramod.feed.config.FeedProperties;
import com.pramod.feed.entities.Author;
import com.pramod.feed.entities.FollowEdge;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Which authors are celebrities, and which celebrities each user follows.
 * <p>
 * <b>Why celebrities are special.</b> Fan-out on write costs one write per follower per post. For
 * most authors that is cheap and makes reads trivial. For an account with millions of followers one
 * post means millions of writes, holding up every other author's posts on its Kafka partition while
 * they run. So above feed.celebrity-threshold followers, posts are written once, to the author's own
 * timeline, and merged into each follower's feed when they read it (fan-out on read).
 * <p>
 * <b>"Celebrities I follow" is cached, and the hard part is knowing when it changed.</b> It is read on
 * every feed page and changes rarely: when the user follows or unfollows someone, or when an author
 * they follow becomes a celebrity. Deleting the cached value on change has a race: a reader that read
 * MongoDB just before the change writes its stale answer back just after the delete. So each cached
 * value records the versions it was computed from instead, and is used only while they are current:
 * <ul>
 *   <li>a global version, incremented when any author is promoted (rare; every value recomputes once);</li>
 *   <li>a per-user version, a new random token on each follow or unfollow by that user.</li>
 * </ul>
 * A reader reads the versions before MongoDB, so a change made during its read leaves it holding old
 * versions, and what it writes is ignored by the next read.
 */
@Slf4j
@Component
public class Celebrities {

    static final String GLOBAL_VERSION = "feed:celebs:version";

    private final MongoOperations mongo;
    private final StringRedisTemplate redis;
    private final FeedProperties properties;
    private final Counter promotions;
    private final MeterRegistry meterRegistry;
    private final RedisBreaker redisBreaker;

    public Celebrities(MongoOperations mongo, StringRedisTemplate redis, FeedProperties properties,
                       MeterRegistry meterRegistry, RedisBreaker redisBreaker) {
        this.redisBreaker = redisBreaker;
        this.mongo = mongo;
        this.redis = redis;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
        this.promotions = Counter.builder("feed.celebrity.promotions")
                .description("Authors who reached the celebrity threshold, whose posts are no longer fanned out")
                .register(meterRegistry);
    }

    static String followedKey(String userId) {
        return "feed:celebs:" + userId;
    }

    static String userVersionKey(String userId) {
        return "feed:celebs:v:" + userId;
    }

    /**
     * Whether this author's posts skip fan-out. Counts followers only up to the threshold, an index
     * range of at most that many entries, and only until the author is promoted; after that one
     * lookup by id answers.
     */
    public boolean isCelebrity(String authorId) {
        Author author = mongo.findById(authorId, Author.class);
        if (author != null && author.isCelebrity()) {
            return true;
        }
        Query followers = query(where("authorId").is(authorId)).limit(properties.celebrityThreshold());
        if (mongo.count(followers, FollowEdge.class) < properties.celebrityThreshold()) {
            return false;
        }
        promote(authorId);
        return true;
    }

    private void promote(String authorId) {
        mongo.upsert(query(where("id").is(authorId)),
                new Update().set("celebrity", true).setOnInsert("celebritySince", Timestamps.now()), Author.class);
        // After the write: a reader that sees the new version also sees the promotion. Not
        // best-effort: without it, followers' feeds would miss this author's posts until their
        // cached values expired, so a failure fails the event and it is retried
        redis.opsForValue().increment(GLOBAL_VERSION);
        promotions.increment();
        log.info("Author {} reached {} followers: posts are now read from their own timeline", authorId,
                properties.celebrityThreshold());
    }

    /** The celebrities this user follows, whose timelines their feed is merged with. */
    public List<String> followedBy(String userId) {
        List<String> versions;
        try {
            versions = redisBreaker.call(() -> redis.opsForValue().multiGet(List.of(GLOBAL_VERSION, userVersionKey(userId), followedKey(userId))));
        } catch (DataAccessException e) {
            RedisBreaker.logFailure(log, "Celebrity cache unavailable, reading MongoDB", e);
            return fromMongo(userId);
        }
        String current = version(versions.get(0)) + "|" + version(versions.get(1)) + "|";
        String cached = versions.get(2);
        if (cached != null && cached.startsWith(current)) {
            return parse(cached.substring(current.length()));
        }

        List<String> celebrities = fromMongo(userId);
        try {
            redisBreaker.run(() -> redis.opsForValue().set(followedKey(userId), current + String.join(",", celebrities), properties.celebritiesTtl()));
        } catch (DataAccessException e) {
            RedisBreaker.logFailure(log, "Could not cache the celebrities followed by " + userId, e);
        }
        return celebrities;
    }

    /**
     * Called after a follow or unfollow by this user has been written to MongoDB. Best-effort: if it
     * fails, the cached value is at most feed.celebrities-ttl old, which bounds the harm.
     */
    public void followsChanged(String followerId) {
        try {
            redis.opsForValue().set(userVersionKey(followerId), UUID.randomUUID().toString(),
                    properties.celebritiesTtl().multipliedBy(2));
        } catch (DataAccessException e) {
            log.warn("Could not invalidate the celebrities followed by {}: {}", followerId, e.toString());
            Counter.builder("feed.cache.invalidation.failures")
                    .description("Cache invalidations that failed; the stale value expires on its own")
                    .register(meterRegistry)
                    .increment();
        }
    }

    private List<String> fromMongo(String userId) {
        Query following = query(where("followerId").is(userId));
        following.fields().include("authorId");
        List<String> authorIds = mongo.find(following, FollowEdge.class).stream().map(FollowEdge::getAuthorId).toList();
        if (authorIds.isEmpty()) {
            return List.of();
        }
        Query celebrities = query(where("id").in(authorIds).and("celebrity").is(true));
        celebrities.fields().include("id");
        return mongo.find(celebrities, Author.class).stream().map(Author::getId).sorted().toList();
    }

    private static String version(String value) {
        return value == null ? "-" : value;
    }

    private static List<String> parse(String ids) {
        return ids.isEmpty() ? List.of() : Arrays.asList(ids.split(","));
    }
}
