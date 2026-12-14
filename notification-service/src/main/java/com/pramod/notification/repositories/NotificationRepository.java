package com.pramod.notification.repositories;

import com.pramod.notification.entities.NotificationEntity;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface NotificationRepository extends MongoRepository<NotificationEntity, String> {

    /** The LIKE notification one person's like of one post caused; served by user_newest_first. */
    long deleteByUserIdAndTypeAndActorIdAndPostId(String userId, String type, String actorId, String postId);

    long deleteByCommentId(String commentId);

    long deleteByPostId(String postId);
}
