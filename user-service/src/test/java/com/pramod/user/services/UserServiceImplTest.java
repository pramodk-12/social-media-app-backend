package com.pramod.user.services;

import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.user.dto.UpdateProfileRequest;
import com.pramod.user.dto.UserDto;
import com.pramod.user.entities.UserEntity;
import com.pramod.user.repositories.UserRepository;
import com.pramod.user.services.Impl.UserServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("User Service Implementation - Unit Tests")
class UserServiceImplTest {

    @Mock
    private UserRepository userRepository;

    @InjectMocks
    private UserServiceImpl userService;

    private UserEntity userEntity;

    @BeforeEach
    void setUp() {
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
    void updateProfile_changesOnlyTheFieldsSent() {
        when(userRepository.findById("123")).thenReturn(Optional.of(userEntity));
        when(userRepository.save(any(UserEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));

        UserEntity updated = userService.updateProfile("123", new UpdateProfileRequest(null, "Distributed systems"));

        assertEquals("Distributed systems", updated.getBio());
        assertEquals("Vijay", updated.getName());              // not sent, so unchanged
        assertEquals("vijay_dev", updated.getUsername());       // never editable here
        assertEquals("vijay@example.com", updated.getEmail());
    }

    @Test
    void updateProfile_unknownUser_ThrowsNotFound() {
        when(userRepository.findById("999")).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> userService.updateProfile("999", new UpdateProfileRequest("Name", null)));
        verify(userRepository, never()).save(any());
    }
}
