package com.pramod.follow.repositories;

import com.pramod.follow.entities.FollowEntity;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface FollowRepository extends MongoRepository<FollowEntity, String> {

    /** Returns how many follow records were deleted (0 or 1). */
    long deleteByFollowerIdAndFollowingId(String followerId, String followingId);
}
