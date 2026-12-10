package com.pramod.follow.dto;

import java.time.Instant;

/** A user in a followers/following list, and when the follow started. */
public record FollowResponse(String userId, Instant since) {
}
