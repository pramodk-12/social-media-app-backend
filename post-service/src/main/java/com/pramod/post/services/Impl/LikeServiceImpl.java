package com.pramod.post.services.Impl;

import com.pramod.common.events.PostLikedEvent;
import com.pramod.common.events.PostUnlikedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.common.outbox.MongoTransactions;
import com.pramod.common.outbox.Outbox;
import com.pramod.common.pagination.CursorPage;
import com.pramod.common.pagination.KeysetPagination;
import com.pramod.common.time.Timestamps;
import com.pramod.post.dto.LikeResponse;
import com.pramod.post.entities.LikeEntity;
import com.pramod.post.entities.PostEntity;
import com.pramod.post.services.LikeService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Service;

import java.time.Instant;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Likes, one per person per post.
 * <p>
 * A like writes only its own row and its event; it never writes the post. Updating likeCount here
 * made every like of a popular post write that one document, and MongoDB lets one transaction at a
 * time hold a write on a document: in a test of 100 people liking one post at once, about 70
 * requests failed with write conflicts after five retries. The count is now applied from the
 * post.liked event by {@code EngagementCounters}, one event at a time per post, so likes of a hot
 * post queue in Kafka instead of colliding in MongoDB.
 */
@Service
@RequiredArgsConstructor
public class LikeServiceImpl implements LikeService {

    private final MongoOperations mongo;
    private final MongoTransactions transactions;
    private final Outbox outbox;

    @Override
    public void like(String postId, String userId) {
        Instant now = Timestamps.now();
        try {
            transactions.run(() -> {
                PostEntity post = existingPost(postId);
                // A second like of the same post breaks the unique index: the transaction rolls
                // back, and the repeat counts nothing and announces nothing
                mongo.insert(LikeEntity.builder().postId(postId).userId(userId).createdAt(now).build());
                outbox.append(Topics.POST_EVENTS, postId,
                        new PostLikedEvent(postId, userId, post.getUserId(), now.toString()));
            });
        } catch (DuplicateKeyException alreadyLiked) {
            // Idempotent: the like is there, which is what the caller asked for
        }
    }

    @Override
    public void unlike(String postId, String userId) {
        transactions.run(() -> {
            long removed = mongo.remove(query(where("postId").is(postId).and("userId").is(userId)), LikeEntity.class)
                    .getDeletedCount();
            if (removed == 0) {
                return; // there was no like: nothing changed, nothing to announce
            }
            PostEntity post = mongo.findById(postId, PostEntity.class);
            if (post == null) {
                return; // the post is being deleted; its cleanup removes what is left
            }
            outbox.append(Topics.POST_EVENTS, postId, new PostUnlikedEvent(postId, userId, post.getUserId()));
        });
    }

    @Override
    public CursorPage<LikeResponse> getLikes(String postId, String cursor, int limit) {
        existingPost(postId);
        return KeysetPagination.newestFirst(mongo, LikeEntity.class, Criteria.where("postId").is(postId), cursor, limit)
                .map(like -> new LikeResponse(like.getUserId(), like.getCreatedAt()));
    }

    private PostEntity existingPost(String postId) {
        PostEntity post = mongo.findById(postId, PostEntity.class);
        if (post == null) {
            throw new ResourceNotFoundException("Post", postId);
        }
        return post;
    }
}
