package com.pramod.post.services;

import com.mongodb.client.result.DeleteResult;
import com.pramod.common.events.PostLikedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.common.outbox.MongoTransactions;
import com.pramod.common.outbox.Outbox;
import com.pramod.post.entities.LikeEntity;
import com.pramod.post.entities.PostEntity;
import com.pramod.post.services.Impl.LikeServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.UpdateDefinition;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LikeServiceImplTest {

    @Mock
    private MongoOperations mongo;
    @Mock
    private MongoTransactions transactions;
    @Mock
    private Outbox outbox;

    private LikeServiceImpl likes;

    @BeforeEach
    void setUp() {
        likes = new LikeServiceImpl(mongo, transactions, outbox);
        lenient().doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(transactions).run(any());
    }

    @Test
    void like_recordsTheLikeAndAnnouncesItUnderThePostId_withoutWritingThePost() {
        when(mongo.findById("post-1", PostEntity.class)).thenReturn(PostEntity.builder().id("post-1").userId("author").build());

        likes.like("post-1", "fan");

        verify(mongo).insert(argThat((LikeEntity like) -> like.getUserId().equals("fan")));
        verify(outbox).append(eq(Topics.POST_EVENTS), eq("post-1"),
                argThat((PostLikedEvent e) -> e.getUserId().equals("fan") && e.getAuthorId().equals("author")));
        verify(mongo, never()).updateFirst(any(Query.class), any(UpdateDefinition.class), eq(PostEntity.class));
    }

    @Test
    void like_aSecondTime_isQuietlyNothing() {
        doThrow(new DuplicateKeyException("one_like_per_user")).when(transactions).run(any());

        assertThatCode(() -> likes.like("post-1", "fan")).doesNotThrowAnyException();
    }

    @Test
    void like_ofAPostThatDoesNotExist_isNotFound_andWritesNothing() {
        assertThatThrownBy(() -> likes.like("missing", "fan")).isInstanceOf(ResourceNotFoundException.class);

        verify(mongo, never()).insert(any(LikeEntity.class));
        verifyNoInteractions(outbox);
    }

    @Test
    void unlike_withoutALike_announcesNothing() {
        when(mongo.remove(any(Query.class), eq(LikeEntity.class))).thenReturn(DeleteResult.acknowledged(0));

        likes.unlike("post-1", "fan");

        verifyNoInteractions(outbox);
    }
}
