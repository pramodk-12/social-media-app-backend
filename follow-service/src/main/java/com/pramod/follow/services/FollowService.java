package com.pramod.follow.services;

import com.pramod.common.pagination.CursorPage;
import com.pramod.follow.dto.FollowCountsResponse;
import com.pramod.follow.dto.FollowResponse;

public interface FollowService {
    void follow(String followerId, String followingId);
    void unfollow(String followerId, String followingId);
    FollowCountsResponse getCounts(String userId);
    CursorPage<FollowResponse> getFollowers(String userId, String cursor, int limit);
    CursorPage<FollowResponse> getFollowing(String userId, String cursor, int limit);
}
