package com.pramod.gateway.ratelimit;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * Takes one token from a client's bucket in Redis, shared by every gateway replica.
 * <p>
 * The fixed window this replaces sent INCR and then EXPIRE as two commands. When the second never
 * ran (the gateway restarted, or Redis blipped, between them) the counter had no expiry, and that
 * client was refused for good once it passed the limit. A window also let twice the limit through
 * around its edge: a full window's worth at 0:59 and another at 1:00. Here the whole decision is
 * one Lua script that Redis runs atomically, and the bucket refills smoothly instead of resetting.
 */
@Component
public class TokenBucket {

    private static final RedisScript<List> SCRIPT =
            RedisScript.of(new ClassPathResource("scripts/token_bucket.lua"), List.class);

    private final ReactiveStringRedisTemplate redis;

    public TokenBucket(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
    }

    public Mono<Decision> take(String key, RateLimitProperties.Limit limit) {
        return redis.execute(SCRIPT, List.of(key),
                        List.of(String.valueOf(limit.capacity()), String.valueOf(limit.tokensPerMilli())))
                .collectList()
                .map(TokenBucket::numbers)
                .map(result -> new Decision(result.get(0) == 1, result.get(1), result.get(2)));
    }

    /** The script's reply as numbers, whether the driver hands it over as one list or element by element. */
    private static List<Long> numbers(List<?> reply) {
        List<?> values = reply.size() == 1 && reply.get(0) instanceof List<?> inner ? inner : reply;
        return values.stream().map(value -> ((Number) value).longValue()).toList();
    }

    /**
     * @param remaining  tokens left after this request
     * @param waitMillis if refused, how long until a token is free
     */
    public record Decision(boolean allowed, long remaining, long waitMillis) {
    }
}
