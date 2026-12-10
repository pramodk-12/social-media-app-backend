package com.pramod.post.services;

import com.pramod.post.dto.CreatePostRequest;
import com.pramod.post.dto.PostResponse;

import java.util.List;

public interface PostService {
    PostResponse createPost(String userId, CreatePostRequest request);
    List<PostResponse> getPostsByUser(String userId);
    PostResponse getPostById(String postId);
    void deletePost(String postId, String currentUserId);
}
