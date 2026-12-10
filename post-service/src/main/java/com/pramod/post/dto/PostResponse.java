package com.pramod.post.dto;

import com.pramod.post.entities.PostEntity;

import java.time.Instant;

public record PostResponse(
        String id,
        String userId,
        String caption,
        String imageUrl,
        Instant createdAt
) {

    public static PostResponse from(PostEntity post, String imageUrl) {
        return new PostResponse(post.getId(), post.getUserId(), post.getCaption(), imageUrl, post.getCreatedAt());
    }
}
