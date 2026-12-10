package com.pramod.feed.dto;

import com.pramod.feed.entities.FeedEntity;

public record FeedItemResponse(
        String postId,
        String authorId,
        String caption,
        String createdAt
) {

    public static FeedItemResponse from(FeedEntity item) {
        return new FeedItemResponse(item.getPostId(), item.getAuthorId(), item.getCaption(), item.getCreatedAt());
    }
}
