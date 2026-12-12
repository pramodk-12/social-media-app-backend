package com.pramod.gateway.observability;

import io.micrometer.tracing.handler.TracingObservationHandler;
import org.springframework.http.server.reactive.observation.ServerRequestObservationContext;
import org.springframework.web.server.ServerWebExchange;

import java.util.Optional;

/** The trace id of the request an exchange belongs to. */
public final class TraceIds {

    private TraceIds() {
    }

    /**
     * Read from the request's observation, which WebFlux keeps in the exchange attributes. Reactive code
     * hops threads, so the thread-local "current span" is not reliable here; the exchange always is.
     */
    public static Optional<String> of(ServerWebExchange exchange) {
        return ServerRequestObservationContext.findCurrent(exchange.getAttributes())
                .map(context -> context.<TracingObservationHandler.TracingContext>get(TracingObservationHandler.TracingContext.class))
                .map(TracingObservationHandler.TracingContext::getSpan)
                .map(span -> span.context().traceId())
                .filter(traceId -> !traceId.isEmpty());
    }
}
