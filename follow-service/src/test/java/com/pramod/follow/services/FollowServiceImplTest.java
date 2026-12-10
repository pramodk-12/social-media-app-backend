package com.pramod.follow.services;

import com.pramod.common.events.FollowDeletedEvent;
import com.pramod.common.exception.BadRequestException;
import com.pramod.follow.repositories.FollowRepository;
import com.pramod.follow.services.Impl.FollowServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FollowServiceImplTest {

    @Mock
    private FollowRepository followRepository;
    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;

    @InjectMocks
    private FollowServiceImpl followService;

    @Test
    void follow_yourself_isRejected() {
        assertThrows(BadRequestException.class, () -> followService.follow("a", "a"));

        verifyNoInteractions(followRepository, kafkaTemplate);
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
}
