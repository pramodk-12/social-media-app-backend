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
 * A refresh token, stored as the SHA-256 hash of its value, never the value itself: someone who reads
 * this collection (a backup, a leaked dump) gets nothing they can present. A fast hash is enough here,
 * unlike for passwords: the token is 256 random bits, so there is nothing to guess, and a deterministic
 * hash is what lets it be looked up by its _id.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "refresh_tokens")
public class RefreshTokenEntity {

    /** SHA-256 of the token, hex. */
    @Id
    private String id;

    @Indexed
    private String sessionId;

    private Instant issuedAt;

    /** MongoDB deletes the document once it has expired (TTL index). */
    @Indexed(expireAfterSeconds = 0)
    private Instant expiresAt;

    /** Set when it is exchanged for a new one; a token presented again after that was copied. */
    private Instant usedAt;
}
