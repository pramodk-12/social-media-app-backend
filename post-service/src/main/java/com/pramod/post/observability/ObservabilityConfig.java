package com.pramod.post.observability;

import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ObservabilityConfig {

    /**
     * The outbox publisher runs every 5 seconds. Observed as a scheduled task, each run would be a
     * new, almost empty trace, and the Kafka send inside it would hang off that trace instead of
     * the request that created the post. The publisher opens its own observation per event instead.
     */
    @Bean
    ObservationPredicate skipScheduledTaskObservations() {
        return (name, context) -> !"tasks.scheduled.execution".equals(name);
    }
}
