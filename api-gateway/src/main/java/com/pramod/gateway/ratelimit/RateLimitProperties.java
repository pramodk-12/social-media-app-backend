package com.pramod.gateway.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * gateway.rate-limit.*: one token bucket per client and route group.
 *
 * @param auth         /auth/**, per IP: slows password guessing
 * @param api          everything else, per signed-in user (per IP for public routes)
 * @param redisTimeout how long a request waits for the limiter before going through without it
 */
@ConfigurationProperties("gateway.rate-limit")
public record RateLimitProperties(Limit auth, Limit api, Duration redisTimeout) {

    /**
     * @param capacity        the largest burst: a full bucket's tokens
     * @param refillPerMinute the sustained rate a client can keep up for ever
     */
    public record Limit(int capacity, int refillPerMinute) {

        double tokensPerMilli() {
            return refillPerMinute / 60_000.0;
        }
    }
}
