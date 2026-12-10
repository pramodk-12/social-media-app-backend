package com.pramod.follow.services.Impl;

import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.FollowDeletedEvent;
import com.pramod.common.exception.BadRequestException;
import com.pramod.common.pagination.CursorPage;
import com.pramod.common.pagination.KeysetPagination;
import com.pramod.common.time.Timestamps;
import com.pramod.follow.dto.FollowResponse;
import com.pramod.follow.entities.FollowEntity;
import com.pramod.follow.repositories.FollowRepository;
import com.pramod.follow.services.FollowService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class FollowServiceImpl implements FollowService {
    private final FollowRepository followRepository;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final MongoOperations mongo;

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
            followRepository.insert(follow);
        } catch (DuplicateKeyException e) {
            return; // already following: follow is idempotent, and nothing changed to announce
        }

        kafkaTemplate.send("follow.created",
                new FollowCreatedEvent(followerId, followingId));
    }

    @Override
    public void unfollow(String followerId, String followingId) {
        long deleted = followRepository.deleteByFollowerIdAndFollowingId(followerId, followingId);

        // Only announce a change that happened; unfollowing a stranger is a no-op
        if (deleted > 0) {
            kafkaTemplate.send("follow.deleted",
                    new FollowDeletedEvent(followerId, followingId));
        }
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
