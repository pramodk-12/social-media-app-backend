package com.pramod.post.services.Impl;

import com.pramod.common.events.CommentCreatedEvent;
import com.pramod.common.events.CommentDeletedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.exception.BadRequestException;
import com.pramod.common.exception.ForbiddenException;
import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.common.exception.UnprocessableException;
import com.pramod.common.outbox.MongoTransactions;
import com.pramod.common.outbox.Outbox;
import com.pramod.common.pagination.CursorPage;
import com.pramod.common.pagination.KeysetPagination;
import com.pramod.common.time.Timestamps;
import com.pramod.post.dto.CommentResponse;
import com.pramod.post.entities.CommentEntity;
import com.pramod.post.entities.CommentRequest;
import com.pramod.post.entities.PostEntity;
import com.pramod.post.services.CommentService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Comments, with client retries recognised by their Idempotency-Key. Like a like, a comment never
 * writes the post: commentCount is applied from the comment events (see LikeServiceImpl for why).
 */
@Service
@RequiredArgsConstructor
public class CommentServiceImpl implements CommentService {

    static final int MAX_KEY_LENGTH = 255;

    private final MongoOperations mongo;
    private final MongoTransactions transactions;
    private final Outbox outbox;

    /**
     * With a key, the comment and a {@link CommentRequest} row named after the key commit together.
     * A retry with the same key breaks that row's primary key and rolls back, and the caller gets
     * the comment the first request made. Two copies of one request racing each other end the same
     * way: one commits, the other's write conflict is retried, and the retry finds the key taken.
     */
    @Override
    public Posted addComment(String postId, String userId, String text, String idempotencyKey) {
        if (idempotencyKey != null && (idempotencyKey.isBlank() || idempotencyKey.length() > MAX_KEY_LENGTH)) {
            throw new BadRequestException("Idempotency-Key must be 1 to " + MAX_KEY_LENGTH + " characters");
        }
        String requestHash = hash(postId, text);
        Instant now = Timestamps.now();
        try {
            CommentEntity comment = transactions.execute(() -> {
                PostEntity post = existingPost(postId);
                CommentEntity saved = mongo.insert(CommentEntity.builder()
                        .postId(postId).userId(userId).text(text).createdAt(now).build());
                if (idempotencyKey != null) {
                    mongo.insert(CommentRequest.builder()
                            .id(CommentRequest.idFor(userId, idempotencyKey))
                            .commentId(saved.getId())
                            .requestHash(requestHash)
                            .createdAt(now)
                            .build());
                }
                outbox.append(Topics.POST_EVENTS, postId, new CommentCreatedEvent(
                        saved.getId(), postId, userId, post.getUserId(), now.toString()));
                return saved;
            });
            return new Posted(CommentResponse.from(comment), false);
        } catch (DuplicateKeyException retried) {
            if (idempotencyKey == null) {
                throw retried; // comments have no other unique key: not a replay
            }
            return replay(userId, idempotencyKey, requestHash, retried);
        }
    }

    private Posted replay(String userId, String idempotencyKey, String requestHash, DuplicateKeyException cause) {
        CommentRequest earlier = mongo.findById(CommentRequest.idFor(userId, idempotencyKey), CommentRequest.class);
        if (earlier == null) {
            throw cause; // expired between the insert and this read: let the client retry
        }
        if (!earlier.getRequestHash().equals(requestHash)) {
            throw new UnprocessableException("This Idempotency-Key was already used for a different comment");
        }
        CommentEntity comment = mongo.findById(earlier.getCommentId(), CommentEntity.class);
        if (comment == null) {
            throw new ResourceNotFoundException("Comment", earlier.getCommentId()); // made, then deleted
        }
        return new Posted(CommentResponse.from(comment), true);
    }

    @Override
    public CursorPage<CommentResponse> getComments(String postId, String cursor, int limit) {
        existingPost(postId);
        return KeysetPagination.newestFirst(mongo, CommentEntity.class, Criteria.where("postId").is(postId), cursor, limit)
                .map(CommentResponse::from);
    }

    /** The comment's author may delete it, and so may the post's owner, who moderates their post. */
    @Override
    public void deleteComment(String postId, String commentId, String userId) {
        CommentEntity comment = mongo.findById(commentId, CommentEntity.class);
        if (comment == null || !comment.getPostId().equals(postId)) {
            throw new ResourceNotFoundException("Comment", commentId);
        }
        PostEntity post = existingPost(postId);
        if (!userId.equals(comment.getUserId()) && !userId.equals(post.getUserId())) {
            throw new ForbiddenException("Only the comment's author or the post's owner can delete it");
        }
        transactions.run(() -> {
            // Conditional, so of two concurrent deletes only one counts and announces it
            if (mongo.remove(query(where("_id").is(commentId)), CommentEntity.class).getDeletedCount() == 0) {
                return;
            }
            outbox.append(Topics.POST_EVENTS, postId,
                    new CommentDeletedEvent(commentId, postId, comment.getUserId(), post.getUserId()));
        });
    }

    private PostEntity existingPost(String postId) {
        PostEntity post = mongo.findById(postId, PostEntity.class);
        if (post == null) {
            throw new ResourceNotFoundException("Post", postId);
        }
        return post;
    }

    // What makes two requests "the same": the post and the words, not the key alone
    private static String hash(String postId, String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((postId + "\n" + text).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }
}
