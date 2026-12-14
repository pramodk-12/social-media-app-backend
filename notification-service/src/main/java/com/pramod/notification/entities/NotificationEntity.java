package com.pramod.notification.entities;

import com.pramod.common.pagination.TimeOrdered;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Document(collection = "notifications")
@CompoundIndex(name = "user_newest_first", def = "{'userId': 1, 'createdAt': -1, '_id': -1}")
@Data
@AllArgsConstructor
@NoArgsConstructor
public class NotificationEntity implements TimeOrdered {

    @Id
    private String id;

    private String userId;      // receiver
    private String type;        // FOLLOW, LIKE, COMMENT
    private String message;

    private String actorId;     // who triggered
    @Indexed(name = "by_post", sparse = true)
    private String postId;      // LIKE and COMMENT: lets a deleted post take its notifications with it
    @Indexed(name = "by_comment", sparse = true)
    private String commentId;   // COMMENT: lets a deleted comment take its notification with it

    private boolean isRead;
    private Instant createdAt;

    /**
     * The CloudEvents id of the event that caused this notification. A notification has no natural
     * key: the same person may follow, unfollow and follow again, and each follow deserves its own
     * notification. The event id tells a new follow from a redelivered one, and the unique index
     * turns the redelivery's insert into a duplicate-key error the consumer ignores. Sparse, so
     * notifications created without an event id (none today) are not limited to one.
     */
    @Indexed(name = "one_per_event", unique = true, sparse = true)
    private String eventId;
}
