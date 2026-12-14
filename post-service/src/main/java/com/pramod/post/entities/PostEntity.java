package com.pramod.post.entities;

import com.pramod.common.pagination.TimeOrdered;
import lombok.*;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Document(collection = "posts")
// Matches the profile-grid query exactly: equality on userId, then newest first.
// Mongo walks the index in order and stops after one page: no collection scan, no in-memory sort.
@CompoundIndex(name = "user_newest_first", def = "{'userId': 1, 'createdAt': -1, '_id': -1}")
public class PostEntity implements TimeOrdered {
    @Id
    private String id;
    private String userId;
    private String caption;
    private String location;
    private String imageUrl; // legacy: only set on posts created before imageKey existed
    private String imageKey; // storage key; the public URL is derived from it when read
    private Instant createdAt;

    /**
     * Stored on the post, so a read costs the same whatever the count; counting the rows instead
     * would cost as much as the post has likes, on every feed render. Applied from post.liked and
     * the other engagement events by {@code EngagementCounters}, exactly once each, a few
     * milliseconds after the like itself. Posts written before Phase 7 have no field: it reads as 0,
     * which was true.
     */
    private long likeCount;
    private long commentCount;
}
