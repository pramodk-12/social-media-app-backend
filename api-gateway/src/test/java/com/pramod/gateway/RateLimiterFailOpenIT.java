package com.pramod.gateway;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import com.pramod.common.security.JwtTokenUtil;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Redis is unreachable (nothing listens on the port): the gateway keeps serving, unlimited, and
 * counts what it let through, and stays ready so the load balancer keeps sending it traffic.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.host=localhost",
        "spring.data.redis.port=1",
        "management.server.port=0"
})
class RateLimiterFailOpenIT {

    @LocalServerPort
    private int port;
    @LocalManagementPort
    private int managementPort;
    @Autowired
    private JwtTokenUtil jwt;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        StubBackend.route(registry);
        registry.add("security.jwt.secret-key", RateLimiterIT::randomSecret);
    }

    @Test
    void withoutRedis_requestsGoThroughUnlimited_andAreCounted() {
        WebClient client = WebClient.create("http://localhost:" + port);
        String token = "Bearer " + jwt.generateToken("someone", UUID.randomUUID().toString());

        for (int i = 0; i < 3; i++) {
            long started = System.nanoTime();
            ResponseEntity<Void> response = client.get().uri("/api/feed").header(HttpHeaders.AUTHORIZATION, token)
                    .retrieve().toBodilessEntity().block(Duration.ofSeconds(10));
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getHeaders().containsKey("RateLimit-Remaining")).isFalse();
            // Bounded by gateway.rate-limit.redis-timeout, not by Redis's connection attempts
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
        }

        Counter failOpen = meterRegistry.find("gateway.ratelimit.requests").tags("group", "api/feed", "outcome", "fail_open").counter();
        assertThat(failOpen).isNotNull();
        assertThat(failOpen.count()).isEqualTo(3);
    }

    /** After 5 failed calls the breaker opens: requests no longer wait on Redis at all. */
    @Test
    void withoutRedis_theLimiterSoonStopsAskingIt() {
        WebClient client = WebClient.create("http://localhost:" + port);
        String token = "Bearer " + jwt.generateToken("someone", UUID.randomUUID().toString());
        for (int i = 0; i < 6; i++) {
            client.get().uri("/api/users/me").header(HttpHeaders.AUTHORIZATION, token)
                    .retrieve().toBodilessEntity().block(Duration.ofSeconds(10));
        }
        assertThat(circuitBreakers.circuitBreaker("redis").getState()).isEqualTo(CircuitBreaker.State.OPEN);

        long started = System.nanoTime();
        ResponseEntity<Void> response = client.get().uri("/api/users/me").header(HttpHeaders.AUTHORIZATION, token)
                .retrieve().toBodilessEntity().block(Duration.ofSeconds(10));
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(200));
    }

    @Test
    void withoutRedis_theGatewayStaysReady() {
        String readiness = WebClient.create("http://localhost:" + managementPort).get().uri("/actuator/health/readiness")
                .exchangeToMono(r -> r.bodyToMono(String.class)).block(Duration.ofSeconds(10));
        assertThat(readiness).contains("\"UP\"");
    }
}
