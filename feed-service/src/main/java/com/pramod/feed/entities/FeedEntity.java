package com.pramod.feed.entities;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * One post in one follower's precomputed (fan-out-on-write) timeline: the durable copy of the
 * timeline that Redis caches (see TimelineCache).
 * <p>
 * Ids only. Until Phase 8 every row also carried the caption, so a post with 10,000 followers wrote
 * its caption 10,000 times; the post's content is now stored once, in {@link FeedPost}. Rows written
 * before then still hold a caption, which PostBodies reads once to fill in a missing FeedPost.
 * <ul>
 *   <li>{@code user_newest_first_by_post} matches the read, "my feed, newest first". Ties on createdAt
 *       are broken by postId, not by the row's own id, so a page cursor means the same position here
 *       as in Redis and in a celebrity's timeline, which the feed is merged with.</li>
 *   <li>{@code one_copy_per_feed} makes a post appear at most once in a feed, so a redelivered
 *       post.created is absorbed instead of duplicating every follower's copy. With postId first it
 *       also serves post.deleted, which removes one post from every feed.</li>
 * </ul>
 */
@Document(collection = "feeds")
@CompoundIndexes({
        @CompoundIndex(name = "user_newest_first_by_post", def = "{'userId': 1, 'createdAt': -1, 'postId': -1}"),
        @CompoundIndex(name = "one_copy_per_feed", def = "{'postId': 1, 'userId': 1}", unique = true)
})
@Data
public class FeedEntity {

    @Id
    private String id;

    private String userId;     // whose feed
    private String postId;
    private String authorId;
    private Instant createdAt; // when the post was created, so the feed is in post order
}
