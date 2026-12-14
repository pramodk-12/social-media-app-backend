package com.pramod.feed.dto;

/** post-service's answer for one post from GET /api/posts/stats. */
public record PostStatsResponse(String postId, long likeCount, long commentCount, boolean likedByMe) {
}
