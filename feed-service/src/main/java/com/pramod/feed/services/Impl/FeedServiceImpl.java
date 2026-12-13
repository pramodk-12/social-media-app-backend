package com.pramod.feed.services.Impl;

import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.events.PostDeletedEvent;
import com.pramod.common.pagination.CursorPage;
import com.pramod.common.pagination.KeysetPagination;
import com.pramod.feed.dto.FeedItemResponse;
import com.pramod.feed.entities.FeedEntity;
import com.pramod.feed.entities.FollowCache;
import com.pramod.feed.repositories.FeedRepository;
import com.pramod.feed.repositories.FollowCacheRepository;
import com.pramod.feed.services.FeedService;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Collections;
import java.util.List;

@Service
public class FeedServiceImpl implements FeedService {
    private final FeedRepository feedRepository;
    private final FollowCacheRepository followCacheRepository;
    private final MongoOperations mongo;

    // Feed rows written per post. Fan-out on write costs O(followers): this shows how skewed that is,
    // and is the number that decides when large accounts need fan-out on read instead (Phase 8)
    private final DistributionSummary fanOutSize;

    public FeedServiceImpl(FeedRepository feedRepository,
                           FollowCacheRepository followCacheRepository,
                           MongoOperations mongo,
                           MeterRegistry meterRegistry) {
        this.feedRepository = feedRepository;
        this.followCacheRepository = followCacheRepository;
        this.mongo = mongo;
        this.fanOutSize = DistributionSummary.builder("feed.fanout.size")
                .description("Followers a new post was copied to")
                .baseUnit("feeds")
                .publishPercentileHistogram()
                .register(meterRegistry);
    }

    @Override
    public void processPost(PostCreatedEvent event) {

        // 1. Get followers
        List<String> followers = followCacheRepository
                .findByUserId(event.getUserId())
                .map(FollowCache::getFollowers)
                .orElse(Collections.emptyList());

        // The event carries an ISO-8601 string; store a real date so Mongo sorts it as time
        Instant postedAt = Instant.parse(event.getCreatedAt());

        // 2. Create feed entries
        List<FeedEntity> feeds = followers.stream()
                .map(followerId -> {
                    FeedEntity feed = new FeedEntity();
                    feed.setUserId(followerId);
                    feed.setPostId(event.getPostId());
                    feed.setAuthorId(event.getUserId());
                    feed.setCaption(event.getCaption());
                    feed.setCreatedAt(postedAt);
                    return feed;
                })
                .toList();

        // 3. Batch insert
        feedRepository.saveAll(feeds);
        fanOutSize.record(feeds.size());
    }

    /** One delete for every follower's copy, through the postId index. */
    @Override
    public void removePost(PostDeletedEvent event) {
        feedRepository.deleteByPostId(event.getPostId());
    }

    @Override
    public CursorPage<FeedItemResponse> getFeed(String userId, String cursor, int limit) {
        return KeysetPagination.newestFirst(mongo, FeedEntity.class,
                        Criteria.where("userId").is(userId), cursor, limit)
                .map(FeedItemResponse::from);
    }
}
