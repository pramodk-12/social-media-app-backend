package com.pramod.gateway.observability;

import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Returns the trace id on every response as X-Trace-Id. A client, a support ticket or a test can
 * quote it to find the whole request in Jaeger: gateway, service, Kafka and every consumer.
 */
@Component
public class TraceIdResponseHeaderFilter implements WebFilter {

    public static final String HEADER = "X-Trace-Id";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        TraceIds.of(exchange).ifPresent(traceId -> exchange.getResponse().getHeaders().set(HEADER, traceId));
        return chain.filter(exchange);
    }
}
