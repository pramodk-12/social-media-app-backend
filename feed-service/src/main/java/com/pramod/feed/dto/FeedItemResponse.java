package com.pramod.feed.dto;

import java.time.Instant;

/**
 * One post in a feed. The counts come from post-service when the page is read; they are null when
 * post-service could not answer in time, and the rest of the item is still served (see PostStats).
 */
public record FeedItemResponse(
        String postId,
        String authorId,
        String caption,
        Instant createdAt,
        Long likeCount,
        Long commentCount,
        Boolean likedByMe
) {

    /** The post as stored, before its counts are added. */
    public static FeedItemResponse of(String postId, String authorId, String caption, Instant createdAt) {
        return new FeedItemResponse(postId, authorId, caption, createdAt, null, null, null);
    }

    public FeedItemResponse withStats(PostStatsResponse stats) {
        return new FeedItemResponse(postId, authorId, caption, createdAt,
                stats.likeCount(), stats.commentCount(), stats.likedByMe());
    }
}
