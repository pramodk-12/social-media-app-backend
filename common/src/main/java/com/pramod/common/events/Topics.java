package com.pramod.common.events;

import java.util.List;

/**
 * One topic per aggregate, every record keyed by the aggregate's id.
 * <p>
 * Kafka keeps order only within one partition of one topic, and a key always maps to the same
 * partition. With post.created and post.deleted on separate topics, a consumer could see the delete
 * first and keep the deleted post in feeds forever; on one topic under the post's id, the delete
 * always comes after the create.
 */
public final class Topics {

    /** user.created; key = user id. */
    public static final String USER_EVENTS = "user.events";
    /**
     * post.created, post.deleted, post.liked, post.unliked, comment.created, comment.deleted;
     * key = post id. Everything that happens to one post is on one partition, in order: an unlike
     * never overtakes its like, and nothing about a post arrives after its delete.
     */
    public static final String POST_EVENTS = "post.events";
    /**
     * follow.created, follow.deleted; key = the followed user's id. That keeps follow and unfollow of
     * one pair in order, and puts every change to one user's follower list on one partition, so one
     * consumer thread applies them one at a time.
     */
    public static final String FOLLOW_EVENTS = "follow.events";

    /** Where a consumer parks a record it could not process, partition for partition. */
    public static final String DEAD_LETTER_SUFFIX = ".dlq";

    /**
     * The most consumers of one group that can work on a topic in parallel. Raising it later moves
     * keys to other partitions, which breaks ordering for records already in flight: choose up front.
     */
    public static final int PARTITIONS = 3;

    public static final List<String> ALL = List.of(USER_EVENTS, POST_EVENTS, FOLLOW_EVENTS);

    private Topics() {
    }

    public static String deadLetter(String topic) {
        return topic + DEAD_LETTER_SUFFIX;
    }
}
