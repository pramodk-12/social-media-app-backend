package com.pramod.post.controllers;

import com.pramod.common.pagination.CursorPage;
import com.pramod.post.dto.CreatePostRequest;
import com.pramod.post.dto.PostResponse;
import com.pramod.post.dto.PostStatsResponse;
import com.pramod.post.services.PostService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/posts")
@RequiredArgsConstructor
public class PostController {

    private final PostService postService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public PostResponse createPost(@AuthenticationPrincipal String userId,
                                   @Valid @ModelAttribute CreatePostRequest request) {
        return postService.createPost(userId, request);
    }

    @GetMapping("/user/{userId}")
    public CursorPage<PostResponse> getPostsByUser(
            @PathVariable String userId,
            @AuthenticationPrincipal String viewerId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "" + CursorPage.DEFAULT_LIMIT) @Min(1) @Max(CursorPage.MAX_LIMIT) int limit) {
        return postService.getPostsByUser(userId, viewerId, cursor, limit);
    }

    /**
     * Counts and likedByMe for up to 100 posts in one call, e.g. a page of a feed:
     * {@code /api/posts/stats?ids=a,b,c}. A literal path, so Spring prefers it over /{postId}.
     */
    @GetMapping("/stats")
    public List<PostStatsResponse> getStats(
            @RequestParam @NotEmpty @Size(max = CursorPage.MAX_LIMIT) List<String> ids,
            @AuthenticationPrincipal String viewerId) {
        return postService.getStats(ids, viewerId);
    }

    @GetMapping("/{postId}")
    public PostResponse getPostById(@PathVariable String postId, @AuthenticationPrincipal String viewerId) {
        return postService.getPostById(postId, viewerId);
    }

    @DeleteMapping("/{postId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deletePost(@PathVariable String postId, @AuthenticationPrincipal String userId) {
        postService.deletePost(postId, userId);
    }
}
