package com.pramod.gateway;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.pramod.testsupport.RedisTestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Token verification at the edge, against keys published over HTTP the way auth-service publishes
 * them (TestTokens). Every way a token can be wrong gets a 401; a key can be rotated in and out
 * without a restart; and nobody can make the gateway fetch keys on demand.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "gateway.rate-limit.api.capacity=1000",
        "gateway.rate-limit.auth.capacity=1000",
        "security.jwt.jwks-refresh-interval=3s",
        "security.jwt.jwks-min-refetch-interval=1s"
})
@Import(RedisTestcontainersConfiguration.class)
class JwtValidationIT {

    private static final TestTokens TOKENS = new TestTokens();

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        StubBackend.route(registry);
        TOKENS.register(registry);
    }

    @Test
    void aValidToken_reachesTheService_asTheUserItNames() {
        String userId = UUID.randomUUID().toString();

        ResponseEntity<String> response = get("/api/users/me", TOKENS.bearer(userId), Map.of());

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isEqualTo("{\"userId\":\"" + userId + "\",\"userName\":\"user-" + userId + "\"}");
    }

    @Test
    void identityHeadersFromTheClient_areReplaced_orDropped() {
        String attacker = UUID.randomUUID().toString();
        Map<String, String> spoofed = Map.of("X-User-Id", "victim", "X-User-Name", "victim");

        assertThat(get("/api/users/me", TOKENS.bearer(attacker), spoofed).getBody()).contains("\"userId\":\"" + attacker + "\"");
        // A public route forwards no identity at all
        assertThat(get("/auth/anything", null, spoofed).getBody()).isEqualTo("{\"userId\":null,\"userName\":null}");
    }

    @Test
    void everyWayATokenCanBeWrong_is401_withTheSignalToRefresh() throws Exception {
        RSAKey unpublished = TestTokens.newKey();
        Instant now = Instant.now();
        String valid = TestTokens.sign(TOKENS.key, TestTokens.claims("someone").build());
        String[] parts = valid.split("\\.");

        Map<String, String> bad = new LinkedHashMap<>();
        // Past the 60 s of clock skew the gateway allows
        bad.put("expired", TestTokens.sign(TOKENS.key, TestTokens.claims("someone")
                .issueTime(Date.from(now.minusSeconds(1000))).expirationTime(Date.from(now.minusSeconds(120))).build()));
        bad.put("another issuer", TestTokens.sign(TOKENS.key, TestTokens.claims("someone").issuer("someone-else").build()));
        bad.put("another audience", TestTokens.sign(TOKENS.key, TestTokens.claims("someone").audience("other-api").build()));
        bad.put("no subject", TestTokens.sign(TOKENS.key, TestTokens.claims("someone").subject(null).build()));
        bad.put("a key nobody published", TestTokens.sign(unpublished, TestTokens.claims("someone").build()));
        bad.put("a published key id, signed with another key",
                TestTokens.sign(unpublished, TOKENS.key.getKeyID(), TestTokens.claims("someone").build()));
        // The payload changed after signing: someone else's id, with the original signature
        bad.put("an altered payload", parts[0] + "." + base64(TestTokens.claims("victim").build().toString()) + "." + parts[2]);
        bad.put("alg none", new PlainJWT(TestTokens.claims("someone").build()).serialize());
        bad.put("HS256 with the public key as the secret", hs256WithPublicKey(TOKENS.key));
        bad.put("not a JWT", "not-a-token");

        for (Map.Entry<String, String> token : bad.entrySet()) {
            ResponseEntity<String> response = get("/api/users/me", "Bearer " + token.getValue(), Map.of());
            assertThat(response.getStatusCode().value()).as(token.getKey()).isEqualTo(401);
            assertThat(response.getHeaders().getContentType()).as(token.getKey()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).as(token.getKey())
                    .startsWith("Bearer error=\"invalid_token\"");
            assertThat(response.getBody()).as(token.getKey())
                    .contains(token.getKey().equals("expired") ? "Token expired" : "Invalid token");
        }

        ResponseEntity<String> none = get("/api/users/me", null, Map.of());
        assertThat(none.getStatusCode().value()).isEqualTo(401);
        assertThat(none.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).isEqualTo("Bearer");
    }

    /**
     * A rotation as auth-service would do it: publish the new key, sign with it, stop publishing the old
     * one. No gateway restart: a token naming the new key makes it fetch the set; the scheduled refresh
     * drops the old key.
     */
    @Test
    void keysRotateWithoutARestart_andARetiredKeyStopsWorking() {
        RSAKey next = TestTokens.newKey();
        String oldToken = TestTokens.sign(TOKENS.key, TestTokens.claims("old").build());
        String newToken = TestTokens.sign(next, TestTokens.claims("new").build());
        try {
            TOKENS.publish(TOKENS.key, next);
            await().atMost(Duration.ofSeconds(10)).until(() -> status("Bearer " + newToken) == 200);
            assertThat(status("Bearer " + oldToken)).isEqualTo(200);

            TOKENS.publish(next);
            await().atMost(Duration.ofSeconds(15)).until(() -> status("Bearer " + oldToken) == 401);
            assertThat(status("Bearer " + newToken)).isEqualTo(200);
        } finally {
            TOKENS.publish(TOKENS.key);
            await().atMost(Duration.ofSeconds(15)).until(() -> status("Bearer " + oldToken) == 200);
        }
    }

    /**
     * The key id is in the header, which anyone can write. 50 tokens naming 50 made-up keys cost at
     * most one fetch, not 50: the rest are refused from the cache.
     */
    @Test
    void tokensNamingUnknownKeys_cannotMakeTheGatewayFetchKeysOnDemand() {
        RSAKey attacker = TestTokens.newKey();
        await().pollDelay(Duration.ofMillis(1100)).until(() -> true); // past the minimum refetch interval
        int before = TOKENS.fetches();

        List<Integer> statuses = Flux.range(0, 50)
                .flatMap(i -> client().get().uri("/api/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer "
                                + TestTokens.sign(attacker, "made-up-" + i, TestTokens.claims("x").build()))
                        .exchangeToMono(r -> r.releaseBody().thenReturn(r.statusCode().value())), 50)
                .collectList()
                .block(Duration.ofSeconds(30));

        assertThat(statuses).hasSize(50).containsOnly(401);
        // One on demand, plus perhaps one scheduled refresh that fell in the same second
        assertThat(TOKENS.fetches() - before).isBetween(1, 2);
    }

    @Test
    void whileTheKeySetCannotBeFetched_cachedKeysKeepWorking() {
        String token = TOKENS.bearer(UUID.randomUUID().toString());
        assertThat(status(token)).isEqualTo(200);
        try {
            TOKENS.failing(true);
            int before = TOKENS.fetches();
            // Wait for a scheduled refresh to fail
            await().atMost(Duration.ofSeconds(10)).until(() -> TOKENS.fetches() > before);

            assertThat(status(token)).isEqualTo(200);
        } finally {
            TOKENS.failing(false);
        }
    }

    private int status(String bearer) {
        return get("/api/users/me", bearer, Map.of()).getStatusCode().value();
    }

    private ResponseEntity<String> get(String path, String bearer, Map<String, String> headers) {
        return client().get().uri(path)
                .headers(h -> {
                    headers.forEach(h::set);
                    if (bearer != null) {
                        h.set(HttpHeaders.AUTHORIZATION, bearer);
                    }
                })
                .retrieve().onStatus(s -> true, r -> Mono.empty()).toEntity(String.class).block();
    }

    private WebClient client() {
        return WebClient.create("http://localhost:" + port);
    }

    private static String base64(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes());
    }

    /**
     * The classic algorithm-confusion forgery: an HMAC "signed" with the RSA public key, which is public.
     * A verifier that let the token choose its algorithm would check the HMAC with that same key and pass it.
     */
    private static String hs256WithPublicKey(RSAKey key) throws Exception {
        byte[] publicKey = key.toRSAPublicKey().getEncoded();
        SignedJWT forged = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).keyID(key.getKeyID()).build(),
                TestTokens.claims("someone").build());
        forged.sign(new MACSigner(publicKey));
        return forged.serialize();
    }
}
