package com.pramod.follow.services;

import com.pramod.common.consumer.AppliedEvents;
import com.pramod.follow.entities.FollowCounts;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Applies follow and unfollow to both users' counts, exactly once per event ({@link AppliedEvents}).
 * <p>
 * Follow events are keyed by the followed user, so every change to one user's follower count
 * comes from one partition and one consumer thread: a celebrity's document has a single writer.
 * The follower's own "following" count can be written from several partitions at once, but only
 * when one person follows many people in the same instant, and those write conflicts are retried.
 * The upsert creates a user's document on their first follow.
 */
@Service
@RequiredArgsConstructor
public class FollowCounters {

    private final MongoOperations mongo;
    private final AppliedEvents appliedEvents;

    /** @return false if the event was applied before */
    public boolean apply(String followerId, String followingId, int by, String eventId) {
        return appliedEvents.applyOnce(eventId, () -> {
            mongo.upsert(query(where("_id").is(followingId)), new Update().inc("followers", by), FollowCounts.class);
            mongo.upsert(query(where("_id").is(followerId)), new Update().inc("following", by), FollowCounts.class);
        });
    }
}
