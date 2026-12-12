package com.pramod.post.entities;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.Map;

@Document(collection = "outbox_events")
// The publisher polls "oldest NEW events first" every few seconds; without this index each
// poll scans every event ever written, and SENT ones are never deleted (yet: Phase 5)
@CompoundIndex(name = "status_oldest_first", def = "{'status': 1, 'createdAt': 1}")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OutboxEvent {

    public static final String STATUS_NEW = "NEW";
    public static final String STATUS_SENT = "SENT";

    @Id
    private String id;

    private String aggregateType; // POST
    private String aggregateId;   // postId

    private String eventType;     // Kafka topic, e.g. post.created
    private String payloadType;   // fully-qualified event class, e.g. com.pramod.common.events.PostCreatedEvent
    private String payload;       // JSON

    private String status;        // NEW, SENT

    // W3C trace headers (traceparent) of the request that wrote the event. The publisher continues
    // this trace, so one trace runs from the HTTP request through Kafka to every consumer.
    private Map<String, String> traceContext;

    private Instant createdAt;
}
