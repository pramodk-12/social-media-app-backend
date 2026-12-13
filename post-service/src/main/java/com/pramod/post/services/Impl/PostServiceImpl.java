package com.pramod.post.services.Impl;

import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.events.PostDeletedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.exception.ForbiddenException;
import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.common.outbox.MongoTransactions;
import com.pramod.common.outbox.Outbox;
import com.pramod.common.pagination.CursorPage;
import com.pramod.common.pagination.KeysetPagination;
import com.pramod.common.time.Timestamps;
import com.pramod.post.dto.CreatePostRequest;
import com.pramod.post.dto.PostResponse;
import com.pramod.post.entities.PostEntity;
import com.pramod.post.repositories.PostRepository;
import com.pramod.post.services.PostService;
import com.pramod.post.storage.ImageStorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Service;


@Service
@RequiredArgsConstructor
public class PostServiceImpl implements PostService {

    private final PostRepository postRepository;
    private final ImageStorageService imageStorage;
    private final MongoTransactions transactions;
    private final Outbox outbox;
    private final MongoOperations mongo;

    /**
     * The image goes to disk; the post and its outbox event go to Mongo in one transaction.
     * Disk and database can't share a transaction, so if the database part fails the file
     * is deleted again: a compensating action instead of a rollback.
     */
    @Override
    public PostResponse createPost(String userId, CreatePostRequest request) {
        String imageKey = imageStorage.store(request.getImage());

        try {
            // A transaction run here instead of @Transactional: it has to finish inside this try
            // block, so a failure at commit time is compensated too
            PostEntity saved = transactions.execute(() ->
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

        outbox.append(Topics.POST_EVENTS, savedPost.getId(), new PostCreatedEvent(
                savedPost.getId(),
                savedPost.getUserId(),
                savedPost.getCaption(),
                savedPost.getCreatedAt().toString() // events carry ISO-8601 strings
        ));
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
     * The post and its post.deleted event commit together, under the post's id like post.created,
     * so every consumer sees the delete after the create. The image goes only after the commit:
     * deleted first, a failed transaction would leave a post whose image is gone.
     */
    @Override
    public void deletePost(String postId, String currentUserId) {
        PostEntity post = findPost(postId);
        if (!post.getUserId().equals(currentUserId)) {
            throw new ForbiddenException("You can only delete your own posts");
        }

        boolean deleted = transactions.execute(() -> {
            // Conditional, so of two concurrent deletes only one removes the post and announces it
            if (postRepository.deleteByIdAndUserId(postId, currentUserId) == 0) {
                return false;
            }
            outbox.append(Topics.POST_EVENTS, postId, new PostDeletedEvent(
                    postId, currentUserId, Timestamps.now().toString()));
            return true;
        });
        if (deleted) {
            imageStorage.deleteQuietly(post.getImageKey());
        }
    }

    private PostEntity findPost(String postId) {
        return postRepository.findById(postId)
                .orElseThrow(() -> new ResourceNotFoundException("Post", postId));
    }
}
