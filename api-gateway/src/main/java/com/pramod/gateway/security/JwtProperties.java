package com.pramod.gateway.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.net.URI;
import java.time.Duration;

/**
 * How the gateway verifies access tokens (security.jwt.*).
 *
 * @param jwksUri                where auth-service publishes its public keys
 * @param issuer                 the only iss accepted
 * @param audience               the aud a token must name
 * @param jwksRefreshInterval    how often the keys are fetched again. Bounds how long a key that
 *                               auth-service stopped publishing (rotated out, or leaked) is still trusted
 * @param jwksMinRefetchInterval a token naming a key not in the cache triggers a fetch, at most this
 *                               often: otherwise anyone could make the gateway call auth-service once per
 *                               request, just by sending tokens with made-up key ids
 * @param jwksTimeout            how long one fetch may take
 */
@ConfigurationProperties("security.jwt")
public record JwtProperties(
        URI jwksUri,
        @DefaultValue("social-media-auth") String issuer,
        @DefaultValue("social-media-api") String audience,
        @DefaultValue("5m") Duration jwksRefreshInterval,
        @DefaultValue("30s") Duration jwksMinRefetchInterval,
        @DefaultValue("2s") Duration jwksTimeout
) {
}
