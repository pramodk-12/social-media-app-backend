package com.pramod.feed.dto;

import java.time.Instant;

public record FeedItemResponse(
        String postId,
        String authorId,
        String caption,
        Instant createdAt
) {
}
