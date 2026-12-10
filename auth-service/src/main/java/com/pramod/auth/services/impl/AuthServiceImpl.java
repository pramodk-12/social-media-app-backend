package com.pramod.auth.services.impl;

import com.pramod.auth.dto.AuthResponse;
import com.pramod.auth.dto.LoginRequestDto;
import com.pramod.auth.dto.RegisterRequestDto;
import com.pramod.auth.dto.RegisterResponse;
import com.pramod.auth.entities.AuthUserEntity;
import com.pramod.auth.kafka.KafkaProducer;
import com.pramod.auth.repositories.UserRepository;
import com.pramod.auth.services.AuthService;
import com.pramod.common.events.UserCreatedEvent;
import com.pramod.common.exception.ConflictException;
import com.pramod.common.exception.UnauthorizedException;
import com.pramod.common.security.JwtTokenUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Instant;


@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    // Same message for unknown user and wrong password, so login can't be used to probe usernames
    private static final String INVALID_CREDENTIALS = "Invalid username or password";

    private final UserRepository userRepository;
    private final BCryptPasswordEncoder passwordEncoder;
    private final JwtTokenUtil jwtTokenUtil;
    private final KafkaProducer kafkaProducer;

    @Override
    public RegisterResponse register(RegisterRequestDto request) {
        // Check-then-insert can still race under concurrency; Phase 2's unique indexes close that gap
        if (userRepository.findByUsername(request.username()).isPresent()) {
            throw new ConflictException("Username already taken");
        }

        if (userRepository.findByEmail(request.email()).isPresent()) {
            throw new ConflictException("Email already registered");
        }

        AuthUserEntity user = AuthUserEntity.builder()
                .username(request.username())
                .email(request.email())
                .passwordHash(passwordEncoder.encode(request.password()))
                .accountCreatedAt(Instant.now().toString())
                .accountStatus("ACTIVE")
                .build();
        userRepository.save(user);

        UserCreatedEvent event = new UserCreatedEvent(
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                user.getAccountCreatedAt()
        );

        kafkaProducer.sendUserCreatedEvent(event);
        return new RegisterResponse(user.getId(), user.getUsername());
    }


    @Override
    public AuthResponse login(LoginRequestDto request) {
        AuthUserEntity user = userRepository.findByUsername(request.username())
                .orElseThrow(() -> new UnauthorizedException(INVALID_CREDENTIALS));
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new UnauthorizedException(INVALID_CREDENTIALS);
        }

        String token = jwtTokenUtil.generateToken(user.getUsername(), user.getId());
        return new AuthResponse(token, "Bearer", jwtTokenUtil.getExpirationTime() / 1000);
    }
}
