package com.pramod.follow.entities;

import com.pramod.common.pagination.TimeOrdered;
import lombok.*;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * One edge of the social graph: followerId follows followingId.
 * <p>
 * Three indexes, one per access pattern. Each speeds up its read but adds work to every
 * follow and unfollow, the usual read/write trade-off of indexing.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Document(collection = "follows")
@CompoundIndex(name = "unique_edge", def = "{'followerId': 1, 'followingId': 1}", unique = true)
@CompoundIndex(name = "following_newest_first", def = "{'followerId': 1, 'createdAt': -1, '_id': -1}")
@CompoundIndex(name = "followers_newest_first", def = "{'followingId': 1, 'createdAt': -1, '_id': -1}")
public class FollowEntity implements TimeOrdered {

    @Id
    private String id;

    private String followerId;   // A
    private String followingId;  // B

    private Instant createdAt;
}
