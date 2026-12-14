package com.pramod.post.controllers;

import com.pramod.common.pagination.CursorPage;
import com.pramod.post.dto.LikeResponse;
import com.pramod.post.services.LikeService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * PUT, not POST: liking is idempotent, the same request twice leaves the same state, and both
 * like and unlike return 204 whether or not anything changed.
 */
@RestController
@RequestMapping("/api/posts/{postId}")
@RequiredArgsConstructor
public class LikeController {

    private final LikeService likeService;

    @PutMapping("/like")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void like(@PathVariable String postId, @AuthenticationPrincipal String userId) {
        likeService.like(postId, userId);
    }

    @DeleteMapping("/like")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unlike(@PathVariable String postId, @AuthenticationPrincipal String userId) {
        likeService.unlike(postId, userId);
    }

    @GetMapping("/likes")
    public CursorPage<LikeResponse> getLikes(
            @PathVariable String postId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "" + CursorPage.DEFAULT_LIMIT) @Min(1) @Max(CursorPage.MAX_LIMIT) int limit) {
        return likeService.getLikes(postId, cursor, limit);
    }
}
