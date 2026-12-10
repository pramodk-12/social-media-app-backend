package com.pramod.notification.repositories;

import com.pramod.notification.entities.NotificationEntity;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface NotificationRepository extends MongoRepository<NotificationEntity, String> {
    List<NotificationEntity> findByUserIdOrderByCreatedAtDesc(String userId);

    // Scoping the lookup to the owner makes someone else's notification indistinguishable from a missing one
    Optional<NotificationEntity> findByIdAndUserId(String id, String userId);
}
