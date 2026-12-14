package com.pramod.post.kafka;

import com.pramod.common.consumer.ConsumedEvents;
import com.pramod.common.events.CommentCreatedEvent;
import com.pramod.common.events.CommentDeletedEvent;
import com.pramod.common.events.EventHeaders;
import com.pramod.common.events.PostDeletedEvent;
import com.pramod.common.events.PostLikedEvent;
import com.pramod.common.events.PostUnlikedEvent;
import com.pramod.common.events.Topics;
import com.pramod.post.services.EngagementCleanup;
import com.pramod.post.services.EngagementCounters;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Service;

/**
 * post-service reads its own post.events for the work that must not happen inside a request:
 * counting likes and comments (one writer per post, see {@link EngagementCounters}), and removing
 * a deleted post's likes and comments (unbounded, see {@link EngagementCleanup}).
 */
@Service
@RequiredArgsConstructor
@KafkaListener(topics = Topics.POST_EVENTS, groupId = "post-service-group")
public class PostEventsConsumer {

    private final EngagementCounters counters;
    private final EngagementCleanup engagementCleanup;
    private final ConsumedEvents consumedEvents;

    @KafkaHandler
    public void postLiked(PostLikedEvent event, @Header(name = EventHeaders.ID, required = false) String eventId) {
        if (!counters.likeAdded(event, eventId)) {
            consumedEvents.duplicate(event);
        }
    }

    @KafkaHandler
    public void postUnliked(PostUnlikedEvent event, @Header(name = EventHeaders.ID, required = false) String eventId) {
        if (!counters.likeRemoved(event, eventId)) {
            consumedEvents.duplicate(event);
        }
    }

    @KafkaHandler
    public void commentCreated(CommentCreatedEvent event,
                               @Header(name = EventHeaders.ID, required = false) String eventId) {
        if (!counters.commentAdded(event, eventId)) {
            consumedEvents.duplicate(event);
        }
    }

    @KafkaHandler
    public void commentDeleted(CommentDeletedEvent event,
                               @Header(name = EventHeaders.ID, required = false) String eventId) {
        if (!counters.commentRemoved(event, eventId)) {
            consumedEvents.duplicate(event);
        }
    }

    @KafkaHandler
    public void postDeleted(PostDeletedEvent event) {
        engagementCleanup.removeEngagement(event.getPostId());
    }

    @KafkaHandler(isDefault = true)
    public void ignore(Object event) {
        // post.created needs nothing here
    }
}
