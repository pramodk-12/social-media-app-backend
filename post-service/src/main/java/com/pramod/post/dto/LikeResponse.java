package com.pramod.post.dto;

import java.time.Instant;

/** Someone who liked a post, and when. */
public record LikeResponse(String userId, Instant likedAt) {
}
