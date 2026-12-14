package com.pramod.post.services;

import com.pramod.post.entities.LikeEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * Which of these posts has this person liked? One query for a whole page, answered by point
 * lookups on the unique (postId, userId) index, instead of one query per post.
 */
@Component
@RequiredArgsConstructor
public class LikedPosts {

    private final MongoOperations mongo;

    public Set<String> likedBy(String userId, Collection<String> postIds) {
        if (userId == null || postIds.isEmpty()) {
            return Set.of();
        }
        Query query = Query.query(where("postId").in(postIds).and("userId").is(userId));
        query.fields().include("postId");
        return mongo.find(query, LikeEntity.class).stream()
                .map(LikeEntity::getPostId)
                .collect(Collectors.toSet());
    }

    public boolean likedBy(String userId, String postId) {
        return !likedBy(userId, Set.of(postId)).isEmpty();
    }
}
