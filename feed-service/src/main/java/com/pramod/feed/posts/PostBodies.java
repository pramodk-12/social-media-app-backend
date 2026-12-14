package com.pramod.feed.posts;

import com.pramod.feed.cache.RedisBreaker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pramod.feed.config.FeedProperties;
import com.pramod.feed.dto.FeedItemResponse;
import com.pramod.feed.entities.FeedPost;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.dao.DataAccessException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.types.Expiration;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Turns a page of post ids into posts: cache-aside over {@link FeedPost}, one MGET per page.
 * <p>
 * Posts never change, which makes this the easy kind of cache: nothing to invalidate on update, only
 * on delete. A deleted post is cached as {@link #GONE} rather than dropped from the cache, so that
 * <ul>
 *   <li>feeds that still list it (Redis timelines are cleaned lazily) don't send every read of it to
 *       MongoDB, which is the "cache penetration" problem, and</li>
 *   <li>a read that found the post in MongoDB just before the delete cannot put it back: readers fill
 *       the cache only where nothing is cached (SET NX), and the delete overwrites unconditionally.</li>
 * </ul>
 */
@Slf4j
@Component
public class PostBodies {

    static final String GONE = "";

    private final StringRedisTemplate redis;
    private final MongoOperations mongo;
    private final ObjectMapper objectMapper;
    private final FeedProperties properties;
    private final Counter hits;
    private final Counter misses;
    private final RedisBreaker redisBreaker;

    public PostBodies(StringRedisTemplate redis, MongoOperations mongo, ObjectMapper objectMapper,
                      FeedProperties properties, MeterRegistry meterRegistry, RedisBreaker redisBreaker) {
        this.redisBreaker = redisBreaker;
        this.redis = redis;
        this.mongo = mongo;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.hits = lookups(meterRegistry, "hit");
        this.misses = lookups(meterRegistry, "miss");
    }

    public static String key(String postId) {
        return "feed:post:" + postId;
    }

    /** The posts that exist, by id. Ids missing from the result were deleted. */
    public Map<String, FeedItemResponse> find(List<String> postIds) {
        Map<String, FeedItemResponse> found = new HashMap<>();
        if (postIds.isEmpty()) {
            return found;
        }
        List<String> missing = new ArrayList<>();
        boolean cacheUp = true;

        try {
            List<String> cached = redisBreaker.call(() -> redis.opsForValue().multiGet(postIds.stream().map(PostBodies::key).toList()));
            for (int i = 0; i < postIds.size(); i++) {
                String value = cached == null ? null : cached.get(i);
                if (value == null) {
                    missing.add(postIds.get(i));
                } else if (!GONE.equals(value)) {
                    found.put(postIds.get(i), decode(postIds.get(i), value));
                }
            }
        } catch (DataAccessException e) {
            RedisBreaker.logFailure(log, "Post cache unavailable, reading posts from MongoDB", e);
            cacheUp = false;
            missing = postIds;
        }
        hits.increment(postIds.size() - missing.size());
        misses.increment(missing.size());
        if (missing.isEmpty()) {
            return found;
        }

        Map<String, FeedPost> loaded = load(missing);
        Map<String, String> fill = new LinkedHashMap<>();
        for (String postId : missing) {
            FeedPost post = loaded.get(postId);
            if (post != null) {
                FeedItemResponse item = toItem(post);
                found.put(postId, item);
                fill.put(postId, encode(item));
            } else {
                fill.put(postId, GONE);
            }
        }
        if (cacheUp) {
            fillIfAbsent(fill);
        }
        return found;
    }

    /**
     * Marks a deleted post as gone, overwriting whatever is cached. Not best-effort: a post left in
     * the cache would stay visible in feeds until it expired, so a failure here fails the event, which
     * is retried until Redis is back.
     */
    public void markDeleted(String postId) {
        redis.opsForValue().set(key(postId), GONE, properties.postTtl());
    }

    private Map<String, FeedPost> load(List<String> postIds) {
        Map<String, FeedPost> loaded = new HashMap<>();
        mongo.find(query(where("id").in(postIds)), FeedPost.class).forEach(p -> loaded.put(p.getId(), p));
        if (loaded.size() < postIds.size()) {
            backfillFromLegacyFeedRows(postIds.stream().filter(id -> !loaded.containsKey(id)).toList(), loaded);
        }
        return loaded;
    }

    /**
     * Posts fanned out before Phase 8 have no FeedPost: their content lives only in the feed rows of
     * that time, which carried a copy of the caption. The first read of such a post saves it as a
     * FeedPost, so the old rows are needed once, and a migration of every old post is not needed at
     * all. Lazy, so it costs nothing for posts nobody reads again.
     */
    private void backfillFromLegacyFeedRows(List<String> postIds, Map<String, FeedPost> loaded) {
        for (Document row : mongo.find(query(where("postId").in(postIds).and("caption").exists(true)), Document.class, "feeds")) {
            String postId = row.getString("postId");
            if (loaded.containsKey(postId)) {
                continue;
            }
            FeedPost post = new FeedPost(postId, row.getString("authorId"), row.getString("caption"),
                    row.getDate("createdAt").toInstant());
            mongo.upsert(query(where("id").is(postId)), new Update()
                    .setOnInsert("authorId", post.getAuthorId())
                    .setOnInsert("caption", post.getCaption())
                    .setOnInsert("createdAt", post.getCreatedAt()), FeedPost.class);
            loaded.put(postId, post);
        }
    }

    private void fillIfAbsent(Map<String, String> values) {
        try {
            Expiration ttl = Expiration.from(properties.postTtl());
            redisBreaker.run(() -> redis.executePipelined((RedisCallback<Object>) connection -> {
                values.forEach((postId, value) -> connection.stringCommands().set(
                        key(postId).getBytes(StandardCharsets.UTF_8), value.getBytes(StandardCharsets.UTF_8),
                        ttl, RedisStringCommands.SetOption.ifAbsent()));
                return null;
            }));
        } catch (DataAccessException e) {
            RedisBreaker.logFailure(log, "Could not fill the post cache", e);
        }
    }

    private static FeedItemResponse toItem(FeedPost post) {
        return FeedItemResponse.of(post.getId(), post.getAuthorId(), post.getCaption(), post.getCreatedAt());
    }

    private String encode(FeedItemResponse item) {
        try {
            return objectMapper.writeValueAsString(new Cached(item.authorId(), item.caption(), item.createdAt().toEpochMilli()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private FeedItemResponse decode(String postId, String value) {
        try {
            Cached cached = objectMapper.readValue(value, Cached.class);
            return FeedItemResponse.of(postId, cached.authorId(), cached.caption(), Instant.ofEpochMilli(cached.createdAt()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unreadable cached post " + postId, e);
        }
    }

    private static Counter lookups(MeterRegistry meterRegistry, String result) {
        return Counter.builder("feed.post.cache.lookups")
                .description("Posts looked up in the Redis post cache, by result: hit or miss (read from MongoDB)")
                .tag("result", result)
                .register(meterRegistry);
    }

    /** What the cache stores: short field names would save little, readable ones help debugging. */
    record Cached(String authorId, String caption, long createdAt) {
    }
}
