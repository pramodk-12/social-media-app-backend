package com.pramod.feed.kafka;

import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.events.PostDeletedEvent;
import com.pramod.common.events.Topics;
import com.pramod.feed.services.FeedService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

/**
 * post.events, under the post's id: a post's delete always arrives after its create, so a deleted
 * post is never fanned out again afterwards.
 */
@Service
@RequiredArgsConstructor
@KafkaListener(topics = Topics.POST_EVENTS, groupId = "feed-service-group")
public class FeedConsumer {

    private final FeedService feedService;

    @KafkaHandler
    public void postCreated(PostCreatedEvent event) {
        feedService.processPost(event);
    }

    @KafkaHandler
    public void postDeleted(PostDeletedEvent event) {
        feedService.removePost(event);
    }

    @KafkaHandler(isDefault = true)
    public void ignore(Object event) {
        // Not for this service
    }
}
