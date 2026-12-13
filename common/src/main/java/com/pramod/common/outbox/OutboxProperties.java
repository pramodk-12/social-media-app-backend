package com.pramod.common.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * @param enabled      whether this service publishes events through the outbox
 * @param pollInterval the fallback: a new row normally wakes the publisher at once (change stream);
 *                     a sweep this often catches any wake-up that was missed
 * @param batchSize    rows sent per round, all in flight together
 * @param retention    how long sent rows are kept, for debugging, before a TTL index deletes them
 */
@ConfigurationProperties("outbox")
public record OutboxProperties(
        boolean enabled,
        @DefaultValue("5s") Duration pollInterval,
        @DefaultValue("100") int batchSize,
        @DefaultValue("7d") Duration retention) {

    /**
     * The leader renews its lease every round, so the lease must outlive a few rounds; it is also how
     * long a crashed leader's events wait before another replica takes over.
     */
    public Duration leaseTtl() {
        Duration threeRounds = pollInterval.multipliedBy(3);
        Duration floor = Duration.ofSeconds(30);
        return threeRounds.compareTo(floor) > 0 ? threeRounds : floor;
    }
}
