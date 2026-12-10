package com.pramod.follow.services;

import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.FollowDeletedEvent;
import com.pramod.common.exception.BadRequestException;
import com.pramod.common.pagination.CursorPage;
import com.pramod.follow.dto.FollowResponse;
import com.pramod.follow.entities.FollowEntity;
import com.pramod.follow.repositories.FollowRepository;
import com.pramod.follow.services.Impl.FollowServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FollowServiceImplTest {

    @Mock
    private FollowRepository followRepository;
    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Mock
    private MongoOperations mongo;

    @InjectMocks
    private FollowServiceImpl followService;

    @Test
    void follow_yourself_isRejected() {
        assertThrows(BadRequestException.class, () -> followService.follow("a", "a"));

        verifyNoInteractions(followRepository, kafkaTemplate);
    }

    @Test
    void follow_newEdge_insertsAndPublishesEvent() {
        followService.follow("a", "b");

        ArgumentCaptor<FollowEntity> saved = ArgumentCaptor.forClass(FollowEntity.class);
        verify(followRepository).insert(saved.capture());
        assertThat(saved.getValue().getFollowerId()).isEqualTo("a");
        assertThat(saved.getValue().getFollowingId()).isEqualTo("b");
        assertThat(saved.getValue().getCreatedAt()).isNotNull();
        verify(kafkaTemplate).send("follow.created", new FollowCreatedEvent("a", "b"));
    }

    @Test
    void follow_alreadyFollowing_isANoOpWithoutEvent() {
        // The unique (followerId, followingId) index rejects the second edge, also under a race
        when(followRepository.insert(any(FollowEntity.class)))
                .thenThrow(new DuplicateKeyException("E11000 duplicate key"));

        followService.follow("a", "b");

        verify(kafkaTemplate, never()).send(any(String.class), any());
    }

    @Test
    void unfollow_existingFollow_publishesEvent() {
        when(followRepository.deleteByFollowerIdAndFollowingId("a", "b")).thenReturn(1L);

        followService.unfollow("a", "b");

        verify(kafkaTemplate).send("follow.deleted", new FollowDeletedEvent("a", "b"));
    }

    @Test
    void unfollow_whenNotFollowing_publishesNothing() {
        when(followRepository.deleteByFollowerIdAndFollowingId("a", "b")).thenReturn(0L);

        followService.unfollow("a", "b");

        verify(kafkaTemplate, never()).send(any(String.class), any());
    }

    @Test
    void getFollowers_returnsTheFollowerSideOfEachEdge() {
        Instant since = Instant.parse("2026-01-01T00:00:00Z");
        FollowEntity edge = new FollowEntity("65f000000000000000000001", "fan", "star", since);
        when(mongo.find(any(Query.class), eq(FollowEntity.class))).thenReturn(List.of(edge));

        CursorPage<FollowResponse> page = followService.getFollowers("star", null, 20);

        assertThat(page.items()).containsExactly(new FollowResponse("fan", since));
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    void getFollowing_returnsTheFollowedSideOfEachEdge() {
        Instant since = Instant.parse("2026-01-01T00:00:00Z");
        FollowEntity edge = new FollowEntity("65f000000000000000000001", "fan", "star", since);
        when(mongo.find(any(Query.class), eq(FollowEntity.class))).thenReturn(List.of(edge));

        CursorPage<FollowResponse> page = followService.getFollowing("fan", null, 20);

        assertThat(page.items()).containsExactly(new FollowResponse("star", since));
    }
}
