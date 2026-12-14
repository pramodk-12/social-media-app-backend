package com.pramod.feed.entities;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * A post as feeds show it, stored once however many feeds it is in. Timelines hold only post ids;
 * a page of ids is turned into posts from here, through the Redis cache in PostBodies.
 * <p>
 * {@code author_newest_first} is a celebrity's own timeline: their posts are not copied into
 * followers' feeds, but read from here (or its Redis copy) when a follower opens their feed.
 */
@Document(collection = "feed_posts")
@CompoundIndex(name = "author_newest_first", def = "{'authorId': 1, 'createdAt': -1, '_id': -1}")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class FeedPost {

    @Id
    private String id;          // the post's id
    private String authorId;
    private String caption;
    private Instant createdAt;
}
