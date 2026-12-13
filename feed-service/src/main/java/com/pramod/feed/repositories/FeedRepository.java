package com.pramod.feed.repositories;

import com.pramod.feed.entities.FeedEntity;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface FeedRepository extends MongoRepository<FeedEntity, String> {

    /** Removes a deleted post from every feed it was copied into. */
    long deleteByPostId(String postId);
}
