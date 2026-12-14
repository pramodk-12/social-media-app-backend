package com.pramod.common.consumer;

import com.pramod.common.outbox.MongoTransactions;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.kafka.DefaultKafkaConsumerFactoryCustomizer;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JsonDeserializer;

import java.util.Map;

/**
 * One way of handling failures for every service that consumes events; {@code events.consumer.enabled=true}
 * turns it on. Without it a service gets Spring's default: ten immediate attempts, then the record
 * is logged and skipped, so the event is lost to that service without trace.
 * <ul>
 *   <li>Bytes that are not a valid event become a failed record instead of an exception inside
 *       {@code poll()}, before any retry or dead-letter logic could run.</li>
 *   <li>Each failure is retried according to its {@link FailureKind}, then dead-lettered.</li>
 *   <li>Dead letters can be replayed from the actuator, and every skipped duplicate is counted.</li>
 * </ul>
 */
@AutoConfiguration(after = KafkaAutoConfiguration.class)
@ConditionalOnClass(DefaultErrorHandler.class)
@ConditionalOnProperty(prefix = "events.consumer", name = "enabled", havingValue = "true")
public class EventConsumerAutoConfiguration {

    /**
     * Wraps whatever value deserializer the service configured (JSON here). A failure is caught and
     * carried to the listener container as a record that failed, which the error handler dead-letters
     * with its original bytes.
     * <p>
     * The JSON deserializer also stops deleting the {@code __TypeId__} header from each record it
     * reads. A dead letter is a copy of the record as consumed, so without the header a record that
     * failed to deserialize would be parked without its type, and could never be read on replay.
     */
    @Bean
    DefaultKafkaConsumerFactoryCustomizer deserializationFailuresAsFailedRecords() {
        return factory -> {
            Object delegate = factory.getConfigurationProperties().get(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG);
            if (delegate == null || delegate == ErrorHandlingDeserializer.class
                    || ErrorHandlingDeserializer.class.getName().equals(delegate)) {
                return;
            }
            factory.updateConfigs(Map.of(
                    ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ErrorHandlingDeserializer.class,
                    ErrorHandlingDeserializer.VALUE_DESERIALIZER_CLASS, delegate,
                    JsonDeserializer.REMOVE_TYPE_INFO_HEADERS, false));
        };
    }

    @Bean
    ConsumedTopics consumedTopics(KafkaListenerEndpointRegistry registry) {
        return new ConsumedTopics(registry);
    }

    @Bean
    DeadLetterRecoverer deadLetterRecoverer(KafkaTemplate<?, ?> kafkaTemplate, ProducerFactory<?, ?> producerFactory,
                                            MeterRegistry meterRegistry, ConsumedTopics consumedTopics) {
        return new DeadLetterRecoverer(kafkaTemplate, producerFactory, meterRegistry, consumedTopics);
    }

    /**
     * For a service that both consumes and keeps MongoDB transactions (the outbox), so an effect
     * with no natural key, such as a counter, can be applied exactly once.
     */
    @Bean
    @ConditionalOnProperty(prefix = "outbox", name = "enabled", havingValue = "true")
    AppliedEvents appliedEvents(MongoOperations mongo, MongoTransactions transactions) {
        return new AppliedEvents(mongo, transactions);
    }

    /** Picked up by Spring Boot's listener container factory, so every @KafkaListener uses it. */
    @Bean
    DefaultErrorHandler eventErrorHandler(DeadLetterRecoverer deadLetterRecoverer) {
        DefaultErrorHandler handler = new DefaultErrorHandler(deadLetterRecoverer, FailureKind.UNKNOWN.backOff());
        handler.setBackOffFunction((record, failure) -> FailureKind.of(failure).backOff());
        return handler;
    }

    @Bean
    ConsumedEvents consumedEvents(MeterRegistry meterRegistry) {
        return new ConsumedEvents(meterRegistry);
    }

    @Bean
    DeadLetterReplayer deadLetterReplayer(ConsumerFactory<?, ?> consumerFactory, ProducerFactory<?, ?> producerFactory,
                                          @Value("${spring.application.name}") String applicationName) {
        return new DeadLetterReplayer(consumerFactory.getConfigurationProperties(),
                producerFactory.getConfigurationProperties(), applicationName);
    }

    @Bean
    DeadLettersEndpoint deadLettersEndpoint(DeadLetterReplayer deadLetterReplayer, ConsumedTopics consumedTopics) {
        return new DeadLettersEndpoint(deadLetterReplayer, consumedTopics);
    }
}
