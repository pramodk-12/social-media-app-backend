package com.pramod.gateway.observability;

import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.reactive.observation.ServerRequestObservationContext;

@Configuration(proxyBeanMethods = false)
public class ObservabilityConfig {

    /**
     * Health checks and metric scrapes are not traced: they would bury real requests in Jaeger.
     * Nor is Spring Security's filter chain, which adds four spans to every request.
     */
    @Bean
    ObservationPredicate skipActuatorAndSecurityObservations() {
        return (name, context) -> !name.startsWith("spring.security.")
                && !(context instanceof ServerRequestObservationContext request
                && request.getCarrier().getPath().value().startsWith("/actuator"));
    }
}
