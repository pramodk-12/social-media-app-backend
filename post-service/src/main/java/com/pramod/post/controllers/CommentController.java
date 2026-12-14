package com.pramod.post.controllers;

import com.pramod.common.pagination.CursorPage;
import com.pramod.post.dto.CommentResponse;
import com.pramod.post.dto.CreateCommentRequest;
import com.pramod.post.services.CommentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/posts/{postId}/comments")
@RequiredArgsConstructor
public class CommentController {

    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    /** Set on a response that repeats an earlier one instead of creating anything. */
    public static final String IDEMPOTENT_REPLAYED = "Idempotent-Replayed";

    private final CommentService commentService;

    /**
     * A client that sends an Idempotency-Key (a fresh UUID per comment, reused only for retries of
     * it) can retry after a timeout without posting twice: the retry gets the same comment back.
     */
    @PostMapping
    public ResponseEntity<CommentResponse> addComment(
            @PathVariable String postId,
            @AuthenticationPrincipal String userId,
            @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @Valid @RequestBody CreateCommentRequest request) {
        CommentService.Posted posted = commentService.addComment(postId, userId, request.text(), idempotencyKey);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(IDEMPOTENT_REPLAYED, String.valueOf(posted.replayed()))
                .body(posted.comment());
    }

    @GetMapping
    public CursorPage<CommentResponse> getComments(
            @PathVariable String postId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "" + CursorPage.DEFAULT_LIMIT) @Min(1) @Max(CursorPage.MAX_LIMIT) int limit) {
        return commentService.getComments(postId, cursor, limit);
    }

    @DeleteMapping("/{commentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteComment(@PathVariable String postId, @PathVariable String commentId,
                              @AuthenticationPrincipal String userId) {
        commentService.deleteComment(postId, commentId, userId);
    }
}
