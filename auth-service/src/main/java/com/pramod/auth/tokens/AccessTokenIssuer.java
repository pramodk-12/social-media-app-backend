package com.pramod.auth.tokens;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.pramod.common.time.Timestamps;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Signs access tokens: RS256 JWTs the gateway verifies with the published public key.
 * <p>
 * Claims: {@code sub} is the user id (stable, unlike a username), {@code preferred_username} the
 * name, {@code iss} and {@code aud} say who made the token and for which API, {@code sid} names the
 * session it came from, and {@code jti} makes each token unique.
 */
@Component
public class AccessTokenIssuer {

    private final TokenProperties properties;
    private final JwtEncoder encoder;
    private final String keyId;

    public AccessTokenIssuer(TokenProperties properties, SigningKeys keys) {
        this.properties = properties;
        // Only the signing key: the encoder must never pick a key it was merely told to publish
        this.encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(keys.signingKey())));
        this.keyId = keys.signingKey().getKeyID();
    }

    public String issue(String userId, String username, String sessionId) {
        Instant now = Timestamps.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .audience(List.of(properties.audience()))
                .subject(userId)
                .claim("preferred_username", username)
                .claim("sid", sessionId)
                .id(UUID.randomUUID().toString())
                .issuedAt(now)
                .expiresAt(now.plus(properties.accessTokenTtl()))
                .build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    public long lifetimeSeconds() {
        return properties.accessTokenTtl().toSeconds();
    }
}
