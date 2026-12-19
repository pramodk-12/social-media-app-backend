package com.pramod.gateway;

import com.pramod.testsupport.RedisTestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The gateway starts while auth-service's keys cannot be fetched. It cannot tell a good token from a
 * bad one, so it says so (503, retry shortly) instead of 401, which would send every client back to
 * the login screen; public routes are unaffected; and once the keys can be fetched it recovers alone.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "gateway.rate-limit.api.capacity=1000",
        "gateway.rate-limit.auth.capacity=1000",
        "security.jwt.jwks-min-refetch-interval=1s"
})
@Import(RedisTestcontainersConfiguration.class)
class JwksUnavailableIT {

    private static final TestTokens TOKENS = new TestTokens();

    static {
        TOKENS.failing(true);
    }

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        StubBackend.route(registry);
        TOKENS.register(registry);
    }

    @Test
    void withoutKeys_tokensGet503NotA401_publicRoutesWork_andItRecoversOnItsOwn() {
        String token = TOKENS.bearer(UUID.randomUUID().toString());

        ResponseEntity<String> unverifiable = get("/api/users/me", token);
        assertThat(unverifiable.getStatusCode().value()).isEqualTo(503);
        assertThat(unverifiable.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
        assertThat(unverifiable.getBody()).contains("Cannot verify access tokens");
        assertThat(get("/auth/login", null).getStatusCode().value()).isEqualTo(200);

        TOKENS.failing(false);
        await().atMost(Duration.ofSeconds(10)).until(() -> get("/api/users/me", token).getStatusCode().value() == 200);
    }

    private ResponseEntity<String> get(String path, String bearer) {
        return WebClient.create("http://localhost:" + port).get().uri(path)
                .headers(h -> {
                    if (bearer != null) {
                        h.set(HttpHeaders.AUTHORIZATION, bearer);
                    }
                })
                .retrieve().onStatus(s -> true, r -> Mono.empty()).toEntity(String.class).block();
    }
}
