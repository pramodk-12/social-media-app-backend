package com.pramod.auth.services;

import com.pramod.auth.dto.RegisterRequestDto;
import com.pramod.auth.entities.AuthUserEntity;
import com.pramod.auth.kafka.KafkaProducer;
import com.pramod.auth.repositories.UserRepository;
import com.pramod.auth.services.impl.AuthServiceImpl;
import com.pramod.common.exception.ConflictException;
import com.pramod.common.security.JwtTokenUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceImplTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private BCryptPasswordEncoder passwordEncoder;
    @Mock
    private JwtTokenUtil jwtTokenUtil;
    @Mock
    private KafkaProducer kafkaProducer;

    @InjectMocks
    private AuthServiceImpl authService;

    @Test
    void register_storesUsernameAndEmailLowercase() {
        when(userRepository.findByUsername(any())).thenReturn(Optional.empty());
        when(userRepository.findByEmail(any())).thenReturn(Optional.empty());

        authService.register(new RegisterRequestDto("Alice", "Alice@Example.COM", "password123"));

        verify(userRepository).findByUsername("alice");
        verify(userRepository).insert(argThat((AuthUserEntity user) ->
                user.getUsername().equals("alice") && user.getEmail().equals("alice@example.com")));
    }

    @Test
    void register_losingAConcurrentRace_is409_andPublishesNothing() {
        // Both requests passed the existence check; the unique index rejects the second insert
        when(userRepository.findByUsername(any())).thenReturn(Optional.empty());
        when(userRepository.findByEmail(any())).thenReturn(Optional.empty());
        when(userRepository.insert(any(AuthUserEntity.class))).thenThrow(new DuplicateKeyException("E11000"));

        assertThrows(ConflictException.class,
                () -> authService.register(new RegisterRequestDto("alice", "alice@example.com", "password123")));

        verifyNoInteractions(kafkaProducer);
    }
}
