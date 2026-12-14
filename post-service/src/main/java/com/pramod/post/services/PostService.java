package com.pramod.post.services;

import com.pramod.common.pagination.CursorPage;
import com.pramod.post.dto.CreatePostRequest;
import com.pramod.post.dto.PostResponse;
import com.pramod.post.dto.PostStatsResponse;

import java.util.List;

public interface PostService {
    PostResponse createPost(String userId, CreatePostRequest request);
    CursorPage<PostResponse> getPostsByUser(String userId, String viewerId, String cursor, int limit);
    PostResponse getPostById(String postId, String viewerId);
    List<PostStatsResponse> getStats(List<String> postIds, String viewerId);
    void deletePost(String postId, String currentUserId);
}
