package com.pramod.feed.kafka;

import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.FollowDeletedEvent;
import com.pramod.common.events.Topics;
import com.pramod.feed.entities.FollowCache;
import com.pramod.feed.repositories.FollowCacheRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.ArrayList;

/**
 * follow.events, keyed by the followed user: every change to one user's follower list arrives on one
 * partition, in order, and is applied by one thread. The read-modify-write below would lose updates
 * if two threads changed the same list at once; atomic updates replace it in Phase 6.
 */
@Component
@RequiredArgsConstructor
@KafkaListener(topics = Topics.FOLLOW_EVENTS, groupId = "feed-service-group")
public class FollowConsumer {

    private final FollowCacheRepository followCacheRepository;

    @KafkaHandler
    public void handleFollowCreated(FollowCreatedEvent event) {

        FollowCache cache = followCacheRepository
                .findByUserId(event.getFollowingId())
                .orElseGet(() -> {
                    FollowCache fc = new FollowCache();
                    fc.setUserId(event.getFollowingId());
                    fc.setFollowers(new ArrayList<>());
                    return fc;
                });

        cache.getFollowers().add(event.getFollowerId());

        followCacheRepository.save(cache);
    }

    @KafkaHandler
    public void handleFollowDeleted(FollowDeletedEvent event) {

        followCacheRepository.findByUserId(event.getFollowingId())
                .ifPresent(cache -> {
                    cache.getFollowers().remove(event.getFollowerId());
                    followCacheRepository.save(cache);
                });
    }

    @KafkaHandler(isDefault = true)
    public void ignore(Object event) {
        // Not for this service
    }
}
