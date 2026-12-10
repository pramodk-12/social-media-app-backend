package com.pramod.post.services;

import com.pramod.common.pagination.CursorPage;
import com.pramod.post.dto.CreatePostRequest;
import com.pramod.post.dto.PostResponse;

public interface PostService {
    PostResponse createPost(String userId, CreatePostRequest request);
    CursorPage<PostResponse> getPostsByUser(String userId, String cursor, int limit);
    PostResponse getPostById(String postId);
    void deletePost(String postId, String currentUserId);
}
