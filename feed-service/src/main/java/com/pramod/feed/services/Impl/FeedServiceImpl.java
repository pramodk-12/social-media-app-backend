package com.pramod.feed.services.Impl;

import com.pramod.feed.cache.RedisBreaker;
import com.pramod.feed.dto.PostStatsResponse;
import com.pramod.feed.posts.PostStats;
import com.mongodb.bulk.BulkWriteResult;
import com.mongodb.client.result.DeleteResult;
import com.mongodb.client.result.UpdateResult;
import com.pramod.common.consumer.ConsumedEvents;
import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.FollowDeletedEvent;
import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.events.PostDeletedEvent;
import com.pramod.common.pagination.Cursor;
import com.pramod.common.pagination.CursorPage;
import com.pramod.common.time.Timestamps;
import com.pramod.feed.dto.FeedItemResponse;
import com.pramod.feed.entities.DeletedPost;
import com.pramod.feed.entities.FeedEntity;
import com.pramod.feed.entities.FeedPost;
import com.pramod.feed.entities.FollowEdge;
import com.pramod.feed.graph.Celebrities;
import com.pramod.feed.posts.PostBodies;
import com.pramod.feed.repositories.FeedRepository;
import com.pramod.feed.services.FeedService;
import com.pramod.feed.timeline.TimelineCache;
import com.pramod.feed.timeline.TimelineEntry;
import com.pramod.feed.timeline.TimelineMerge;
import com.pramod.feed.timeline.Timelines;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.data.mongodb.core.BulkOperations;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Hybrid fan-out. A post by an ordinary author is copied to each follower's timeline when it is
 * posted (fan-out on write: cheap reads); a celebrity's post is written once, to their own timeline,
 * and merged into followers' feeds when they read them (fan-out on read: cheap writes). See
 * Celebrities for where the line is drawn and why.
 * <p>
 * Every event write here is safe to repeat, because Kafka delivers at least once: each is an upsert,
 * a ZADD or a delete keyed by what the event is about, so a second delivery finds the work done.
 * MongoDB is written before Redis, so a retry after a Redis failure finds MongoDB done and finishes
 * Redis; Redis failures on this path fail the event (a transient failure, retried until Redis is
 * back), because a post missing from a cached timeline would stay missing until the cache expired.
 */
@Service
public class FeedServiceImpl implements FeedService {

    private static final int FAN_OUT_BATCH = 1_000;

    private final FeedRepository feedRepository;
    private final MongoOperations mongo;
    private final ConsumedEvents consumedEvents;
    private final TimelineCache timelineCache;
    private final Timelines timelines;
    private final PostBodies postBodies;
    private final Celebrities celebrities;
    private final PostStats postStats;
    private final RedisBreaker redisBreaker;

    // Feed rows written per post. Fan-out on write costs O(followers): this shows how skewed that
    // is, and is what feed.celebrity-threshold caps
    private final DistributionSummary fanOutSize;
    private final Counter celebrityPosts;

    public FeedServiceImpl(FeedRepository feedRepository,
                           MongoOperations mongo,
                           ConsumedEvents consumedEvents,
                           TimelineCache timelineCache,
                           Timelines timelines,
                           PostBodies postBodies,
                           Celebrities celebrities,
                           PostStats postStats,
                           RedisBreaker redisBreaker,
                           MeterRegistry meterRegistry) {
        this.postStats = postStats;
        this.redisBreaker = redisBreaker;
        this.feedRepository = feedRepository;
        this.mongo = mongo;
        this.consumedEvents = consumedEvents;
        this.timelineCache = timelineCache;
        this.timelines = timelines;
        this.postBodies = postBodies;
        this.celebrities = celebrities;
        this.fanOutSize = DistributionSummary.builder("feed.fanout.size")
                .description("Followers a new post was copied to")
                .baseUnit("feeds")
                .publishPercentileHistogram()
                .register(meterRegistry);
        this.celebrityPosts = Counter.builder("feed.celebrity.posts")
                .description("Posts not fanned out because their author is a celebrity; read from the author's timeline instead")
                .register(meterRegistry);
    }

    /**
     * The post's content is saved first, once; then its id goes either to every follower's timeline
     * or, for a celebrity, to the author's own. Content before ids: a timeline never lists a post
     * whose content is not there yet.
     */
    @Override
    public void processPost(PostCreatedEvent event) {
        if (mongo.exists(query(where("_id").is(event.getPostId())), DeletedPost.class)) {
            consumedEvents.stale(event);
            return;
        }

        // The event carries an ISO-8601 string; store a real date so Mongo sorts it as time. Millis:
        // what MongoDB stores and Redis scores, so every copy of the timeline has the same order
        Instant postedAt = Instant.parse(event.getCreatedAt()).truncatedTo(ChronoUnit.MILLIS);
        UpdateResult saved = mongo.upsert(query(where("id").is(event.getPostId())), new Update()
                .setOnInsert("authorId", event.getUserId())
                .setOnInsert("caption", event.getCaption())
                .setOnInsert("createdAt", postedAt), FeedPost.class);
        boolean firstDelivery = saved.getUpsertedId() != null;
        TimelineEntry entry = TimelineEntry.of(event.getPostId(), postedAt);

        if (celebrities.isCelebrity(event.getUserId())) {
            timelineCache.addToAll(List.of(TimelineCache.author(event.getUserId())), entry);
            if (firstDelivery) {
                celebrityPosts.increment();
            } else {
                consumedEvents.duplicate(event);
            }
            return;
        }

        int written = fanOut(event.getUserId(), entry, postedAt);
        if (written == 0 && !firstDelivery) {
            consumedEvents.duplicate(event);
        } else {
            fanOutSize.record(written);
        }
    }

    /**
     * Streams the author's followers from the index in batches, so memory stays flat however many
     * there are. Each batch is one unordered bulk upsert keyed by (post, follower), then one Redis
     * pipeline: a repeat delivery matches every row and inserts none, and a delivery that crashed
     * half-way through is completed by the retry without duplicating the half that was written.
     *
     * @return feed rows inserted (0 on a repeat delivery)
     */
    private int fanOut(String authorId, TimelineEntry entry, Instant postedAt) {
        Query followers = query(where("authorId").is(authorId));
        followers.fields().include("followerId");
        int written = 0;
        try (Stream<FollowEdge> edges = mongo.stream(followers, FollowEdge.class)) {
            Iterator<FollowEdge> it = edges.iterator();
            List<String> batch = new ArrayList<>(FAN_OUT_BATCH);
            while (it.hasNext()) {
                batch.add(it.next().getFollowerId());
                if (batch.size() == FAN_OUT_BATCH || !it.hasNext()) {
                    written += writeBatch(batch, authorId, entry, postedAt);
                    batch.clear();
                }
            }
        }
        return written;
    }

    private int writeBatch(List<String> followerIds, String authorId, TimelineEntry entry, Instant postedAt) {
        BulkOperations copies = mongo.bulkOps(BulkOperations.BulkMode.UNORDERED, FeedEntity.class);
        for (String followerId : followerIds) {
            copies.upsert(query(where("postId").is(entry.postId()).and("userId").is(followerId)),
                    new Update().setOnInsert("authorId", authorId).setOnInsert("createdAt", postedAt));
        }
        BulkWriteResult result = copies.execute();
        timelineCache.addToAll(followerIds.stream().map(TimelineCache::home).toList(), entry);
        return result.getUpserts().size();
    }

    /**
     * The tombstone goes first: if what follows fails and is retried, a stale create can already no
     * longer bring the post back. Followers' Redis timelines are not touched (that would be a second
     * fan-out): the post is marked gone in the post cache, so reads skip it and drop it as they go.
     */
    @Override
    public void removePost(PostDeletedEvent event) {
        UpdateResult tombstone = mongo.upsert(query(where("_id").is(event.getPostId())),
                new Update().setOnInsert("deletedAt", Timestamps.now()), DeletedPost.class);
        long removed = feedRepository.deleteByPostId(event.getPostId());
        DeleteResult content = mongo.remove(query(where("id").is(event.getPostId())), FeedPost.class);
        postBodies.markDeleted(event.getPostId());
        timelineCache.remove(List.of(TimelineCache.author(event.getUserId())), List.of(event.getPostId()));
        if (tombstone.getUpsertedId() == null && removed == 0 && content.getDeletedCount() == 0) {
            consumedEvents.duplicate(event);
        }
    }

    @Override
    public void addFollower(FollowCreatedEvent event) {
        UpdateResult result = mongo.upsert(edge(event.getFollowingId(), event.getFollowerId()),
                new Update().setOnInsert("createdAt", Timestamps.now()), FollowEdge.class);
        celebrities.followsChanged(event.getFollowerId());
        if (result.getUpsertedId() == null) {
            consumedEvents.duplicate(event);
        }
    }

    @Override
    public void removeFollower(FollowDeletedEvent event) {
        DeleteResult result = mongo.remove(edge(event.getFollowingId(), event.getFollowerId()), FollowEdge.class);
        celebrities.followsChanged(event.getFollowerId());
        if (result.getDeletedCount() == 0) {
            consumedEvents.duplicate(event);
        }
    }

    private static Query edge(String authorId, String followerId) {
        return query(where("authorId").is(authorId).and("followerId").is(followerId));
    }

    /**
     * One page: the newest limit + 1 entries of the merged timelines (the extra one says whether
     * there is a next page), then their content. A post deleted since it was listed is skipped and
     * removed from the timelines it was found in, so a page can hold fewer than limit items; the
     * cursor still moves past it.
     */
    @Override
    public CursorPage<FeedItemResponse> getFeed(String userId, String cursor, int limit) {
        Cursor after = cursor == null ? null : Cursor.decode(cursor);

        List<Timelines.Source> sources = new ArrayList<>();
        sources.add(Timelines.Source.forUser(userId));
        celebrities.followedBy(userId).forEach(authorId -> sources.add(Timelines.Source.forAuthor(authorId)));

        List<TimelineEntry> merged = TimelineMerge.newest(timelines.read(sources, after, limit + 1), limit + 1);
        boolean more = merged.size() > limit;
        List<TimelineEntry> page = more ? merged.subList(0, limit) : merged;

        Map<String, FeedItemResponse> posts = postBodies.find(page.stream().map(TimelineEntry::postId).toList());
        List<FeedItemResponse> items = new ArrayList<>();
        List<String> gone = new ArrayList<>();
        for (TimelineEntry entry : page) {
            FeedItemResponse post = posts.get(entry.postId());
            if (post != null) {
                items.add(post);
            } else {
                gone.add(entry.postId());
            }
        }
        dropFromTimelines(sources, gone);
        items = withCounts(items, userId);

        String next = more ? page.get(page.size() - 1).toCursor().encode() : null;
        return new CursorPage<>(items, next);
    }

    /**
     * Adds each item's like and comment counts, as the reader sees them, from post-service. If it
     * cannot answer in time the page is served without them (null counts): a feed is still useful
     * without numbers, and an error page is not (see PostStats).
     */
    private List<FeedItemResponse> withCounts(List<FeedItemResponse> items, String viewerId) {
        Map<String, PostStatsResponse> stats = postStats.find(items.stream().map(FeedItemResponse::postId).toList(), viewerId);
        if (stats.isEmpty()) {
            return items;
        }
        return items.stream().map(item -> {
            PostStatsResponse counts = stats.get(item.postId());
            return counts == null ? item : item.withStats(counts);
        }).toList();
    }

    private void dropFromTimelines(List<Timelines.Source> sources, List<String> postIds) {
        try {
            redisBreaker.run(() -> timelineCache.remove(sources.stream().map(Timelines.Source::key).toList(), postIds));
        } catch (org.springframework.dao.DataAccessException e) {
            // Harmless: the post cache keeps hiding them until the timelines expire
        }
    }
}
