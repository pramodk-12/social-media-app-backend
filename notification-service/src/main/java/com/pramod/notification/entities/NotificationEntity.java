package com.pramod.notification.entities;

import com.pramod.common.pagination.TimeOrdered;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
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
    private String postId;      // optional

    private boolean isRead;
    private Instant createdAt;
}
