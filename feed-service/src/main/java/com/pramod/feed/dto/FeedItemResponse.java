package com.pramod.feed.dto;

import com.pramod.feed.entities.FeedEntity;

import java.time.Instant;

public record FeedItemResponse(
        String postId,
        String authorId,
        String caption,
        Instant createdAt
) {

    public static FeedItemResponse from(FeedEntity item) {
        return new FeedItemResponse(item.getPostId(), item.getAuthorId(), item.getCaption(), item.getCreatedAt());
    }
}
