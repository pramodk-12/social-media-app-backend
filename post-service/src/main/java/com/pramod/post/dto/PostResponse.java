package com.pramod.post.dto;

import com.pramod.post.entities.PostEntity;

public record PostResponse(
        String id,
        String userId,
        String caption,
        String imageUrl,
        String createdAt
) {

    public static PostResponse from(PostEntity post, String imageUrl) {
        return new PostResponse(post.getId(), post.getUserId(), post.getCaption(), imageUrl, post.getCreatedAt());
    }
}
