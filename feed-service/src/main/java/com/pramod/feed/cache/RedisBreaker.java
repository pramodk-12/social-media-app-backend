package com.pramod.feed.cache;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.slf4j.Logger;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * The "redis" circuit breaker, for Redis calls made while answering a feed request.
 * <p>
 * Every such call already falls back to MongoDB when Redis fails. What the breaker adds is not
 * waiting to find out: without it, each feed page spends the full Redis timeout (500 ms) on a Redis
 * that is down before reading MongoDB. Once a few calls have failed or timed out, the breaker opens
 * and calls fail at once with {@link RedisUnavailableException}, a DataAccessException, so the
 * callers' existing fallback applies unchanged. Every few seconds a few trial calls check whether
 * Redis is back.
 * <p>
 * Only reads go through it. The event consumers' writes to Redis (fan-out, removals) must not be
 * skipped, or a timeline Redis kept would silently miss a post: they fail the event instead, and the
 * consumer retries it until Redis is back.
 */
@Component
public class RedisBreaker {

    private final CircuitBreaker breaker;

    public RedisBreaker(CircuitBreakerRegistry circuitBreakers) {
        this.breaker = circuitBreakers.circuitBreaker("redis");
    }

    public <T> T call(Supplier<T> redisCall) {
        try {
            return breaker.executeSupplier(redisCall);
        } catch (CallNotPermittedException e) {
            throw new RedisUnavailableException(e);
        }
    }

    public void run(Runnable redisCall) {
        call(() -> {
            redisCall.run();
            return null;
        });
    }

    /**
     * Logs a Redis failure on the read path: a warning when Redis itself failed, a debug line when
     * the breaker refused the call (expected while it is open: one warning per request would flood
     * the log; the failures that opened it were logged already).
     */
    public static void logFailure(Logger log, String what, DataAccessException e) {
        if (e instanceof RedisUnavailableException) {
            log.debug("{}: Redis circuit breaker open", what);
        } else {
            log.warn("{}: {}", what, e.toString());
        }
    }

    /** Thrown instead of calling Redis while the breaker is open. */
    public static class RedisUnavailableException extends DataAccessResourceFailureException {
        RedisUnavailableException(CallNotPermittedException cause) {
            super("Redis circuit breaker is open", cause);
        }
    }
}
