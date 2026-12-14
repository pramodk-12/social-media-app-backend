package com.pramod.common.consumer;

import com.pramod.common.outbox.MongoTransactions;
import com.pramod.common.time.Timestamps;
import org.springframework.data.mongodb.core.MongoOperations;

import java.util.function.BooleanSupplier;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Applies an event's effect at most once, for effects that have no natural key to make them
 * idempotent. A counter is the usual case: "+1" applied twice is wrong, and nothing in the counter
 * shows which events it already holds.
 * <p>
 * The effect and a record of the event id commit in one transaction, so either both happen or
 * neither does; a redelivered event finds its id and changes nothing. Two consumers handed the
 * same event at once (during a rebalance) both try to record it: one commits, the other's write
 * conflict is retried by {@link MongoTransactions} and then finds the id.
 */
public class AppliedEvents {

    private final MongoOperations mongo;
    private final MongoTransactions transactions;

    public AppliedEvents(MongoOperations mongo, MongoTransactions transactions) {
        this.mongo = mongo;
        this.transactions = transactions;
    }

    /**
     * @return false, having changed nothing, if the event was applied before
     * @throws IllegalArgumentException without an event id: such a record cannot be deduplicated,
     *                                  and it is dead-lettered as bad data
     */
    public boolean applyOnce(String eventId, Runnable effect) {
        if (eventId == null || eventId.isBlank()) {
            throw new IllegalArgumentException("An event without a ce_id cannot be applied exactly once");
        }
        BooleanSupplier firstTime = () -> {
            if (mongo.exists(query(where("_id").is(eventId)), AppliedEvent.class)) {
                return false;
            }
            mongo.insert(new AppliedEvent(eventId, Timestamps.now()));
            effect.run();
            return true;
        };
        return transactions.execute(firstTime::getAsBoolean);
    }
}
