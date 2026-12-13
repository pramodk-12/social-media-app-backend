package com.pramod.common.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pramod.common.events.DomainEvent;
import com.pramod.common.observability.TraceContexts;
import com.pramod.common.time.Timestamps;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;

/**
 * The write side of the transactional outbox: records an event in the same MongoDB transaction as
 * the change it announces. Both commit or neither does, so there is never a change without its
 * event (lost update downstream) or an event without its change (phantom). {@link OutboxPublisher}
 * delivers it to Kafka afterwards, at least once.
 * <p>
 * Sending to Kafka directly from the request instead has a window between the database commit and
 * the send: a crash, deploy or broker outage there loses the event for good.
 */
public class Outbox {

    private final MongoOperations mongo;
    private final ObjectMapper objectMapper;
    private final TraceContexts traceContexts;

    public Outbox(MongoOperations mongo, ObjectMapper objectMapper, TraceContexts traceContexts) {
        this.mongo = mongo;
        this.objectMapper = objectMapper;
        this.traceContexts = traceContexts;
    }

    /**
     * Records {@code event} for publishing to {@code topic} under {@code key}.
     *
     * @throws IllegalStateException outside a transaction, where the guarantee above would not hold
     */
    public void append(String topic, String key, DomainEvent event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "Outbox.append must run in the transaction that makes the change it announces");
        }
        mongo.insert(OutboxEvent.builder()
                .eventId(UUID.randomUUID().toString())
                .eventType(event.eventType())
                .topic(topic)
                .messageKey(key)
                .payloadType(event.getClass().getName())
                .payload(toJson(event))
                .status(OutboxEvent.STATUS_NEW)
                .traceContext(traceContexts.current())
                .createdAt(Timestamps.now())
                .build());
    }

    private String toJson(DomainEvent event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize " + event.eventType(), e);
        }
    }
}
