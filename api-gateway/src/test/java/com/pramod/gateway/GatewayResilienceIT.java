package com.pramod.gateway;

import com.pramod.common.security.JwtTokenUtil;
import com.pramod.testsupport.RedisTestcontainersConfiguration;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Timeouts, retries and circuit breakers at the edge, against a backend that is slow, overloaded,
 * broken or gone (ScriptedBackend). Each test uses its own route, so the breakers don't interfere.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "gateway.rate-limit.api.capacity=1000",
        "gateway.rate-limit.auth.capacity=1000"
})
@Import(RedisTestcontainersConfiguration.class)
class GatewayResilienceIT {

    @LocalServerPort
    private int port;
    @Autowired
    private JwtTokenUtil jwt;
    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        String url = ScriptedBackend.url();
        for (String service : new String[]{"AUTH", "USER", "POST", "FOLLOW", "NOTIFICATION"}) {
            registry.add(service + "_SERVICE_URL", () -> url);
        }
        registry.add("FEED_SERVICE_URL", ScriptedBackend::unreachableUrl);
        registry.add("security.jwt.secret-key", RateLimiterIT::randomSecret);
    }

    /** Spring Cloud's default 1-second time limit turned this successful registration into an error. */
    @Test
    void aSlowButSuccessfulCall_withinItsRouteTimeout_succeeds() {
        ResponseEntity<String> response = call(HttpMethod.POST, "/auth/slow-register", null);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void aServiceSlowerThanItsRouteTimeout_gets504_afterTheTimeoutNotTheServicesTime() {
        long start = System.nanoTime();
        ResponseEntity<String> response = call(HttpMethod.GET, "/api/users/sleep", bearer());
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(response.getStatusCode().value()).isEqualTo(504);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response.getBody()).contains("did not answer in time");
        // The route allows 3 s; the backend would have taken 5 s
        assertThat(took).isBetween(Duration.ofMillis(2_900), Duration.ofMillis(4_500));
    }

    @Test
    void aReadIsRetriedWhenTheServiceIsOverloaded_aWriteIsNot() {
        ResponseEntity<String> read = call(HttpMethod.GET, "/api/follow/flaky", bearer());
        ResponseEntity<String> write = call(HttpMethod.POST, "/api/follow/flaky", bearer());

        // Its 503 is the service's own answer and reaches the client as it is, after 2 more tries
        assertThat(read.getStatusCode().value()).isEqualTo(503);
        assertThat(ScriptedBackend.hits("GET", "/api/follow/flaky")).isEqualTo(3);
        // A POST that failed might have been carried out: never sent twice
        assertThat(write.getStatusCode().value()).isEqualTo(503);
        assertThat(ScriptedBackend.hits("POST", "/api/follow/flaky")).isEqualTo(1);
    }

    /** A 500 is a bug: the same request fails the same way, so retrying only adds load. */
    @Test
    void aServerError_isNotRetried() {
        ResponseEntity<String> response = call(HttpMethod.GET, "/api/notifications/broken", bearer());

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(ScriptedBackend.hits("GET", "/api/notifications/broken")).isEqualTo(1);
    }

    /**
     * feed-service points at a port nothing listens on. The first 10 requests try (with retries) and
     * fail; that is the breaker's minimum sample, all failures, so it opens. From then on requests are
     * refused without trying, and say when to come back.
     */
    @Test
    void anUnreachableService_opensItsBreaker_andRequestsFailFastWithRetryAfter() {
        String token = bearer();
        for (int i = 0; i < 10; i++) {
            ResponseEntity<String> response = call(HttpMethod.GET, "/api/feed", token);
            assertThat(response.getStatusCode().value()).isEqualTo(503);
            assertThat(response.getBody()).contains("temporarily unavailable");
        }
        assertThat(circuitBreakers.circuitBreaker("feed-service").getState()).isEqualTo(CircuitBreaker.State.OPEN);

        long start = System.nanoTime();
        ResponseEntity<String> refused = call(HttpMethod.GET, "/api/feed", token);
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(refused.getStatusCode().value()).isEqualTo(503);
        assertThat(refused.getBody()).contains("requests to it are paused");
        assertThat(refused.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("10");
        assertThat(took).isLessThan(Duration.ofMillis(500));
    }

    private ResponseEntity<String> call(HttpMethod method, String path, String authorization) {
        WebClient.RequestBodySpec request = WebClient.create("http://localhost:" + port)
                .method(method).uri(path).contentType(MediaType.APPLICATION_JSON);
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        WebClient.RequestHeadersSpec<?> spec = method == HttpMethod.GET ? request : request.bodyValue("{}");
        return spec.retrieve().onStatus(s -> true, r -> Mono.empty()).toEntity(String.class).block();
    }

    private String bearer() {
        String userId = UUID.randomUUID().toString();
        return "Bearer " + jwt.generateToken("user-" + userId, userId);
    }
}
