package com.pramod.notification.dto;

import com.pramod.notification.entities.NotificationEntity;

import java.time.Instant;

public record NotificationResponse(
        String id,
        String type,
        String message,
        String actorId,
        String postId,
        String commentId,
        boolean read,
        Instant createdAt
) {

    public static NotificationResponse from(NotificationEntity n) {
        return new NotificationResponse(n.getId(), n.getType(), n.getMessage(), n.getActorId(),
                n.getPostId(), n.getCommentId(), n.isRead(), n.getCreatedAt());
    }
}
