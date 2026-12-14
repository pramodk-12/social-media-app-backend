package com.pramod.common.consumer;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * An event whose effect this service has applied, by its CloudEvents id. Kept for 7 days, as long
 * as Kafka keeps the event by default: a redelivery or replay older than that is not recognised.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Document(collection = "applied_events")
public class AppliedEvent {

    public static final int KEEP_SECONDS = 7 * 24 * 60 * 60;

    @Id
    private String eventId;

    @Indexed(name = "expire_after_7_days", expireAfterSeconds = KEEP_SECONDS)
    private Instant appliedAt;
}
