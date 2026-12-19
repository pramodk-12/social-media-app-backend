package com.pramod.auth.services.impl;

import com.pramod.auth.dto.AuthResponse;
import com.pramod.auth.dto.LoginRequestDto;
import com.pramod.auth.dto.RefreshRequest;
import com.pramod.auth.dto.RegisterRequestDto;
import com.pramod.auth.dto.RegisterResponse;
import com.pramod.auth.entities.AuthUserEntity;
import com.pramod.auth.repositories.UserRepository;
import com.pramod.auth.services.AuthService;
import com.pramod.auth.tokens.SessionService;
import com.pramod.common.events.Topics;
import com.pramod.common.events.UserCreatedEvent;
import com.pramod.common.exception.ConflictException;
import com.pramod.common.exception.UnauthorizedException;
import com.pramod.common.outbox.MongoTransactions;
import com.pramod.common.outbox.Outbox;
import com.pramod.common.time.Timestamps;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Locale;


@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    // Same message for unknown user and wrong password, so login can't be used to probe usernames
    private static final String INVALID_CREDENTIALS = "Invalid username or password";

    private final UserRepository userRepository;
    private final BCryptPasswordEncoder passwordEncoder;
    private final SessionService sessions;
    private final MongoTransactions transactions;
    private final Outbox outbox;

    @Override
    public RegisterResponse register(RegisterRequestDto request) {
        String username = normalize(request.username());
        String email = normalize(request.email());

        // Fast path with a specific message. Not a guarantee: a concurrent request can
        // register the same name between this check and the insert below.
        if (userRepository.findByUsername(username).isPresent()) {
            throw new ConflictException("Username already taken");
        }
        if (userRepository.findByEmail(email).isPresent()) {
            throw new ConflictException("Email already registered");
        }

        AuthUserEntity user = AuthUserEntity.builder()
                .username(username)
                .email(email)
                .passwordHash(passwordEncoder.encode(request.password()))
                .accountCreatedAt(Timestamps.now())
                .accountStatus("ACTIVE")
                .build();

        try {
            // The account and its user.created event commit together: no account without a
            // profile downstream, and no profile for an account that was never stored
            transactions.run(() -> {
                userRepository.insert(user);
                outbox.append(Topics.USER_EVENTS, user.getId(), new UserCreatedEvent(
                        user.getId(),
                        user.getUsername(),
                        user.getEmail(),
                        user.getAccountCreatedAt().toString()
                ));
            });
        } catch (DuplicateKeyException e) {
            // The guarantee: the unique index rejected the loser of that race
            throw new ConflictException("Username or email already registered");
        }

        return new RegisterResponse(user.getId(), user.getUsername());
    }


    @Override
    public AuthResponse login(LoginRequestDto request) {
        AuthUserEntity user = userRepository.findByUsername(normalize(request.username()))
                .orElseThrow(() -> new UnauthorizedException(INVALID_CREDENTIALS));
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new UnauthorizedException(INVALID_CREDENTIALS);
        }
        // A disabled account gets the same answer as a wrong password: no hint that the name exists
        if (!"ACTIVE".equals(user.getAccountStatus())) {
            throw new UnauthorizedException(INVALID_CREDENTIALS);
        }

        return sessions.start(user);
    }

    @Override
    public AuthResponse refresh(RefreshRequest request) {
        return sessions.refresh(request.refreshToken());
    }

    @Override
    public void logout(RefreshRequest request) {
        sessions.logout(request.refreshToken());
    }

    // Lowercase on the way in, so lookups and the unique indexes are effectively case-insensitive
    private static String normalize(String value) {
        return value.trim().toLowerCase(Locale.ROOT);
    }
}
