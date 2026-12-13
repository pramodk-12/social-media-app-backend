package com.pramod.common.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pramod.common.observability.TraceContexts;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The transactional outbox for services that publish events: {@code outbox.enabled=true}.
 * Requires MongoDB as a replica set, for multi-document transactions and change streams.
 * Registered in META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports.
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.autoconfigure.data.mongo.MongoDataAutoConfiguration",
        "org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration"})
@ConditionalOnClass({KafkaTemplate.class, MongoOperations.class})
@ConditionalOnProperty(prefix = "outbox", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(OutboxProperties.class)
public class OutboxAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(PlatformTransactionManager.class)
    MongoTransactionManager transactionManager(MongoDatabaseFactory databaseFactory) {
        return new MongoTransactionManager(databaseFactory);
    }

    @Bean
    MongoTransactions mongoTransactions(PlatformTransactionManager transactionManager) {
        return new MongoTransactions(transactionManager);
    }

    @Bean
    @ConditionalOnMissingBean
    TraceContexts traceContexts(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator) {
        return new TraceContexts(tracer, propagator);
    }

    @Bean
    Outbox outbox(MongoOperations mongo, ObjectMapper objectMapper, TraceContexts traceContexts) {
        return new Outbox(mongo, objectMapper, traceContexts);
    }

    @Bean
    OutboxPublisher outboxPublisher(MongoOperations mongo,
                                    KafkaTemplate<String, Object> kafkaTemplate,
                                    ObjectMapper objectMapper,
                                    ObjectProvider<ObservationRegistry> observationRegistry,
                                    MeterRegistry meterRegistry,
                                    OutboxProperties properties,
                                    @Value("${spring.application.name}") String serviceName) {
        return new OutboxPublisher(mongo, kafkaTemplate, objectMapper,
                observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP),
                meterRegistry, properties, serviceName);
    }
}
