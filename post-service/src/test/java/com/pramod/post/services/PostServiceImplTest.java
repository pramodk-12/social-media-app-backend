package com.pramod.post.services;

import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.events.PostDeletedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.exception.ForbiddenException;
import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.common.outbox.MongoTransactions;
import com.pramod.common.outbox.Outbox;
import com.pramod.post.dto.CreatePostRequest;
import com.pramod.post.dto.PostResponse;
import com.pramod.post.entities.PostEntity;
import com.pramod.post.repositories.PostRepository;
import com.pramod.post.services.Impl.PostServiceImpl;
import com.pramod.post.storage.ImageStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoOperations;

import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PostServiceImplTest {

    private static final String OWNER = "owner-1";

    @Mock
    private PostRepository postRepository;
    @Mock
    private ImageStorageService imageStorage;
    @Mock
    private MongoTransactions transactions;
    @Mock
    private Outbox outbox;
    @Mock
    private MongoOperations mongo;
    @Mock
    private LikedPosts likedPosts;

    private PostServiceImpl postService;

    @BeforeEach
    void setUp() {
        postService = new PostServiceImpl(postRepository, imageStorage, transactions, outbox, mongo, likedPosts);
    }

    private void runTransactionsInline() {
        when(transactions.execute(any())).thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(0).get());
    }

    private static CreatePostRequest request() {
        CreatePostRequest request = new CreatePostRequest();
        request.setCaption("Hello");
        return request;
    }

    private static PostEntity post(String ownerId) {
        return PostEntity.builder().id("post-1").userId(ownerId).imageKey("img.png").build();
    }

    @Test
    void createPost_savesPostAndOutboxEventInOneTransaction() {
        runTransactionsInline();
        when(imageStorage.store(any())).thenReturn("img.png");
        when(imageStorage.publicUrl("img.png")).thenReturn("http://gateway/images/img.png");
        when(postRepository.save(any())).thenAnswer(invocation -> {
            PostEntity saved = invocation.getArgument(0);
            saved.setId("post-1");
            return saved;
        });

        PostResponse response = postService.createPost(OWNER, request());

        assertEquals("post-1", response.id());
        assertEquals("http://gateway/images/img.png", response.imageUrl());
        verify(transactions).execute(any());
        verify(outbox).append(eq(Topics.POST_EVENTS), eq("post-1"),
                argThat((PostCreatedEvent event) -> "post-1".equals(event.getPostId())));
    }

    @Test
    void createPost_whenDatabaseFails_deletesTheStoredImage() {
        runTransactionsInline();
        when(imageStorage.store(any())).thenReturn("img.png");
        when(postRepository.save(any())).thenThrow(new IllegalStateException("Mongo down"));

        assertThrows(IllegalStateException.class, () -> postService.createPost(OWNER, request()));

        verify(imageStorage).deleteQuietly("img.png");
    }

    @Test
    void deletePost_byOwner_deletesPostAndImage_andRecordsPostDeletedUnderThePostId() {
        runTransactionsInline();
        when(postRepository.findById("post-1")).thenReturn(Optional.of(post(OWNER)));
        when(postRepository.deleteByIdAndUserId("post-1", OWNER)).thenReturn(1L);

        postService.deletePost("post-1", OWNER);

        verify(outbox).append(eq(Topics.POST_EVENTS), eq("post-1"),
                argThat((PostDeletedEvent event) -> "post-1".equals(event.getPostId())));
        verify(imageStorage).deleteQuietly("img.png");
    }

    @Test
    void deletePost_lostToAConcurrentDelete_announcesNothing_andKeepsTheImageForTheWinner() {
        runTransactionsInline();
        when(postRepository.findById("post-1")).thenReturn(Optional.of(post(OWNER)));
        when(postRepository.deleteByIdAndUserId("post-1", OWNER)).thenReturn(0L);

        postService.deletePost("post-1", OWNER);

        verifyNoInteractions(outbox, imageStorage);
    }

    @Test
    void deletePost_bySomeoneElse_isForbiddenAndDeletesNothing() {
        when(postRepository.findById("post-1")).thenReturn(Optional.of(post(OWNER)));

        assertThrows(ForbiddenException.class, () -> postService.deletePost("post-1", "attacker"));

        verify(postRepository, never()).deleteByIdAndUserId(any(), any());
        verifyNoInteractions(imageStorage, outbox);
    }

    @Test
    void deletePost_unknownPost_throwsNotFound() {
        when(postRepository.findById("missing")).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> postService.deletePost("missing", OWNER));
    }
}
