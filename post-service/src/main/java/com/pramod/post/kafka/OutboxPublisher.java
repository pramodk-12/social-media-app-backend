package com.pramod.post.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pramod.common.time.Timestamps;
import com.pramod.post.entities.OutboxEvent;
import com.pramod.post.repositories.OutboxRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.transport.ReceiverContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
public class OutboxPublisher {

    private static final long SEND_TIMEOUT_SECONDS = 10;

    private final OutboxRepository outboxRepository;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final ObservationRegistry observationRegistry;

    // How long an event waited between the post being saved and Kafka acknowledging it.
    // This is the delay users feel as "my post is not in my followers' feeds yet".
    private final Timer publishLag;
    private final Counter publishFailures;

    public OutboxPublisher(OutboxRepository outboxRepository,
                           KafkaTemplate<String, Object> kafkaTemplate,
                           ObjectMapper objectMapper,
                           ObservationRegistry observationRegistry,
                           MeterRegistry meterRegistry) {
        this.outboxRepository = outboxRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.observationRegistry = observationRegistry;

        this.publishLag = Timer.builder("outbox.publish.lag")
                .description("Time from writing an outbox event to the broker acknowledging it")
                .publishPercentileHistogram()
                .register(meterRegistry);
        this.publishFailures = Counter.builder("outbox.publish.failures")
                .description("Outbox events whose send failed; they stay NEW and are retried")
                .register(meterRegistry);
        // A growing backlog means Kafka is unreachable or the publisher is stuck: events are
        // safe in Mongo, but feeds have stopped updating
        Gauge.builder("outbox.events.pending", outboxRepository,
                        repository -> repository.countByStatus(OutboxEvent.STATUS_NEW))
                .description("Outbox events not yet acknowledged by Kafka")
                .register(meterRegistry);
    }

    @Scheduled(fixedRate = 5000)
    public void publishEvents() {

        List<OutboxEvent> events = outboxRepository.findTop100ByStatusOrderByCreatedAtAsc(OutboxEvent.STATUS_NEW);

        for (OutboxEvent event : events) {
            try {
                // Send the typed event so JsonSerializer adds the type header consumers rely on
                Object payload = objectMapper.readValue(event.getPayload(), Class.forName(event.getPayloadType()));

                // The outbox row is treated like an incoming message: its stored traceparent becomes
                // the parent of this span, and the Kafka send below becomes a child of it
                Observation.createNotStarted("outbox.publish", () -> storedTraceOf(event), observationRegistry)
                        .contextualName("outbox publish " + event.getEventType())
                        .lowCardinalityKeyValue("event.type", event.getEventType())
                        .highCardinalityKeyValue("outbox.event.id", event.getId())
                        // Wait for the broker ack before marking SENT; on failure the event stays NEW and is retried
                        .observeChecked(() -> kafkaTemplate.send(event.getEventType(), event.getAggregateId(), payload)
                                .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS));

                event.setStatus(OutboxEvent.STATUS_SENT);
                outboxRepository.save(event);
                publishLag.record(Duration.between(event.getCreatedAt(), Timestamps.now()));

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                publishFailures.increment();
                log.error("Failed to publish outbox event {}", event.getId(), e);
            }
        }
    }

    private static ReceiverContext<Map<String, String>> storedTraceOf(OutboxEvent event) {
        ReceiverContext<Map<String, String>> context = new ReceiverContext<>(Map::get);
        context.setCarrier(event.getTraceContext() != null ? event.getTraceContext() : Map.of());
        context.setRemoteServiceName("outbox");
        return context;
    }
}
