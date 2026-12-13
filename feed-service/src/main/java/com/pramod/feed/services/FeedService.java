package com.pramod.feed.services;

import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.FollowDeletedEvent;
import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.events.PostDeletedEvent;
import com.pramod.common.pagination.CursorPage;
import com.pramod.feed.dto.FeedItemResponse;

/** Every event method here may be called more than once with the same event; each is a no-op the second time. */
public interface FeedService {
    void processPost(PostCreatedEvent event);

    void removePost(PostDeletedEvent event);

    void addFollower(FollowCreatedEvent event);

    void removeFollower(FollowDeletedEvent event);

    CursorPage<FeedItemResponse> getFeed(String userId, String cursor, int limit);
}
