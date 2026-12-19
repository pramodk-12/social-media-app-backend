package com.pramod.gateway;

import com.pramod.gateway.ratelimit.RateLimitProperties;
import com.pramod.gateway.ratelimit.TokenBucket;
import com.pramod.testsupport.RedisTestcontainersConfiguration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The token bucket in a real Redis, through the real gateway filter chain. Refill is set to one
 * token a minute, so within a test the bucket only empties and every count is exact.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "gateway.rate-limit.auth.capacity=5",
        "gateway.rate-limit.auth.refill-per-minute=1",
        "gateway.rate-limit.api.capacity=20",
        "gateway.rate-limit.api.refill-per-minute=1"
})
@Import(RedisTestcontainersConfiguration.class)
class RateLimiterIT {

    private static final TestTokens TOKENS = new TestTokens();

    @LocalServerPort
    private int port;
    @Autowired
    private TokenBucket tokenBucket;
    @Autowired
    private StringRedisTemplate redis;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        StubBackend.route(registry);
        TOKENS.register(registry);
    }

    @Test
    void authRoutes_areLimitedPerIp_andTheRefusalSaysWhenToRetry() {
        WebClient client = client();
        for (int remaining = 4; remaining >= 0; remaining--) {
            var response = login(client);
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getHeaders().getFirst("RateLimit-Limit")).isEqualTo("5");
            assertThat(response.getHeaders().getFirst("RateLimit-Remaining")).isEqualTo(String.valueOf(remaining));
        }

        var refused = login(client);
        assertThat(refused.getStatusCode().value()).isEqualTo(429);
        assertThat(refused.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(refused.getBody()).contains("Rate limit exceeded");
        // One token a minute: the next one is at most 60 s away
        assertThat(Long.parseLong(refused.getHeaders().getFirst(HttpHeaders.RETRY_AFTER))).isBetween(1L, 60L);
    }

    /**
     * Refresh and logout carry a 256-bit token, so there is nothing to guess: they are limited like
     * any API call, not in the small login bucket a client refreshing on schedule would run dry.
     */
    @Test
    void refreshAndLogout_areNotInTheLoginBucket() {
        for (String path : new String[]{"/auth/refresh", "/auth/logout"}) {
            var response = client().post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue("{}")
                    .retrieve().onStatus(s -> true, r -> Mono.empty()).toEntity(String.class).block();
            assertThat(response.getHeaders().getFirst("RateLimit-Limit")).as(path).isEqualTo("20");
        }
    }

    /**
     * 40 requests from one user at once, against a bucket of 20: exactly 20 get through. The read,
     * the refill and the take are one atomic script, so no two requests can spend the same token.
     */
    @Test
    void concurrentRequestsFromOneUser_spendExactlyTheBucket_andLeaveOtherUsersAlone() {
        WebClient client = client();
        String greedy = bearer(UUID.randomUUID().toString());

        Map<Integer, Long> statuses = Flux.range(0, 40)
                .flatMap(i -> client.get().uri("/api/follow/counts/x").header(HttpHeaders.AUTHORIZATION, greedy)
                        .exchangeToMono(r -> r.releaseBody().thenReturn(r.statusCode().value())), 40)
                .collectList()
                .block(Duration.ofSeconds(30))
                .stream().collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));

        assertThat(statuses).containsExactlyInAnyOrderEntriesOf(Map.of(200, 20L, 429, 20L));

        String patient = bearer(UUID.randomUUID().toString());
        assertThat(client.get().uri("/api/follow/counts/x").header(HttpHeaders.AUTHORIZATION, patient)
                .exchangeToMono(r -> Mono.just(r.statusCode().value())).block()).isEqualTo(200);
    }

    /**
     * The bug this replaces: INCR and EXPIRE were two commands, and a counter whose EXPIRE never ran
     * refused its client for ever. The script sets the expiry in the same atomic step as the write.
     */
    @Test
    void everyBucket_expires_atTheLatestWhenItWouldBeFullAgain() {
        String userId = UUID.randomUUID().toString();
        client().get().uri("/api/posts/x").header(HttpHeaders.AUTHORIZATION, bearer(userId))
                .exchangeToMono(r -> r.releaseBody()).block();

        Long ttl = redis.getExpire("rate_limit:api/posts:user:" + userId, java.util.concurrent.TimeUnit.MILLISECONDS);
        // 20 tokens at one a minute: full again after 20 minutes
        assertThat(ttl).isPositive().isLessThanOrEqualTo(Duration.ofMinutes(20).toMillis());
    }

    @Test
    void anEmptyBucket_refillsWithTime_notAtAWindowBoundary() {
        String key = "rate_limit:test:" + UUID.randomUUID();
        RateLimitProperties.Limit oneEveryTenMillis = new RateLimitProperties.Limit(1, 6_000);

        assertThat(tokenBucket.take(key, oneEveryTenMillis).block().allowed()).isTrue();
        TokenBucket.Decision refused = tokenBucket.take(key, oneEveryTenMillis).block();
        assertThat(refused.allowed()).isFalse();
        assertThat(refused.waitMillis()).isBetween(1L, 10L);

        await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(5))
                .until(() -> tokenBucket.take(key, oneEveryTenMillis).block().allowed());
    }

    private static org.springframework.http.ResponseEntity<String> login(WebClient client) {
        return client.post().uri("/auth/login").contentType(MediaType.APPLICATION_JSON).bodyValue("{}")
                .retrieve().onStatus(s -> true, r -> Mono.empty()).toEntity(String.class).block();
    }

    private WebClient client() {
        return WebClient.create("http://localhost:" + port);
    }

    private String bearer(String userId) {
        return TOKENS.bearer(userId);
    }
}
