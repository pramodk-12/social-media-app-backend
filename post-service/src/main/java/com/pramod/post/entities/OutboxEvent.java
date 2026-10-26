package com.pramod.post.entities;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "outbox_events")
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

    private String createdAt;
}
