package com.pramod.post.dto;

import com.pramod.post.entities.PostEntity;

import java.time.Instant;

/** A post as one viewer sees it: likedByMe depends on who asks. */
public record PostResponse(
        String id,
        String userId,
        String caption,
        String imageUrl,
        Instant createdAt,
        long likeCount,
        long commentCount,
        boolean likedByMe
) {

    public static PostResponse from(PostEntity post, String imageUrl, boolean likedByMe) {
        return new PostResponse(post.getId(), post.getUserId(), post.getCaption(), imageUrl, post.getCreatedAt(),
                post.getLikeCount(), post.getCommentCount(), likedByMe);
    }
}
