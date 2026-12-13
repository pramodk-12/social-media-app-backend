package com.pramod.feed.services.Impl;

import com.mongodb.bulk.BulkWriteResult;
import com.mongodb.client.result.UpdateResult;
import com.pramod.common.consumer.ConsumedEvents;
import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.FollowDeletedEvent;
import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.events.PostDeletedEvent;
import com.pramod.common.pagination.CursorPage;
import com.pramod.common.pagination.KeysetPagination;
import com.pramod.common.time.Timestamps;
import com.pramod.feed.dto.FeedItemResponse;
import com.pramod.feed.entities.DeletedPost;
import com.pramod.feed.entities.FeedEntity;
import com.pramod.feed.entities.FollowCache;
import com.pramod.feed.repositories.FeedRepository;
import com.pramod.feed.repositories.FollowCacheRepository;
import com.pramod.feed.services.FeedService;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.data.mongodb.core.BulkOperations;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Collections;
import java.util.List;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Every write here is safe to repeat, because Kafka delivers at least once: each is an upsert or
 * update keyed by what the event is about, so a second delivery finds the work already done.
 */
@Service
public class FeedServiceImpl implements FeedService {
    private final FeedRepository feedRepository;
    private final FollowCacheRepository followCacheRepository;
    private final MongoOperations mongo;
    private final ConsumedEvents consumedEvents;

    // Feed rows written per post. Fan-out on write costs O(followers): this shows how skewed that is,
    // and is the number that decides when large accounts need fan-out on read instead (Phase 8)
    private final DistributionSummary fanOutSize;

    public FeedServiceImpl(FeedRepository feedRepository,
                           FollowCacheRepository followCacheRepository,
                           MongoOperations mongo,
                           ConsumedEvents consumedEvents,
                           MeterRegistry meterRegistry) {
        this.feedRepository = feedRepository;
        this.followCacheRepository = followCacheRepository;
        this.mongo = mongo;
        this.consumedEvents = consumedEvents;
        this.fanOutSize = DistributionSummary.builder("feed.fanout.size")
                .description("Followers a new post was copied to")
                .baseUnit("feeds")
                .publishPercentileHistogram()
                .register(meterRegistry);
    }

    /**
     * One upsert per follower, keyed by (post, follower) and sent as one unordered batch. A repeat
     * delivery matches every copy and inserts none; a delivery that crashed half-way through is
     * completed by the retry, without duplicating the half that was written.
     */
    @Override
    public void processPost(PostCreatedEvent event) {
        if (mongo.exists(query(where("_id").is(event.getPostId())), DeletedPost.class)) {
            consumedEvents.stale(event);
            return;
        }

        List<String> followers = followCacheRepository
                .findByUserId(event.getUserId())
                .map(FollowCache::getFollowers)
                .orElse(Collections.emptyList());

        // The event carries an ISO-8601 string; store a real date so Mongo sorts it as time
        Instant postedAt = Instant.parse(event.getCreatedAt());
        if (followers.isEmpty()) {
            fanOutSize.record(0);
            return;
        }

        BulkOperations copies = mongo.bulkOps(BulkOperations.BulkMode.UNORDERED, FeedEntity.class);
        for (String followerId : followers) {
            copies.upsert(query(where("postId").is(event.getPostId()).and("userId").is(followerId)),
                    new Update()
                            .setOnInsert("authorId", event.getUserId())
                            .setOnInsert("caption", event.getCaption())
                            .setOnInsert("createdAt", postedAt));
        }
        BulkWriteResult result = copies.execute();

        int written = result.getUpserts().size();
        if (written == 0) {
            consumedEvents.duplicate(event);
        } else {
            fanOutSize.record(written);
        }
    }

    /**
     * The tombstone goes first: if the delete of the feed rows then fails and is retried, a stale
     * create can already no longer bring them back.
     */
    @Override
    public void removePost(PostDeletedEvent event) {
        UpdateResult tombstone = mongo.upsert(query(where("_id").is(event.getPostId())),
                new Update().setOnInsert("deletedAt", Timestamps.now()), DeletedPost.class);
        long removed = feedRepository.deleteByPostId(event.getPostId());
        if (tombstone.getUpsertedId() == null && removed == 0) {
            consumedEvents.duplicate(event);
        }
    }

    /**
     * Atomic on the server: $addToSet adds the follower only if absent, and upsert creates the
     * author's entry on the first follow. The read-modify-save it replaces could add a follower
     * twice on redelivery, and lose one when two followers of an author were applied at once.
     */
    @Override
    public void addFollower(FollowCreatedEvent event) {
        UpdateResult result = mongo.upsert(followersOf(event.getFollowingId()),
                new Update().addToSet("followers", event.getFollowerId()), FollowCache.class);
        if (result.getModifiedCount() == 0 && result.getUpsertedId() == null) {
            consumedEvents.duplicate(event);
        }
    }

    @Override
    public void removeFollower(FollowDeletedEvent event) {
        UpdateResult result = mongo.updateFirst(followersOf(event.getFollowingId()),
                new Update().pull("followers", event.getFollowerId()), FollowCache.class);
        if (result.getModifiedCount() == 0) {
            consumedEvents.duplicate(event);
        }
    }

    private static Query followersOf(String authorId) {
        return query(where("userId").is(authorId));
    }

    @Override
    public CursorPage<FeedItemResponse> getFeed(String userId, String cursor, int limit) {
        return KeysetPagination.newestFirst(mongo, FeedEntity.class,
                        Criteria.where("userId").is(userId), cursor, limit)
                .map(FeedItemResponse::from);
    }
}
