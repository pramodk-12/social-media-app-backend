package com.pramod.auth.tokens;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * One login: it starts at login, and every refresh token issued since belongs to it. Revoking it
 * (logout, or a refresh token used twice) ends them all at once, including one issued an instant
 * before the revocation, because a refresh is only accepted while its session is live.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "sessions")
public class SessionEntity {

    @Id
    private String id;

    @Indexed
    private String userId;

    private Instant createdAt;

    /** The absolute end (security.tokens.session-max-age). MongoDB deletes the document then (TTL index). */
    @Indexed(expireAfterSeconds = 0)
    private Instant expiresAt;

    private Instant revokedAt;

    /** "logout" or "reuse": why it ended early. */
    private String revokedReason;
}
