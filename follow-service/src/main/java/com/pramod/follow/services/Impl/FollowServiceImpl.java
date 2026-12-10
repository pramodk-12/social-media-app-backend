package com.pramod.follow.services.Impl;

import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.FollowDeletedEvent;
import com.pramod.common.exception.BadRequestException;
import com.pramod.follow.entities.FollowEntity;
import com.pramod.follow.repositories.FollowRepository;
import com.pramod.follow.services.FollowService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
public class FollowServiceImpl implements FollowService {
    private final FollowRepository followRepository;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    @Override
    public void follow(String followerId, String followingId) {

        if (followerId.equals(followingId)) {
            throw new BadRequestException("You cannot follow yourself");
        }

        // Check-then-insert still races under concurrency; a unique index fixes that in Phase 2.
        // Checking that followingId is a real user needs a call to user-service (Phase 9).
        boolean exists = followRepository
                .findByFollowerIdAndFollowingId(followerId, followingId)
                .isPresent();

        if (exists) {
            return; // already following
        }

        FollowEntity follow = new FollowEntity();
        follow.setFollowerId(followerId);
        follow.setFollowingId(followingId);
        follow.setCreatedAt(Instant.now().toString());

        followRepository.save(follow);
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
    public List<String> getFollowers(String userId) {
        return followRepository.findByFollowingId(userId)
                .stream()
                .map(FollowEntity::getFollowerId)
                .toList();
    }

    @Override
    public List<String> getFollowing(String userId) {
        return followRepository.findByFollowerId(userId)
                .stream()
                .map(FollowEntity::getFollowingId)
                .toList();
    }
}
