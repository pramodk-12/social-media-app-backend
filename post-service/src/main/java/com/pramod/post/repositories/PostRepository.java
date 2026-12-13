package com.pramod.post.repositories;

import com.pramod.post.entities.PostEntity;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface PostRepository extends MongoRepository<PostEntity, String> {

    /** Deletes the post only if this user owns it; returns how many were deleted (0 or 1). */
    long deleteByIdAndUserId(String id, String userId);
}
