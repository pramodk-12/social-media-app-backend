package com.pramod.feed.entities;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * A tombstone: this post was deleted, so a post.created that arrives later is stale.
 * <p>
 * Kafka keeps a post's events in order, but a replayed dead letter goes to the end of the partition,
 * behind the delete. Without the tombstone a replayed create would copy the deleted post back into
 * every follower's feed. It expires after 30 days, well beyond the 7 days Kafka keeps a dead letter
 * by default, so no replayable create outlives its tombstone.
 */
@Document(collection = "deleted_posts")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DeletedPost {

    public static final int KEEP_SECONDS = 30 * 24 * 60 * 60;

    @Id
    private String postId;

    @Indexed(name = "expire_after_30_days", expireAfterSeconds = KEEP_SECONDS)
    private Instant deletedAt;
}
