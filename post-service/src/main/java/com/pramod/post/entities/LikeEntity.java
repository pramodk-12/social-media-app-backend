package com.pramod.post.entities;

import com.pramod.common.pagination.TimeOrdered;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * One person's like of one post.
 * <p>
 * The unique (postId, userId) index is what makes a like idempotent: a double tap or a client
 * retry inserts again, the index refuses it, and nothing is counted or announced twice. It also
 * answers "did I like these posts?" for a page of posts with point lookups.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Document(collection = "likes")
@CompoundIndex(name = "one_like_per_user", def = "{'postId': 1, 'userId': 1}", unique = true)
@CompoundIndex(name = "likers_newest_first", def = "{'postId': 1, 'createdAt': -1, '_id': -1}")
public class LikeEntity implements TimeOrdered {

    @Id
    private String id;
    private String postId;
    private String userId;
    private Instant createdAt;
}
