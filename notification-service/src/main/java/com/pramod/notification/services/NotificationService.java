package com.pramod.notification.services;

import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.notification.dto.NotificationResponse;
import com.pramod.notification.entities.NotificationEntity;
import com.pramod.notification.repositories.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationRepository repository;

    public List<NotificationResponse> getNotifications(String userId) {
        return repository.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(NotificationResponse::from)
                .toList();
    }

    /**
     * Notifications are private, so another user's notification answers 404, not 403:
     * a 403 would confirm that the id exists.
     */
    public void markAsRead(String notificationId, String userId) {
        NotificationEntity notification = repository.findByIdAndUserId(notificationId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Notification", notificationId));

        if (!notification.isRead()) {
            notification.setRead(true);
            repository.save(notification);
        }
    }
}
