package com.pramod.notification.kafka;

import com.pramod.common.consumer.ConsumedEvents;
import com.pramod.common.events.CommentCreatedEvent;
import com.pramod.common.events.CommentDeletedEvent;
import com.pramod.common.events.DomainEvent;
import com.pramod.common.events.EventHeaders;
import com.pramod.common.events.PostDeletedEvent;
import com.pramod.common.events.PostLikedEvent;
import com.pramod.common.events.PostUnlikedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.time.Timestamps;
import com.pramod.notification.entities.NotificationEntity;
import com.pramod.notification.repositories.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Service;

/**
 * post.events: likes and comments notify the post's owner, and taking them back takes the
 * notification away.
 * <p>
 * Everything about one post arrives in order on one partition, so an unlike is always applied
 * after its like and a comment's deletion after its creation. Creating is idempotent through the
 * event id (see {@link FollowEventsConsumer}); removing is idempotent by nature.
 */
@Service
@RequiredArgsConstructor
@KafkaListener(topics = Topics.POST_EVENTS, groupId = "notification-service-group")
public class PostEventsConsumer {

    static final String LIKE = "LIKE";
    static final String COMMENT = "COMMENT";

    private final NotificationRepository notificationRepository;
    private final ConsumedEvents consumedEvents;

    @KafkaHandler
    public void postLiked(PostLikedEvent event, @Header(name = EventHeaders.ID, required = false) String eventId) {
        if (event.getUserId().equals(event.getAuthorId())) {
            return; // nobody is told about their own like
        }
        NotificationEntity notification = notification(event.getAuthorId(), LIKE, event.getUserId(),
                event.getPostId(), "liked your post", eventId);
        insertOnce(notification, event);
    }

    @KafkaHandler
    public void postUnliked(PostUnlikedEvent event) {
        notificationRepository.deleteByUserIdAndTypeAndActorIdAndPostId(
                event.getAuthorId(), LIKE, event.getUserId(), event.getPostId());
    }

    @KafkaHandler
    public void commentCreated(CommentCreatedEvent event,
                               @Header(name = EventHeaders.ID, required = false) String eventId) {
        if (event.getUserId().equals(event.getAuthorId())) {
            return;
        }
        NotificationEntity notification = notification(event.getAuthorId(), COMMENT, event.getUserId(),
                event.getPostId(), "commented on your post", eventId);
        notification.setCommentId(event.getCommentId());
        insertOnce(notification, event);
    }

    @KafkaHandler
    public void commentDeleted(CommentDeletedEvent event) {
        notificationRepository.deleteByCommentId(event.getCommentId());
    }

    /** A notification about a post that no longer exists would lead nowhere. */
    @KafkaHandler
    public void postDeleted(PostDeletedEvent event) {
        notificationRepository.deleteByPostId(event.getPostId());
    }

    @KafkaHandler(isDefault = true)
    public void ignore(Object event) {
        // post.created notifies no one
    }

    private static NotificationEntity notification(String receiver, String type, String actor, String postId,
                                                   String message, String eventId) {
        NotificationEntity notification = new NotificationEntity();
        notification.setUserId(receiver);
        notification.setType(type);
        notification.setActorId(actor);
        notification.setPostId(postId);
        notification.setMessage(message);
        notification.setRead(false);
        notification.setCreatedAt(Timestamps.now());
        notification.setEventId(eventId);
        return notification;
    }

    private void insertOnce(NotificationEntity notification, DomainEvent event) {
        try {
            notificationRepository.insert(notification);
        } catch (DuplicateKeyException alreadyNotified) {
            consumedEvents.duplicate(event);
        }
    }
}
