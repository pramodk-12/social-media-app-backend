package com.pramod.post.services;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pramod.common.exception.ForbiddenException;
import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.post.dto.CreatePostRequest;
import com.pramod.post.dto.PostResponse;
import com.pramod.post.entities.OutboxEvent;
import com.pramod.post.entities.PostEntity;
import com.pramod.post.observability.TraceContexts;
import com.pramod.post.repositories.OutboxRepository;
import com.pramod.post.repositories.PostRepository;
import com.pramod.post.services.Impl.PostServiceImpl;
import com.pramod.post.storage.ImageStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PostServiceImplTest {

    private static final String OWNER = "owner-1";

    @Mock
    private PostRepository postRepository;
    @Mock
    private OutboxRepository outboxRepository;
    @Mock
    private ImageStorageService imageStorage;
    @Mock
    private TransactionTemplate transactionTemplate;
    @Mock
    private MongoOperations mongo;
    @Mock
    private TraceContexts traceContexts;

    private PostServiceImpl postService;

    @BeforeEach
    void setUp() {
        postService = new PostServiceImpl(postRepository, outboxRepository, new ObjectMapper(),
                imageStorage, transactionTemplate, mongo, traceContexts);
    }

    private void runTransactionsInline() {
        when(transactionTemplate.execute(any())).thenAnswer(invocation ->
                invocation.<TransactionCallback<?>>getArgument(0).doInTransaction(null));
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
        verify(transactionTemplate).execute(any());
        verify(outboxRepository).save(argThat((OutboxEvent event) ->
                "post.created".equals(event.getEventType()) && "post-1".equals(event.getAggregateId())));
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
    void deletePost_byOwner_deletesPostAndImage() {
        PostEntity post = post(OWNER);
        when(postRepository.findById("post-1")).thenReturn(Optional.of(post));

        postService.deletePost("post-1", OWNER);

        verify(postRepository).delete(post);
        verify(imageStorage).deleteQuietly("img.png");
    }

    @Test
    void deletePost_bySomeoneElse_isForbiddenAndDeletesNothing() {
        when(postRepository.findById("post-1")).thenReturn(Optional.of(post(OWNER)));

        assertThrows(ForbiddenException.class, () -> postService.deletePost("post-1", "attacker"));

        verify(postRepository, never()).delete(any());
        verifyNoInteractions(imageStorage);
    }

    @Test
    void deletePost_unknownPost_throwsNotFound() {
        when(postRepository.findById("missing")).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> postService.deletePost("missing", OWNER));
    }
}
