package com.pramod.gateway;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.springframework.test.context.DynamicPropertyRegistry;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stands in for auth-service's side of tokens: makes RSA keys, publishes some of them as a JWK set over
 * HTTP, and signs tokens with any of them. The gateway fetches the set exactly as it would from
 * auth-service, so the tests exercise the real fetch, cache and verification.
 * One per test class: tests change which keys are published.
 */
final class TestTokens {

    static final String ISSUER = "social-media-auth";
    static final String AUDIENCE = "social-media-api";

    private final HttpServer server;
    private final AtomicInteger fetches = new AtomicInteger();
    private volatile List<RSAKey> published;
    private volatile boolean failing;
    final RSAKey key;

    TestTokens() {
        this.key = newKey();
        this.published = List.of(key);
        try {
            server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.createContext("/jwks", exchange -> {
            fetches.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] body = failing ? "{}".getBytes(StandardCharsets.UTF_8)
                    : new JWKSet(published.stream().map(k -> (JWK) k.toPublicJWK()).toList())
                    .toString(true).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(failing ? 500 : 200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }

    /** Points the gateway at this key set. */
    void register(DynamicPropertyRegistry registry) {
        registry.add("security.jwt.jwks-uri", this::jwksUri);
    }

    String jwksUri() {
        return "http://localhost:" + server.getAddress().getPort() + "/jwks";
    }

    static RSAKey newKey() {
        try {
            return new RSAKeyGenerator(2048).keyUse(KeyUse.SIGNATURE).keyIDFromThumbprint(true).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    void publish(RSAKey... keys) {
        this.published = List.of(keys);
    }

    /** While failing, the key set answers 500. */
    void failing(boolean failing) {
        this.failing = failing;
    }

    int fetches() {
        return fetches.get();
    }

    /** "Bearer ..." for a valid token for this user, signed with the published key. */
    String bearer(String userId) {
        return "Bearer " + sign(key, claims(userId).build());
    }

    /** What auth-service puts in a token; tests change one claim at a time. */
    static JWTClaimsSet.Builder claims(String userId) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .subject(userId)
                .claim("preferred_username", "user-" + userId)
                .jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(Duration.ofMinutes(15))));
    }

    static String sign(RSAKey key, JWTClaimsSet claims) {
        return sign(key, key.getKeyID(), claims);
    }

    /** Signs with the key, but writes any key id into the header. */
    static String sign(RSAKey key, String keyId, JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(keyId).build(), claims);
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
