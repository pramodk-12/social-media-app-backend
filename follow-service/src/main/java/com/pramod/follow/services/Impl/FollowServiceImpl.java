package com.pramod.follow.services.Impl;

import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.FollowDeletedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.exception.BadRequestException;
import com.pramod.common.outbox.MongoTransactions;
import com.pramod.common.outbox.Outbox;
import com.pramod.common.pagination.CursorPage;
import com.pramod.common.pagination.KeysetPagination;
import com.pramod.common.time.Timestamps;
import com.pramod.follow.dto.FollowCountsResponse;
import com.pramod.follow.dto.FollowResponse;
import com.pramod.follow.entities.FollowCounts;
import com.pramod.follow.entities.FollowEntity;
import com.pramod.follow.repositories.FollowRepository;
import com.pramod.follow.services.FollowService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class FollowServiceImpl implements FollowService {
    private final FollowRepository followRepository;
    private final MongoOperations mongo;
    private final MongoTransactions transactions;
    private final Outbox outbox;

    /**
     * Insert and let the unique (followerId, followingId) index decide, instead of
     * "check if exists, then insert". Two concurrent follow requests both pass the check,
     * so check-then-insert creates duplicate edges and duplicate events; with the index,
     * exactly one insert wins and the other becomes a no-op.
     */
    @Override
    public void follow(String followerId, String followingId) {

        if (followerId.equals(followingId)) {
            throw new BadRequestException("You cannot follow yourself");
        }
        // Checking that followingId is a real user needs a call to user-service (Phase 9)

        FollowEntity follow = FollowEntity.builder()
                .followerId(followerId)
                .followingId(followingId)
                .createdAt(Timestamps.now())
                .build();

        try {
            // The edge and its event commit together; keyed by the followed user, see Topics
            transactions.run(() -> {
                followRepository.insert(follow);
                outbox.append(Topics.FOLLOW_EVENTS, followingId, new FollowCreatedEvent(followerId, followingId));
            });
        } catch (DuplicateKeyException e) {
            // already following: follow is idempotent, and nothing changed to announce
        }
    }

    @Override
    public void unfollow(String followerId, String followingId) {
        transactions.run(() -> {
            long deleted = followRepository.deleteByFollowerIdAndFollowingId(followerId, followingId);
            // Only announce a change that happened; unfollowing a stranger is a no-op
            if (deleted > 0) {
                outbox.append(Topics.FOLLOW_EVENTS, followingId, new FollowDeletedEvent(followerId, followingId));
            }
        });
    }

    /** Applied from the follow events a few milliseconds after the follow, see FollowCounters. */
    @Override
    public FollowCountsResponse getCounts(String userId) {
        FollowCounts counts = mongo.findById(userId, FollowCounts.class);
        return counts == null
                ? new FollowCountsResponse(userId, 0, 0)
                : new FollowCountsResponse(userId, counts.getFollowers(), counts.getFollowing());
    }

    @Override
    public CursorPage<FollowResponse> getFollowers(String userId, String cursor, int limit) {
        return KeysetPagination.newestFirst(mongo, FollowEntity.class,
                        Criteria.where("followingId").is(userId), cursor, limit)
                .map(edge -> new FollowResponse(edge.getFollowerId(), edge.getCreatedAt()));
    }

    @Override
    public CursorPage<FollowResponse> getFollowing(String userId, String cursor, int limit) {
        return KeysetPagination.newestFirst(mongo, FollowEntity.class,
                        Criteria.where("followerId").is(userId), cursor, limit)
                .map(edge -> new FollowResponse(edge.getFollowingId(), edge.getCreatedAt()));
    }
}
