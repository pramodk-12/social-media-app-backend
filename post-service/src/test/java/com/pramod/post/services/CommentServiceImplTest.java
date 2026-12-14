package com.pramod.post.services;

import com.pramod.common.exception.BadRequestException;
import com.pramod.common.exception.ForbiddenException;
import com.pramod.common.exception.UnprocessableException;
import com.pramod.common.outbox.MongoTransactions;
import com.pramod.common.outbox.Outbox;
import com.pramod.post.entities.CommentEntity;
import com.pramod.post.entities.CommentRequest;
import com.pramod.post.entities.PostEntity;
import com.pramod.post.services.Impl.CommentServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CommentServiceImplTest {

    @Mock
    private MongoOperations mongo;
    @Mock
    private MongoTransactions transactions;
    @Mock
    private Outbox outbox;

    private CommentServiceImpl comments;

    private final CommentEntity first =
            CommentEntity.builder().id("c-1").postId("post-1").userId("fan").text("hi").build();

    @BeforeEach
    void setUp() {
        comments = new CommentServiceImpl(mongo, transactions, outbox);
    }

    @Test
    void anOverlongIdempotencyKey_isRejectedBeforeAnythingIsWritten() {
        assertThatThrownBy(() -> comments.addComment("post-1", "fan", "hi", "k".repeat(256)))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(transactions, outbox);
    }

    @Test
    void aRetryWithTheSameKeyAndWords_getsTheFirstCommentBack() {
        theKeyWasFirstUsedFor("hi");
        when(mongo.findById("c-1", CommentEntity.class)).thenReturn(first);

        CommentService.Posted posted = comments.addComment("post-1", "fan", "hi", "key-1");

        assertThat(posted.replayed()).isTrue();
        assertThat(posted.comment().id()).isEqualTo("c-1");
    }

    @Test
    void theSameKeyForOtherWords_isUnprocessable() {
        theKeyWasFirstUsedFor("hi");

        assertThatThrownBy(() -> comments.addComment("post-1", "fan", "something else", "key-1"))
                .isInstanceOf(UnprocessableException.class);
    }

    @Test
    void aDuplicateWithoutAKey_isNotTakenForARetry() {
        DuplicateKeyException duplicate = new DuplicateKeyException("_id");
        when(transactions.execute(any())).thenThrow(duplicate);

        assertThatThrownBy(() -> comments.addComment("post-1", "fan", "hi", null)).isSameAs(duplicate);
    }

    @Test
    void aStranger_cannotDeleteSomeoneElsesComment_onSomeoneElsesPost() {
        when(mongo.findById("c-1", CommentEntity.class)).thenReturn(first);
        when(mongo.findById("post-1", PostEntity.class))
                .thenReturn(PostEntity.builder().id("post-1").userId("author").build());

        assertThatThrownBy(() -> comments.deleteComment("post-1", "c-1", "stranger"))
                .isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(transactions, outbox);
    }

    /** An earlier request with key-1 committed, so this one's insert of the key's row fails. */
    private void theKeyWasFirstUsedFor(String text) {
        when(transactions.execute(any())).thenThrow(new DuplicateKeyException("comment_requests"));
        when(mongo.findById(CommentRequest.idFor("fan", "key-1"), CommentRequest.class)).thenReturn(
                CommentRequest.builder().id("fan:key-1").commentId("c-1").requestHash(hash("post-1", text)).build());
    }

    private static String hash(String postId, String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((postId + "\n" + text).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
