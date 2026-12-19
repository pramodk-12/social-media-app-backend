package com.pramod.gateway.filter;

import com.pramod.common.security.GatewayHeaders;
import com.pramod.gateway.ratelimit.RateLimitProperties;
import com.pramod.gateway.ratelimit.TokenBucket;
import com.pramod.gateway.web.ProblemResponseWriter;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.util.Optional;
import java.util.Set;

/**
 * Token-bucket rate limiter (see {@link TokenBucket}).
 * Login and register are limited per IP, in a small bucket: that is where passwords get guessed, and
 * every attempt costs a BCrypt hash. Everything else is limited per user (or per IP before login) and
 * route group, in a larger one; refresh and logout among them: a refresh token is 256 random bits, so
 * there is nothing to guess, and a client refreshes on a schedule a strict bucket would get in the way of.
 * <p>
 * <b>Fails open.</b> If Redis is down or slower than gateway.rate-limit.redis-timeout, the request
 * goes through unlimited and gateway_ratelimit_requests_total{outcome="fail_open"} counts it, which
 * the RateLimiterFailingOpen alert watches. Failing closed would turn a cache outage into a full API
 * outage, for the sake of a protection that matters only under abuse. For the same reason Redis is
 * not part of the gateway's readiness check.
 * <p>
 * <b>Stops asking a Redis that is down.</b> The timeout alone would still cost every request up to
 * 300 ms while Redis is unreachable. The "redis" circuit breaker notices after a few failed (or timed
 * out) calls and then fails open at once, without calling Redis, until a trial call finds it back.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(RateLimitProperties.class)
public class RateLimiterFilter implements GlobalFilter, Ordered {

    // The IETF RateLimit header fields draft, as most APIs still send them
    static final String LIMIT_HEADER = "RateLimit-Limit";
    static final String REMAINING_HEADER = "RateLimit-Remaining";

    /** The group of the strict bucket: every /auth path but the two below. */
    static final String CREDENTIALS = "auth";
    private static final Set<String> SESSION_PATHS = Set.of("/auth/refresh", "/auth/logout");

    private final TokenBucket tokenBucket;
    private final RateLimitProperties properties;
    private final ProblemResponseWriter problemWriter;
    private final MeterRegistry meterRegistry;
    private final CircuitBreakerRegistry circuitBreakers;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();
        String group = routeGroup(path);
        RateLimitProperties.Limit limit = CREDENTIALS.equals(group) ? properties.auth() : properties.api();

        // Trusted: JwtAuthFilter runs first and replaces any client-supplied value
        String userId = exchange.getRequest().getHeaders().getFirst(GatewayHeaders.USER_ID);
        String client = userId != null ? "user:" + userId : "ip:" + clientIp(exchange);
        String key = "rate_limit:" + group + ":" + client;

        return tokenBucket.take(key, limit)
                .timeout(properties.redisTimeout())
                // Outside the timeout, so the breaker counts a timeout as a failed call
                .transformDeferred(CircuitBreakerOperator.of(circuitBreakers.circuitBreaker("redis")))
                .map(Optional::of)
                .onErrorResume(e -> {
                    // An open breaker is expected while Redis is down: one warning per request would flood the log
                    if (!(e instanceof CallNotPermittedException)) {
                        log.warn("Rate limiter unavailable, letting the request through: {}", e.toString());
                    }
                    return Mono.just(Optional.empty());
                })
                .flatMap(decision -> {
                    if (decision.isEmpty()) {
                        count(group, "fail_open");
                        return chain.filter(exchange);
                    }
                    return apply(exchange, chain, decision.get(), limit, group);
                });
    }

    private Mono<Void> apply(ServerWebExchange exchange, GatewayFilterChain chain,
                             TokenBucket.Decision decision, RateLimitProperties.Limit limit, String group) {
        HttpHeaders headers = exchange.getResponse().getHeaders();
        headers.set(LIMIT_HEADER, String.valueOf(limit.capacity()));
        headers.set(REMAINING_HEADER, String.valueOf(decision.remaining()));
        if (decision.allowed()) {
            count(group, "allowed");
            return chain.filter(exchange);
        }
        count(group, "limited");
        // Whole seconds, rounded up: retrying when told never arrives before a token does
        headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1, (decision.waitMillis() + 999) / 1000)));
        return problemWriter.write(exchange, HttpStatus.TOO_MANY_REQUESTS, "Rate limit exceeded. Please retry later.");
    }

    private void count(String group, String outcome) {
        Counter.builder("gateway.ratelimit.requests")
                .description("Requests seen by the rate limiter: allowed, limited (429), or let through unchecked because Redis was unavailable (fail_open)")
                .tag("group", group)
                .tag("outcome", outcome)
                .register(meterRegistry)
                .increment();
    }

    @Override
    public int getOrder() {
        return JwtAuthFilter.ORDER + 1;
    }

    // "/api/posts/123" -> "api/posts", "/auth/login" -> "auth", "/auth/refresh" -> "auth/session"
    static String routeGroup(String path) {
        if (SESSION_PATHS.contains(path)) {
            return "auth/session";
        }
        String[] segments = path.split("/");
        if (segments.length < 2) {
            return "root";
        }
        if ("api".equals(segments[1]) && segments.length > 2) {
            return segments[1] + "/" + segments[2];
        }
        return segments[1];
    }

    private String clientIp(ServerWebExchange exchange) {
        InetSocketAddress remoteAddress = exchange.getRequest().getRemoteAddress();
        if (remoteAddress == null || remoteAddress.getAddress() == null) {
            return "unknown";
        }
        return remoteAddress.getAddress().getHostAddress();
    }
}
