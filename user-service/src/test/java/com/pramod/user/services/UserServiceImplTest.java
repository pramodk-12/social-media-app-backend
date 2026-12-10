package com.pramod.user.services;

import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.user.dto.UpdateProfileRequest;
import com.pramod.user.dto.UserDto;
import com.pramod.user.entities.UserEntity;
import com.pramod.user.repositories.UserRepository;
import com.pramod.user.services.Impl.UserServiceImpl;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("User Service Implementation - Unit Tests")
class UserServiceImplTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private MongoOperations mongo;

    private UserServiceImpl userService;
    private UserEntity userEntity;

    @BeforeEach
    void setUp() {
        userService = new UserServiceImpl(userRepository, mongo);
        userEntity = UserEntity.builder()
                .id("123")
                .username("vijay_dev")
                .email("vijay@example.com")
                .name("Vijay")
                .bio("Java Developer")
                .accountStatus("ACTIVE")
                .build();
    }

    @Test
    void createUser_keepsTheAuthServiceId() {
        UserDto dto = UserDto.builder().id("123").username("vijay_dev").email("vijay@example.com").build();

        userService.createUser(dto);

        verify(userRepository).save(argThat(user -> "123".equals(user.getId())));
    }

    @Test
    void getUserById_Success() {
        when(userRepository.findById("123")).thenReturn(Optional.of(userEntity));

        assertEquals("vijay_dev", userService.getUserById("123").getUsername());
    }

    @Test
    void getUserById_NotFound_ThrowsNotFound() {
        when(userRepository.findById("999")).thenReturn(Optional.empty());

        ResourceNotFoundException exception =
                assertThrows(ResourceNotFoundException.class, () -> userService.getUserById("999"));
        assertEquals("User not found: 999", exception.getMessage());
    }

    @Test
    void updateProfile_setsOnlyTheFieldsSent_inOneAtomicUpdate() {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(UserEntity.class)))
                .thenReturn(userEntity);

        userService.updateProfile("123", new UpdateProfileRequest(null, "Distributed systems"));

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class), eq(UserEntity.class));
        // Only bio is touched: name, username and email are never written back
        assertEquals(new Document("$set", new Document("bio", "Distributed systems")), update.getValue().getUpdateObject());
        verify(userRepository, never()).save(any());
    }

    @Test
    void updateProfile_unknownUser_ThrowsNotFound() {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(UserEntity.class)))
                .thenReturn(null);

        assertThrows(ResourceNotFoundException.class,
                () -> userService.updateProfile("999", new UpdateProfileRequest("Name", null)));
    }

    @Test
    void updateProfile_withNothingToChange_writesNothing() {
        when(userRepository.findById("123")).thenReturn(Optional.of(userEntity));

        assertEquals(userEntity, userService.updateProfile("123", new UpdateProfileRequest(null, null)));

        verifyNoInteractions(mongo);
    }
}
