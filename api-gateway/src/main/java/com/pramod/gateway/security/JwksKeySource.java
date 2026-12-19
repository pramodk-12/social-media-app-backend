package com.pramod.gateway.security;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyType;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jwt.SignedJWT;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.text.ParseException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * auth-service's public keys, cached in the gateway, for {@code NimbusReactiveJwtDecoder}.
 * <p>
 * Verifying a token takes no call to anyone: the keys are in memory. They are fetched
 * <ul>
 *   <li><b>on a schedule</b> (security.jwt.jwks-refresh-interval), so a key auth-service stops
 *       publishing stops being trusted here within that interval: that is how a leaked key is revoked;</li>
 *   <li><b>when a token names a key the cache doesn't have</b>, the first token signed with a new key
 *       after a rotation. At most once per security.jwt.jwks-min-refetch-interval: the key id is in the
 *       token's header, which anyone can write, and without the limit a stream of tokens with made-up
 *       ids would become a stream of calls to auth-service;</li>
 *   <li><b>one fetch at a time</b>: requests that arrive while a fetch is in flight wait for it.</li>
 * </ul>
 * A failed fetch keeps the keys already cached: tokens go on being verified while auth-service is down.
 * Only with no keys at all is a token unverifiable, and the gateway answers 503 rather than 401: the
 * token may be fine, the gateway just can't tell.
 */
@Slf4j
public class JwksKeySource implements Function<SignedJWT, Flux<JWK>> {

    /** How often (at most) the background loop wakes: soon after a failed fetch it tries again, not a full interval later. */
    private static final Duration TICK = Duration.ofSeconds(5);

    private final WebClient client;
    private final JwtProperties properties;
    private final MeterRegistry meterRegistry;

    private final AtomicReference<JWKSet> keys = new AtomicReference<>();
    private final AtomicReference<Mono<JWKSet>> inFlight = new AtomicReference<>();
    private volatile long lastAttemptNanos;
    private volatile long lastSuccessNanos;
    private volatile boolean attempted;
    private Disposable schedule;

    public JwksKeySource(WebClient.Builder webClient, JwtProperties properties, MeterRegistry meterRegistry) {
        this.client = webClient.build();
        this.properties = properties;
        this.meterRegistry = meterRegistry;
        Gauge.builder("gateway.jwks.keys", keys, k -> k.get() == null ? 0 : k.get().size())
                .description("Public keys the gateway currently trusts for access tokens")
                .register(meterRegistry);
    }

    /** Fetches now, then keeps the keys fresh in the background. */
    public void start() {
        Duration tick = properties.jwksRefreshInterval().compareTo(TICK) < 0 ? properties.jwksRefreshInterval() : TICK;
        schedule = Flux.interval(Duration.ZERO, tick)
                .filter(n -> keys.get() == null || elapsed(lastSuccessNanos).compareTo(properties.jwksRefreshInterval()) >= 0)
                .concatMap(n -> refresh("scheduled").onErrorResume(e -> Mono.empty()))
                .subscribe();
    }

    public void stop() {
        if (schedule != null) {
            schedule.dispose();
        }
    }

    @Override
    public Flux<JWK> apply(SignedJWT jwt) {
        String keyId = jwt.getHeader().getKeyID();
        JWKSet cached = keys.get();
        if (cached != null && (keyId == null || cached.getKeyByKeyId(keyId) != null)) {
            return Flux.fromIterable(cached.getKeys());
        }
        if (attempted && elapsed(lastAttemptNanos).compareTo(properties.jwksMinRefetchInterval()) < 0) {
            // Fetched a moment ago: the key isn't there. No match means 401; no keys at all means 503
            return cached != null ? Flux.fromIterable(cached.getKeys()) : Flux.error(new IllegalStateException("No keys yet"));
        }
        return refresh(cached == null ? "no_keys" : "unknown_key")
                .flatMapMany(set -> Flux.fromIterable(set.getKeys()))
                .onErrorResume(e -> cached != null ? Flux.fromIterable(cached.getKeys()) : Flux.error(e));
    }

    private Mono<JWKSet> refresh(String trigger) {
        Mono<JWKSet> running = inFlight.get();
        if (running != null) {
            return running;
        }
        // Recorded before the fetch starts, so a burst of unknown key ids all see the fetch as recent
        lastAttemptNanos = System.nanoTime();
        attempted = true;
        Mono<JWKSet> fetch = client.get().uri(properties.jwksUri())
                .retrieve()
                .bodyToMono(String.class)
                .timeout(properties.jwksTimeout())
                .map(JwksKeySource::parse)
                .doOnNext(set -> {
                    JWKSet previous = keys.getAndSet(set);
                    lastSuccessNanos = System.nanoTime();
                    count(trigger, "success");
                    if (previous == null || !ids(previous).equals(ids(set))) {
                        log.info("Trusting access-token keys {} (fetched: {})", ids(set), trigger);
                    }
                })
                .doOnError(e -> {
                    count(trigger, "failure");
                    log.warn("Could not fetch access-token keys from {} ({}): {}; keeping {}",
                            properties.jwksUri(), trigger, e.toString(), keys.get() == null ? "none" : ids(keys.get()));
                })
                .doFinally(signal -> inFlight.set(null))
                .cache();
        if (inFlight.compareAndSet(null, fetch)) {
            return fetch;
        }
        Mono<JWKSet> other = inFlight.get();
        return other != null ? other : Mono.justOrEmpty(keys.get());
    }

    /** RSA signing keys only: anything else in the set could never verify an RS256 token anyway. */
    private static JWKSet parse(String body) {
        try {
            List<JWK> usable = JWKSet.parse(body).getKeys().stream()
                    .filter(k -> KeyType.RSA.equals(k.getKeyType()))
                    .filter(k -> k.getKeyUse() == null || KeyUse.SIGNATURE.equals(k.getKeyUse()))
                    .map(JWK::toPublicJWK)
                    .toList();
            // Not a valid answer: taking it would replace good keys with none and turn every token away
            if (usable.isEmpty()) {
                throw new IllegalStateException("The JWK set holds no RSA signing key");
            }
            return new JWKSet(usable);
        } catch (ParseException e) {
            throw new IllegalStateException("Not a JWK set: " + e.getMessage(), e);
        }
    }

    private static List<String> ids(JWKSet set) {
        return set.getKeys().stream().map(JWK::getKeyID).toList();
    }

    private static Duration elapsed(long sinceNanos) {
        return Duration.ofNanos(System.nanoTime() - sinceNanos);
    }

    private void count(String trigger, String outcome) {
        Counter.builder("gateway.jwks.fetches")
                .description("Fetches of auth-service's public keys: scheduled, or for a token naming a key not cached")
                .tag("trigger", trigger)
                .tag("outcome", outcome)
                .register(meterRegistry)
                .increment();
    }
}
