package com.pramod.feed.config;

import com.pramod.common.events.Topics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

import java.util.List;

@Configuration
public class KafkaConsumerConfig {
    @Bean
    public DefaultErrorHandler errorHandler(KafkaTemplate<String, Object> kafkaTemplate, MeterRegistry meterRegistry) {

        // Retry 3 times with 2 sec gap
        FixedBackOff backOff = new FixedBackOff(2000L, 3);

        // DLQ publisher. The original record's headers are copied, traceparent included,
        // so a dead-lettered event still leads back to the request that produced it.
        DeadLetterPublishingRecoverer deadLetters =
                new DeadLetterPublishingRecoverer(kafkaTemplate,
                        // Same partition number: the dead-letter topics are declared with as many
                        // partitions (EventTopicsAutoConfiguration)
                        (record, ex) -> new TopicPartition(Topics.deadLetter(record.topic()), record.partition())
                );

        // Every dead letter is an event some user's data is missing; alerting on this counter is
        // how anyone finds out, because nothing else fails visibly.
        // Registered at zero up front: Prometheus cannot see the first increase of a series
        // that appears with the value 1.
        CONSUMED_TOPICS.forEach(topic -> deadLetterCounter(meterRegistry, topic));
        return new DefaultErrorHandler((record, ex) -> {
            deadLetterCounter(meterRegistry, record.topic()).increment();
            deadLetters.accept(record, ex);
        }, backOff);
    }

    private static final List<String> CONSUMED_TOPICS = List.of(Topics.POST_EVENTS, Topics.FOLLOW_EVENTS);

    private static Counter deadLetterCounter(MeterRegistry meterRegistry, String topic) {
        return Counter.builder("kafka.dlq.records")
                .description("Records sent to a dead-letter topic after retries ran out")
                .tag("topic", topic)
                .register(meterRegistry);
    }
}
