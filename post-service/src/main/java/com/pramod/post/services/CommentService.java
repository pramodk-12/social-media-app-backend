package com.pramod.post.services;

import com.pramod.common.pagination.CursorPage;
import com.pramod.post.dto.CommentResponse;

public interface CommentService {

    /** The comment, and whether it was made by an earlier request with the same Idempotency-Key. */
    record Posted(CommentResponse comment, boolean replayed) {
    }

    Posted addComment(String postId, String userId, String text, String idempotencyKey);
    CursorPage<CommentResponse> getComments(String postId, String cursor, int limit);
    void deleteComment(String postId, String commentId, String userId);
}
