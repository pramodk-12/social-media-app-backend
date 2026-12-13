package com.pramod.common.outbox;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.Map;

/**
 * An event waiting to be published, written in the same transaction as the change it announces.
 * Indexes are created by {@link OutboxPublisher} at start-up: status first for the "oldest unsent"
 * query, and a TTL index that deletes rows some days after they were sent.
 */
@Document(collection = OutboxEvent.COLLECTION)
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OutboxEvent {

    public static final String COLLECTION = "outbox_events";

    public static final String STATUS_NEW = "NEW";
    public static final String STATUS_SENT = "SENT";
    /** Unreadable rows (an event class that no longer exists): retrying can never fix them. */
    public static final String STATUS_FAILED = "FAILED";

    @Id
    private String id;

    // The envelope (ce_* headers). The id is fixed here, at write time: if the publisher sends this
    // row twice (it crashed before marking it SENT), both records carry the same id, which is what
    // lets a consumer recognise the duplicate
    private String eventId;
    private String eventType;   // e.g. post.created

    private String topic;       // e.g. post.events
    private String messageKey;  // the aggregate id: records with one key stay in order

    private String payloadType; // the event class, which consumers receive the body as
    private String payload;     // JSON

    private String status;

    // W3C trace headers (traceparent) of the request that wrote the event. The publisher continues
    // this trace, so one trace runs from the HTTP request through Kafka to every consumer.
    private Map<String, String> traceContext;

    private Instant createdAt;
    private Instant sentAt;
}
