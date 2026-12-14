package com.pramod.post.dto;

import com.pramod.post.entities.CommentEntity;

import java.time.Instant;

public record CommentResponse(String id, String postId, String userId, String text, Instant createdAt) {

    public static CommentResponse from(CommentEntity comment) {
        return new CommentResponse(comment.getId(), comment.getPostId(), comment.getUserId(), comment.getText(),
                comment.getCreatedAt());
    }
}
