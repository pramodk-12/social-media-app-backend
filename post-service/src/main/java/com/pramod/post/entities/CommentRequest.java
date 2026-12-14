package com.pramod.post.entities;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * Remembers which comment an {@code Idempotency-Key} created, for a day.
 * <p>
 * A client that times out cannot know whether its comment was saved, so it sends the same request
 * again with the same key. The id is the user and the key together, so the second insert breaks
 * the primary key, and the service answers with the comment the first request made instead of
 * posting it twice. The request hash catches a key reused for different words. After 24 hours the
 * row expires, and a retry that late is treated as a new comment.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Document(collection = "comment_requests")
public class CommentRequest {

    public static final int KEEP_SECONDS = 24 * 60 * 60;

    @Id
    private String id; // <userId>:<Idempotency-Key>
    private String commentId;
    private String requestHash;

    @Indexed(name = "expire_after_a_day", expireAfterSeconds = KEEP_SECONDS)
    private Instant createdAt;

    public static String idFor(String userId, String idempotencyKey) {
        return userId + ":" + idempotencyKey;
    }
}
