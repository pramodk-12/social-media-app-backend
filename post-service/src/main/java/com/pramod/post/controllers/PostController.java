package com.pramod.post.controllers;

import com.pramod.post.dto.CreatePostRequest;
import com.pramod.post.dto.PostResponse;
import com.pramod.post.services.PostService;
import jakarta.validation.Valid;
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
    public List<PostResponse> getPostsByUser(@PathVariable String userId) {
        return postService.getPostsByUser(userId);
    }

    @GetMapping("/{postId}")
    public PostResponse getPostById(@PathVariable String postId) {
        return postService.getPostById(postId);
    }

    @DeleteMapping("/{postId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deletePost(@PathVariable String postId, @AuthenticationPrincipal String userId) {
        postService.deletePost(postId, userId);
    }
}
