package com.pramod.feed.services;

import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.pagination.CursorPage;
import com.pramod.feed.dto.FeedItemResponse;

public interface FeedService {
    void processPost(PostCreatedEvent event);

    CursorPage<FeedItemResponse> getFeed(String userId, String cursor, int limit);
}
