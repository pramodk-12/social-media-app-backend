package com.pramod.feed.posts;

import com.pramod.common.security.GatewayHeaders;
import com.pramod.feed.config.PostStatsProperties;
import com.pramod.feed.dto.PostStatsResponse;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;

import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Like and comment counts for a page of feed items, from post-service: the one place where answering
 * a request depends on another service answering in time.
 * <p>
 * Counts change with every like, so they are not copied into feeds (that would be a write per
 * follower per like); they are fetched for each page, all at once, in one call. That call is the
 * classic way one slow service takes others down with it: if post-service slows from 20 ms to 5 s,
 * every feed request holds a thread 250 times longer, and feed-service runs out of threads, then
 * stops answering even requests that never needed counts. So the call is wrapped, innermost first:
 * <ol>
 *   <li><b>Timeouts</b> (feed.post-stats.*): connect within 250 ms, answer within 500 ms.</li>
 *   <li><b>Bulkhead</b>: at most 20 feed requests wait on post-service at once.</li>
 *   <li><b>Circuit breaker</b>: once post-service is failing or slow, stop calling it for a while.</li>
 *   <li><b>Retry</b>: once, after a random 50 to 150 ms, and only when post-service never saw the
 *       request (RetryableStatsFailure). Outermost, so each try passes the breaker: an open breaker
 *       ends the retrying too.</li>
 * </ol>
 * Whatever goes wrong, the fallback is the feed without counts: an empty map here, null counts in the
 * response. Every call is counted in feed_post_stats_total{outcome}, so a dashboard shows how often
 * feeds went out without them, and why.
 * <p>
 * Identity: post-service trusts X-User-Id, which only the gateway sets for outside requests. Inside
 * the network feed-service passes on the caller's id, so likedByMe is the caller's.
 */
@Slf4j
@Component
@EnableConfigurationProperties(PostStatsProperties.class)
public class PostStats {

    private static final ParameterizedTypeReference<List<PostStatsResponse>> STATS_LIST = new ParameterizedTypeReference<>() {
    };

    private final RestClient client;
    private final Bulkhead bulkhead;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final MeterRegistry meterRegistry;

    public PostStats(RestClient.Builder builder, PostStatsProperties properties, BulkheadRegistry bulkheads,
                     CircuitBreakerRegistry circuitBreakers, RetryRegistry retries, MeterRegistry meterRegistry) {
        // HTTP/1.1: the JDK client would otherwise try to upgrade every plain-HTTP connection to HTTP/2
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(http);
        requestFactory.setReadTimeout(properties.readTimeout());

        // The builder Spring Boot provides is instrumented: each call is a span in the request's trace
        this.client = builder.baseUrl(properties.url()).requestFactory(requestFactory).build();
        this.bulkhead = bulkheads.bulkhead("post-service");
        this.circuitBreaker = circuitBreakers.circuitBreaker("post-service");
        this.retry = retries.retry("post-service");
        this.meterRegistry = meterRegistry;
    }

    /** Counts by post id, as the viewer sees them (likedByMe); empty if post-service could not answer. */
    public Map<String, PostStatsResponse> find(List<String> postIds, String viewerId) {
        Map<String, PostStatsResponse> byPost = new HashMap<>();
        if (postIds.isEmpty()) {
            return byPost;
        }

        Supplier<List<PostStatsResponse>> call = () -> client.get()
                .uri(uri -> uri.path("/api/posts/stats").queryParam("ids", String.join(",", postIds)).build())
                .header(GatewayHeaders.USER_ID, viewerId)
                .retrieve()
                .body(STATS_LIST);
        Supplier<List<PostStatsResponse>> guarded =
                Retry.decorateSupplier(retry,
                        CircuitBreaker.decorateSupplier(circuitBreaker,
                                Bulkhead.decorateSupplier(bulkhead, call)));

        try {
            List<PostStatsResponse> stats = guarded.get();
            if (stats != null) {
                stats.forEach(s -> byPost.put(s.postId(), s));
            }
            count("ok");
        } catch (RuntimeException e) {
            String outcome = outcome(e);
            count(outcome);
            // An open breaker or a full bulkhead is the protection working, expected while
            // post-service is down; the first failures that tripped it were logged already
            if (outcome.equals("breaker_open") || outcome.equals("bulkhead_full")) {
                log.debug("Feed served without counts: {}", outcome);
            } else {
                log.warn("Feed served without counts, post-service {}: {}", outcome, e.toString());
            }
        }
        return byPost;
    }

    static String outcome(Throwable failure) {
        if (failure instanceof CallNotPermittedException) {
            return "breaker_open";
        }
        if (failure instanceof BulkheadFullException) {
            return "bulkhead_full";
        }
        if (failure instanceof HttpServerErrorException) {
            return "server_error";
        }
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException) {
                return "unreachable";
            }
            if (cause instanceof HttpTimeoutException) {
                return "timeout";
            }
        }
        return "error";
    }

    private void count(String outcome) {
        Counter.builder("feed.post.stats")
                .description("Calls to post-service for a feed page's counts, by outcome; anything but ok served the page without counts")
                .tag("outcome", outcome)
                .register(meterRegistry)
                .increment();
    }
}
