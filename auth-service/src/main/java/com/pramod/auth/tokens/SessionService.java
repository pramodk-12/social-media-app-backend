package com.pramod.auth.tokens;

import com.pramod.auth.dto.AuthResponse;
import com.pramod.auth.entities.AuthUserEntity;
import com.pramod.auth.repositories.UserRepository;
import com.pramod.common.exception.UnauthorizedException;
import com.pramod.common.time.Timestamps;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Sessions and their refresh tokens.
 * <p>
 * <b>Why two tokens.</b> The gateway checks an access token on its own, from its signature, without
 * asking anyone: that is what lets it scale, and also why an access token cannot be taken back. So it
 * is short-lived (15 minutes), and the refresh token, which this service checks against its database
 * on every use, is where a session can be ended: by logout, by disabling the account, or by the
 * reuse rule below.
 * <p>
 * <b>Rotation and reuse detection</b> (OAuth 2.0 Security Best Current Practice, section 4.14). Each
 * refresh token works once: exchanging it marks it used and returns a new one. A used token that is
 * presented again means two parties hold it, the user and whoever copied it, and nothing says which is
 * which, so the whole session is revoked: both have to log in again, and only one of them can.
 * <p>
 * <b>Concurrency.</b> Marking a token used is a single conditional findAndModify, so of two refreshes
 * racing with the same token exactly one gets it; the other is seen as reuse. A refresh is accepted
 * only while its session is live, which closes the remaining gap: a new token issued just before
 * its session was revoked still fails on first use.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionService {

    private static final String INVALID = "Invalid or expired refresh token";
    private static final String ACTIVE = "ACTIVE";
    private static final int TOKEN_BYTES = 32;

    private final MongoTemplate mongo;
    private final UserRepository users;
    private final AccessTokenIssuer accessTokens;
    private final TokenProperties properties;
    private final MeterRegistry meterRegistry;
    private final SecureRandom random = new SecureRandom();

    /** After a successful login: a new session, its first refresh token, and an access token. */
    public AuthResponse start(AuthUserEntity user) {
        Instant now = Timestamps.now();
        SessionEntity session = SessionEntity.builder()
                .id(UUID.randomUUID().toString())
                .userId(user.getId())
                .createdAt(now)
                .expiresAt(now.plus(properties.sessionMaxAge()))
                .build();
        mongo.insert(session);
        issued("password");
        return tokens(user, session, now);
    }

    /** Exchanges a refresh token for a new pair. 401 for any token that is not live, with one message for all. */
    public AuthResponse refresh(String presented) {
        Instant now = Timestamps.now();
        String id = hash(presented);

        RefreshTokenEntity token = mongo.findAndModify(
                query(where("id").is(id).and("usedAt").is(null).and("expiresAt").gt(now)),
                new Update().set("usedAt", now),
                FindAndModifyOptions.options().returnNew(true),
                RefreshTokenEntity.class);

        if (token == null) {
            RefreshTokenEntity known = mongo.findById(id, RefreshTokenEntity.class);
            if (known != null && known.getUsedAt() != null) {
                revoke(known.getSessionId(), "reuse", now);
                log.warn("Refresh token used twice: revoked session {} (first used {})",
                        known.getSessionId(), known.getUsedAt());
                throw rejected("reused");
            }
            throw rejected(known == null ? "unknown" : "expired");
        }

        SessionEntity session = mongo.findById(token.getSessionId(), SessionEntity.class);
        if (session == null || session.getRevokedAt() != null || !session.getExpiresAt().isAfter(now)) {
            throw rejected("session_ended");
        }

        AuthUserEntity user = users.findById(session.getUserId())
                .filter(u -> ACTIVE.equals(u.getAccountStatus()))
                .orElse(null);
        if (user == null) {
            revoke(session.getId(), "account_inactive", now);
            throw rejected("account_inactive");
        }

        issued("refresh");
        return tokens(user, session, now);
    }

    /**
     * Ends the session the token belongs to, used or not. Says nothing about whether the token was
     * valid: logout succeeds either way, so it can't be used to test tokens.
     */
    public void logout(String presented) {
        RefreshTokenEntity known = mongo.findById(hash(presented), RefreshTokenEntity.class);
        if (known != null) {
            revoke(known.getSessionId(), "logout", Timestamps.now());
        }
    }

    private AuthResponse tokens(AuthUserEntity user, SessionEntity session, Instant now) {
        String refreshToken = newToken();
        Instant refreshExpires = earliest(now.plus(properties.refreshTokenTtl()), session.getExpiresAt());
        mongo.insert(RefreshTokenEntity.builder()
                .id(hash(refreshToken))
                .sessionId(session.getId())
                .issuedAt(now)
                .expiresAt(refreshExpires)
                .build());

        return new AuthResponse(
                accessTokens.issue(user.getId(), user.getUsername(), session.getId()),
                "Bearer",
                accessTokens.lifetimeSeconds(),
                refreshToken,
                Duration.between(now, refreshExpires).toSeconds());
    }

    private void revoke(String sessionId, String reason, Instant now) {
        mongo.updateFirst(
                query(where("id").is(sessionId).and("revokedAt").is(null)),
                new Update().set("revokedAt", now).set("revokedReason", reason),
                SessionEntity.class);
    }

    private String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Instant earliest(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    private void issued(String grant) {
        Counter.builder("auth.tokens.issued")
                .description("Token pairs issued: at login (password) or in exchange for a refresh token (refresh)")
                .tag("grant", grant)
                .register(meterRegistry)
                .increment();
    }

    private UnauthorizedException rejected(String reason) {
        Counter.builder("auth.refresh.rejected")
                .description("Refresh tokens refused, by reason; reused means a used token came back and its session was revoked")
                .tag("reason", reason)
                .register(meterRegistry)
                .increment();
        return new UnauthorizedException(INVALID);
    }
}
