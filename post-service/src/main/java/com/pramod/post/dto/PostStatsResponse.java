package com.pramod.post.dto;

/**
 * The parts of a post that change after it is written. A feed row is a copy of the post made at
 * fan-out time; copying counts into it would turn one like into a write per follower, so a client
 * asks for these for a whole page of posts in one call instead.
 */
public record PostStatsResponse(String postId, long likeCount, long commentCount, boolean likedByMe) {
}
