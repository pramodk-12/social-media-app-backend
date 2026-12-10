package com.pramod.gateway.filter;

import com.pramod.common.security.GatewayHeaders;
import com.pramod.gateway.web.ProblemResponseWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.time.Duration;

/**
 * Fixed-window rate limiter.
 * /auth/** is limited per IP (brute-force protection); everything else per user and route group.
 */
@Component
@RequiredArgsConstructor
public class RateLimiterFilter implements GlobalFilter, Ordered {

    private final ReactiveStringRedisTemplate redisTemplate;
    private final ProblemResponseWriter problemWriter;

    private static final int AUTH_LIMIT = 10;
    private static final int API_LIMIT = 100;
    private static final int WINDOW = 60;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();
        boolean isAuthRoute = path.startsWith("/auth/");

        // Trusted: JwtAuthFilter runs first and replaces any client-supplied value
        String userId = exchange.getRequest().getHeaders().getFirst(GatewayHeaders.USER_ID);
        String client = userId != null ? "user:" + userId : "ip:" + clientIp(exchange);

        String key = "rate_limit:" + routeGroup(path) + ":" + client;
        int limit = isAuthRoute ? AUTH_LIMIT : API_LIMIT;

        return redisTemplate.opsForValue().increment(key)
                .flatMap(count -> {
                    if(count == 1) {
                        return redisTemplate.expire(key, Duration.ofSeconds(WINDOW))
                                .then(chain.filter(exchange));
                    }
                    if(count > limit) {
                        return problemWriter.write(exchange, HttpStatus.TOO_MANY_REQUESTS,
                                "Rate limit exceeded. Please retry later.");
                    }

                    return chain.filter(exchange);
                });
    }

    @Override
    public int getOrder() {
        return JwtAuthFilter.ORDER + 1;
    }

    // "/api/posts/123" -> "api/posts", "/auth/login" -> "auth"
    private String routeGroup(String path) {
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
