package com.pramod.gateway.controllers;

import com.pramod.gateway.web.ProblemResponseWriter;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;

import java.util.concurrent.TimeoutException;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR;

/**
 * Where a route's circuit breaker sends a request that did not get an answer from its service
 * ({@code fallbackUri: forward:/fallback/{service}}). The answer says which of three things happened,
 * because a client should react differently to each:
 * <ul>
 *   <li><b>504</b>: the service took longer than the route's timeout. The request may still have been
 *       carried out, so a client must not blindly resend a write.</li>
 *   <li><b>503 with Retry-After</b>: the breaker is open, so the service was not even called. The
 *       header says when the breaker will next let a trial call through.</li>
 *   <li><b>503</b>: the service could not be reached (refused or reset the connection).</li>
 * </ul>
 * A response from the service, even a 500, never comes here: that is the service's answer, and
 * the client gets it as it is.
 */
@Slf4j
@RestController
@RequestMapping("/fallback")
@RequiredArgsConstructor
public class FallbackController {

    private final CircuitBreakerRegistry circuitBreakers;

    // Every HTTP method: a forwarded request keeps its original method (POST, DELETE, ...)
    @RequestMapping("/{service}")
    public ResponseEntity<ProblemDetail> fallback(@PathVariable String service, ServerWebExchange exchange) {
        Throwable failure = exchange.getAttribute(CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR);

        if (isTimeout(failure)) {
            return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).body(ProblemResponseWriter.problem(exchange,
                    HttpStatus.GATEWAY_TIMEOUT, "The " + service + " did not answer in time. The request may still"
                            + " have been carried out: check before repeating a change."));
        }

        HttpHeaders headers = new HttpHeaders();
        String detail;
        if (failure instanceof CallNotPermittedException) {
            long waitSeconds = circuitBreakers.circuitBreaker(service).getCircuitBreakerConfig()
                    .getWaitIntervalFunctionInOpenState().apply(1) / 1000;
            headers.set(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, waitSeconds)));
            detail = "The " + service + " is failing, so requests to it are paused. Please retry later.";
        } else {
            log.warn("{} unreachable: {}", service, failure == null ? "no cause recorded" : failure.toString());
            detail = "The " + service + " is temporarily unavailable. Please retry later.";
        }
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).headers(headers)
                .body(ProblemResponseWriter.problem(exchange, HttpStatus.SERVICE_UNAVAILABLE, detail));
    }

    /** The route's response-timeout (reported by the HTTP client as a 504) or the breaker's time limit. */
    private static boolean isTimeout(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof TimeoutException) {
                return true;
            }
            if (cause instanceof ResponseStatusException status && status.getStatusCode().value() == 504) {
                return true;
            }
        }
        return false;
    }
}
