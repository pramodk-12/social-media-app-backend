package com.pramod.post.services;

import com.pramod.common.pagination.CursorPage;
import com.pramod.post.dto.LikeResponse;

public interface LikeService {
    /** Idempotent: liking a post twice leaves one like. */
    void like(String postId, String userId);
    /** Idempotent: taking back a like that does not exist changes nothing. */
    void unlike(String postId, String userId);
    CursorPage<LikeResponse> getLikes(String postId, String cursor, int limit);
}
