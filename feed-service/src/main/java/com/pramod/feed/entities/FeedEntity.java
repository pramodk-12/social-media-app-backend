package com.pramod.feed.entities;

import com.pramod.common.pagination.TimeOrdered;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * One post in one follower's precomputed (fan-out-on-write) timeline.
 * <p>
 * The index matches the only read, "my feed, newest first", so a page is a bounded index
 * range scan however long the timeline grows. A unique (userId, postId) index arrives with
 * idempotent consumers in Phase 6: today a redelivered event would fail on it instead of
 * being absorbed.
 */
@Document(collection = "feeds")
@CompoundIndex(name = "user_newest_first", def = "{'userId': 1, 'createdAt': -1, '_id': -1}")
@Data
public class FeedEntity implements TimeOrdered {

    @Id
    private String id;

    private String userId;     // whose feed
    private String postId;
    private String authorId;
    private String caption;
    private Instant createdAt; // when the post was created, so the feed is in post order
}
