package com.pramod.post.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateCommentRequest(
        @NotBlank(message = "Comment text is required")
        @Size(max = CreateCommentRequest.MAX_LENGTH, message = "Comment text must be at most {max} characters")
        String text
) {
    public static final int MAX_LENGTH = 1000;
}
