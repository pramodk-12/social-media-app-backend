package com.pramod.gateway.filter;

import com.pramod.common.security.GatewayHeaders;
import com.pramod.common.security.JwtTokenUtil;
import com.pramod.gateway.web.ProblemResponseWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import reactor.core.publisher.Mono;

import java.util.List;

@Component
@RequiredArgsConstructor
public class JwtAuthFilter implements GlobalFilter, Ordered {

    // Runs before RateLimiterFilter so the limiter can key on the authenticated user
    public static final int ORDER = -2;

    // Routed paths reachable without a token: login/register, images for <img> tags, API docs
    private static final List<String> PUBLIC_PREFIXES = List.of("/auth/", "/images/", "/aggregate/");

    private final JwtTokenUtil jwtTokenUtil;
    private final ProblemResponseWriter problemWriter;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {

        String path = exchange.getRequest().getURI().getPath();

        if (PUBLIC_PREFIXES.stream().anyMatch(path::startsWith)) {
            return chain.filter(withIdentity(exchange, null, null));
        }

        String authHeader = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return unauthorized(exchange, "Missing or invalid Authorization header");
        }

        String username;
        String userId;
        try {
            String token = authHeader.substring(7);

            username = jwtTokenUtil.extractUsername(token);
            userId = jwtTokenUtil.extractUserId(token);

            if (!jwtTokenUtil.isTokenValid(token, username)) {
                return unauthorized(exchange, "Invalid token");
            }
        } catch (Exception e) {
            return unauthorized(exchange, "Token expired or invalid");
        }

        // Applies to multipart too: only headers change, the body stream is untouched
        return chain.filter(withIdentity(exchange, userId, username));
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    // Always drops client-supplied identity headers so they can't be spoofed, then sets them from the token
    private ServerWebExchange withIdentity(ServerWebExchange exchange, String userId, String username) {
        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(headers -> {
                    headers.remove(GatewayHeaders.USER_ID);
                    headers.remove(GatewayHeaders.USER_NAME);
                    if (userId != null) {
                        headers.set(GatewayHeaders.USER_ID, userId);
                        headers.set(GatewayHeaders.USER_NAME, username);
                    }
                })
                .build();

        return exchange.mutate().request(request).build();
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange, String message) {
        return problemWriter.write(exchange, HttpStatus.UNAUTHORIZED, message);
    }

}
