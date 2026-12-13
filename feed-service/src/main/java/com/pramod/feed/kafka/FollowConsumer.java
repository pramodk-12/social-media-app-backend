package com.pramod.feed.kafka;

import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.FollowDeletedEvent;
import com.pramod.common.events.Topics;
import com.pramod.feed.services.FeedService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * follow.events, keyed by the followed user: every change to one user's follower list arrives on one
 * partition, in order. The updates themselves are atomic, so they stay correct even when two
 * consumers briefly process the same partition during a rebalance.
 */
@Component
@RequiredArgsConstructor
@KafkaListener(topics = Topics.FOLLOW_EVENTS, groupId = "feed-service-group")
public class FollowConsumer {

    private final FeedService feedService;

    @KafkaHandler
    public void followCreated(FollowCreatedEvent event) {
        feedService.addFollower(event);
    }

    @KafkaHandler
    public void followDeleted(FollowDeletedEvent event) {
        feedService.removeFollower(event);
    }

    @KafkaHandler(isDefault = true)
    public void ignore(Object event) {
        // Not for this service
    }
}
