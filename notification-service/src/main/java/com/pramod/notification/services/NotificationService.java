package com.pramod.notification.services;

import com.mongodb.client.result.UpdateResult;
import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.common.pagination.CursorPage;
import com.pramod.common.pagination.KeysetPagination;
import com.pramod.notification.dto.NotificationResponse;
import com.pramod.notification.entities.NotificationEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class NotificationService {

    private final MongoOperations mongo;

    public CursorPage<NotificationResponse> getNotifications(String userId, String cursor, int limit) {
        return KeysetPagination.newestFirst(mongo, NotificationEntity.class,
                        Criteria.where("userId").is(userId), cursor, limit)
                .map(NotificationResponse::from);
    }

    /**
     * One conditional update instead of load, modify, save. The filter includes the owner, so
     * the ownership check and the write are a single atomic step on the server. A full-document
     * save would also overwrite any field another writer changed in between.
     * <p>
     * Notifications are private, so another user's notification answers 404, not 403:
     * a 403 would confirm that the id exists.
     */
    public void markAsRead(String notificationId, String userId) {
        Query ownNotification = Query.query(
                Criteria.where("id").is(notificationId).and("userId").is(userId));

        UpdateResult result = mongo.updateFirst(ownNotification,
                Update.update("isRead", true), NotificationEntity.class);

        // matched, not modified: marking an already-read notification is a successful no-op
        if (result.getMatchedCount() == 0) {
            throw new ResourceNotFoundException("Notification", notificationId);
        }
    }
}
