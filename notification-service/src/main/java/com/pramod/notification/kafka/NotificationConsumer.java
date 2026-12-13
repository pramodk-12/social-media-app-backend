package com.pramod.notification.kafka;

import com.pramod.common.events.CommentCreatedEvent;
import com.pramod.common.events.PostLikedEvent;
import com.pramod.notification.entities.NotificationEntity;
import com.pramod.notification.repositories.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

import com.pramod.common.time.Timestamps;

/** post.liked and comment.created arrive with likes and comments in Phase 7. */
@Service
@RequiredArgsConstructor
public class NotificationConsumer {
    private final NotificationRepository notificationRepository;

    @KafkaListener(topics = "post.liked", groupId = "notification-group")
    public void handleLike(PostLikedEvent event) {

        NotificationEntity notification = new NotificationEntity();
        notification.setUserId(event.getAuthorId());
        notification.setType("LIKE");
        notification.setActorId(event.getUserId());
        notification.setPostId(event.getPostId());
        notification.setMessage("liked your post");
        notification.setRead(false);
        notification.setCreatedAt(Timestamps.now());

        notificationRepository.save(notification);
    }

    @KafkaListener(topics = "comment.created", groupId = "notification-group")
    public void handleComment(CommentCreatedEvent event) {

        NotificationEntity notification = new NotificationEntity();
        notification.setUserId(event.getAuthorId());
        notification.setType("COMMENT");
        notification.setActorId(event.getUserId());
        notification.setPostId(event.getPostId());
        notification.setMessage("commented on your post");
        notification.setRead(false);
        notification.setCreatedAt(Timestamps.now());

        notificationRepository.save(notification);
    }
}
