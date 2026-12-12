package com.pramod.post.observability;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * Captures the current trace context as W3C headers ({@code traceparent}), to be stored with
 * work that finishes later on another thread: the outbox. Without it, the request that saved a
 * post and the job that publishes its event would show up as two unrelated traces.
 */
@Component
public class TraceContexts {

    private final ObjectProvider<Tracer> tracer;
    private final ObjectProvider<Propagator> propagator;

    public TraceContexts(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    /** The current trace as propagation headers, or an empty map when nothing is being traced. */
    public Map<String, String> current() {
        Tracer currentTracer = tracer.getIfAvailable();
        Propagator currentPropagator = propagator.getIfAvailable();
        Span span = currentTracer != null ? currentTracer.currentSpan() : null;
        if (span == null || currentPropagator == null) {
            return Map.of();
        }
        Map<String, String> headers = new HashMap<>();
        currentPropagator.inject(span.context(), headers, Map::put);
        return headers;
    }
}
