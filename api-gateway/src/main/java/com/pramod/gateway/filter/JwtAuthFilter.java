package com.pramod.gateway.filter;

import com.pramod.common.security.GatewayHeaders;
import com.pramod.gateway.web.ProblemResponseWriter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * Authenticates every request at the edge, then tells the service behind it who the caller is.
 * <p>
 * The access token is verified here and only here (JwtDecoderConfig), from its signature and claims,
 * with no call to auth-service: the public keys are cached (JwksKeySource). Services trust the
 * X-User-Id and X-User-Name headers it sets, which is safe because they are only reachable through
 * the gateway, and the gateway always drops whatever a client sent in those headers.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthFilter implements GlobalFilter, Ordered {

    // Runs before RateLimiterFilter so the limiter can key on the authenticated user
    public static final int ORDER = -2;

    // Routed paths reachable without a token: login, register, refresh, logout; the public keys;
    // images for <img> tags; API docs
    private static final List<String> PUBLIC_PREFIXES = List.of("/auth/", "/.well-known/", "/images/", "/aggregate/");

    private final ReactiveJwtDecoder jwtDecoder;
    private final ProblemResponseWriter problemWriter;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {

        String path = exchange.getRequest().getURI().getPath();

        if (PUBLIC_PREFIXES.stream().anyMatch(path::startsWith)) {
            return chain.filter(withIdentity(exchange, null, null));
        }

        String authHeader = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return unauthorized(exchange, null, "Missing or invalid Authorization header");
        }

        // Decoding is separate from the chain, so an error further down is never mistaken for a bad token
        return jwtDecoder.decode(authHeader.substring(7))
                .map(Verdict::verified)
                .onErrorResume(e -> Mono.just(Verdict.failed(e)))
                .flatMap(verdict -> verdict.jwt() != null
                        // Applies to multipart too: only headers change, the body stream is untouched
                        ? chain.filter(withIdentity(exchange, verdict.jwt().getSubject(),
                                verdict.jwt().getClaimAsString("preferred_username")))
                        : rejected(exchange, verdict.error()));
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    private Mono<Void> rejected(ServerWebExchange exchange, Throwable error) {
        if (error instanceof BadJwtException) {
            // The token itself is wrong: forged, altered, expired, or not meant for this API
            return expired(error)
                    ? unauthorized(exchange, "The access token expired", "Token expired")
                    : unauthorized(exchange, "The access token is invalid", "Invalid token");
        }
        // The token may be fine: the gateway has no keys to check it with (auth-service unreachable
        // since start-up). 503 tells the client to try again, where 401 would send it back to login
        log.warn("Cannot verify access tokens: {}", error.toString());
        exchange.getResponse().getHeaders().set(HttpHeaders.RETRY_AFTER, "5");
        return problemWriter.write(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                "Cannot verify access tokens right now. Please retry shortly.");
    }

    private static boolean expired(Throwable error) {
        return error instanceof JwtValidationException invalid && invalid.getErrors().stream()
                .anyMatch(e -> e.getDescription() != null && e.getDescription().contains("expired"));
    }

    // Always drops client-supplied identity headers so they can't be spoofed, then sets them from the token
    private ServerWebExchange withIdentity(ServerWebExchange exchange, String userId, String username) {
        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(headers -> {
                    headers.remove(GatewayHeaders.USER_ID);
                    headers.remove(GatewayHeaders.USER_NAME);
                    if (userId != null) {
                        headers.set(GatewayHeaders.USER_ID, userId);
                        if (username != null) {
                            headers.set(GatewayHeaders.USER_NAME, username);
                        }
                    }
                })
                .build();

        return exchange.mutate().request(request).build();
    }

    /**
     * 401 in problem format. With a token, WWW-Authenticate says error="invalid_token" (RFC 6750): the
     * signal for a client to use its refresh token, rather than ask the user to log in again.
     */
    private Mono<Void> unauthorized(ServerWebExchange exchange, String description, String message) {
        exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, description == null
                ? "Bearer"
                : "Bearer error=\"invalid_token\", error_description=\"" + description + "\"");
        return problemWriter.write(exchange, HttpStatus.UNAUTHORIZED, message);
    }

    private record Verdict(Jwt jwt, Throwable error) {
        static Verdict verified(Jwt jwt) {
            return new Verdict(jwt, null);
        }

        static Verdict failed(Throwable error) {
            return new Verdict(null, error);
        }
    }
}
