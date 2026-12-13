package com.pramod.feed.entities;

import com.pramod.common.pagination.TimeOrdered;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * One post in one follower's precomputed (fan-out-on-write) timeline.
 * <ul>
 *   <li>{@code user_newest_first} matches the only read, "my feed, newest first", so a page is a
 *       bounded index range scan however long the timeline grows.</li>
 *   <li>{@code one_copy_per_feed} makes a post appear at most once in a feed, so a redelivered
 *       post.created is absorbed instead of duplicating every follower's copy. With postId first it
 *       also serves post.deleted, which removes one post from every feed.</li>
 * </ul>
 */
@Document(collection = "feeds")
@CompoundIndexes({
        @CompoundIndex(name = "user_newest_first", def = "{'userId': 1, 'createdAt': -1, '_id': -1}"),
        @CompoundIndex(name = "one_copy_per_feed", def = "{'postId': 1, 'userId': 1}", unique = true)
})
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
