package com.pramod.common.consumer;

import com.pramod.common.events.DomainEvent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * Counts events a consumer received but had no reason to apply.
 * <p>
 * Kafka delivers at least once: a crash before the offset commit, a rebalance, a retry or a
 * dead-letter replay all hand a consumer an event it may already have applied. Every consumer is
 * written so that applying an event again changes nothing; this counter shows how often that
 * happens, which is otherwise invisible.
 */
@Slf4j
public class ConsumedEvents {

    private final MeterRegistry meterRegistry;

    public ConsumedEvents(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /** Already applied: a redelivery or a replay. */
    public void duplicate(DomainEvent event) {
        skipped(event, "duplicate");
    }

    /** Made obsolete by a newer event for the same thing, e.g. a create replayed after its delete. */
    public void stale(DomainEvent event) {
        skipped(event, "stale");
    }

    private void skipped(DomainEvent event, String reason) {
        log.debug("Skipped {} event {}: {}", reason, event.eventType(), event);
        Counter.builder("events.skipped")
                .description("Events received but not applied, because they were already applied (duplicate) or obsolete (stale)")
                .tag("type", event.eventType())
                .tag("reason", reason)
                .register(meterRegistry)
                .increment();
    }
}
