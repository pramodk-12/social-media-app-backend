package com.pramod.feed.services.Impl;

import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.pagination.CursorPage;
import com.pramod.common.pagination.KeysetPagination;
import com.pramod.feed.dto.FeedItemResponse;
import com.pramod.feed.entities.FeedEntity;
import com.pramod.feed.entities.FollowCache;
import com.pramod.feed.repositories.FeedRepository;
import com.pramod.feed.repositories.FollowCacheRepository;
import com.pramod.feed.services.FeedService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Collections;
import java.util.List;

@Service
@RequiredArgsConstructor
public class FeedServiceImpl implements FeedService {
    private final FeedRepository feedRepository;
    private final FollowCacheRepository followCacheRepository;
    private final MongoOperations mongo;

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
    }

    @Override
    public CursorPage<FeedItemResponse> getFeed(String userId, String cursor, int limit) {
        return KeysetPagination.newestFirst(mongo, FeedEntity.class,
                        Criteria.where("userId").is(userId), cursor, limit)
                .map(FeedItemResponse::from);
    }
}
