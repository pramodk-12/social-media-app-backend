package com.pramod.post.services.Impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.exception.ForbiddenException;
import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.common.pagination.CursorPage;
import com.pramod.common.pagination.KeysetPagination;
import com.pramod.common.time.Timestamps;
import com.pramod.post.dto.CreatePostRequest;
import com.pramod.post.dto.PostResponse;
import com.pramod.post.entities.OutboxEvent;
import com.pramod.post.entities.PostEntity;
import com.pramod.post.observability.TraceContexts;
import com.pramod.post.repositories.OutboxRepository;
import com.pramod.post.repositories.PostRepository;
import com.pramod.post.services.PostService;
import com.pramod.post.storage.ImageStorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;


@Service
@RequiredArgsConstructor
public class PostServiceImpl implements PostService {

    private static final String POST_CREATED_TOPIC = "post.created";

    private final PostRepository postRepository;
    private final OutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;
    private final ImageStorageService imageStorage;
    private final TransactionTemplate transactionTemplate;
    private final MongoOperations mongo;
    private final TraceContexts traceContexts;

    /**
     * The image goes to disk; the post and its outbox event go to Mongo in one transaction.
     * Disk and database can't share a transaction, so if the database part fails the file
     * is deleted again: a compensating action instead of a rollback.
     */
    @Override
    public PostResponse createPost(String userId, CreatePostRequest request) {
        String imageKey = imageStorage.store(request.getImage());

        try {
            // TransactionTemplate instead of @Transactional: the transaction has to finish
            // inside this try block, so a failure at commit time is compensated too
            PostEntity saved = transactionTemplate.execute(status ->
                    savePostWithOutboxEvent(userId, request.getCaption(), imageKey));
            return toResponse(saved);
        } catch (RuntimeException e) {
            imageStorage.deleteQuietly(imageKey);
            throw e;
        }
    }

    private PostEntity savePostWithOutboxEvent(String userId, String caption, String imageKey) {
        PostEntity savedPost = postRepository.save(PostEntity.builder()
                .userId(userId)
                .caption(caption)
                .imageKey(imageKey)
                .createdAt(Timestamps.now())
                .build());

        PostCreatedEvent postCreatedEvent = new PostCreatedEvent(
                savedPost.getId(),
                savedPost.getUserId(),
                savedPost.getCaption(),
                savedPost.getCreatedAt().toString() // events carry ISO-8601 strings
        );

        try {
            outboxRepository.save(OutboxEvent.builder()
                    .aggregateType("POST")
                    .aggregateId(savedPost.getId())
                    .eventType(POST_CREATED_TOPIC)
                    .payloadType(PostCreatedEvent.class.getName())
                    .payload(objectMapper.writeValueAsString(postCreatedEvent))
                    .status(OutboxEvent.STATUS_NEW)
                    .createdAt(Timestamps.now())
                    .traceContext(traceContexts.current())
                    .build());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize post event", e);
        }

        return savedPost;
    }

    @Override
    public CursorPage<PostResponse> getPostsByUser(String userId, String cursor, int limit) {
        return KeysetPagination.newestFirst(mongo, PostEntity.class,
                        Criteria.where("userId").is(userId), cursor, limit)
                .map(this::toResponse);
    }

    @Override
    public PostResponse getPostById(String postId) {
        return toResponse(findPost(postId));
    }

    // Storing only the key means the image host (gateway today, a CDN later) is pure configuration
    private PostResponse toResponse(PostEntity post) {
        String imageUrl = post.getImageKey() != null
                ? imageStorage.publicUrl(post.getImageKey())
                : post.getImageUrl(); // posts created before imageKey existed
        return PostResponse.from(post, imageUrl);
    }

    /**
     * Posts are public, so a non-owner gets 403 rather than 404: there is nothing to hide.
     * Feeds still list the deleted post until post.deleted events exist (Phase 5).
     */
    @Override
    public void deletePost(String postId, String currentUserId) {
        PostEntity post = findPost(postId);
        if (!post.getUserId().equals(currentUserId)) {
            throw new ForbiddenException("You can only delete your own posts");
        }

        postRepository.delete(post);
        imageStorage.deleteQuietly(post.getImageKey());
    }

    private PostEntity findPost(String postId) {
        return postRepository.findById(postId)
                .orElseThrow(() -> new ResourceNotFoundException("Post", postId));
    }
}
