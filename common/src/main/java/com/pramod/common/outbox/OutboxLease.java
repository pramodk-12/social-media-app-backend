package com.pramod.common.outbox;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Duration;
import java.time.Instant;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Leader election by lease: of all replicas of a service, only the holder publishes its outbox.
 * <p>
 * Two publishers reading the same rows would send every event twice, and interleave them out of
 * order. One document per service records the holder and an expiry; the holder renews it on every
 * round, and if it dies another replica takes over once the expiry has passed.
 * <p>
 * A lease is not a lock: a holder that stalls (a long GC pause) past its expiry may still send a
 * batch after another replica took over. Delivery is at-least-once either way, and every consumer
 * absorbs duplicates: it applies an event by the key it is about, or by its event id where there is
 * no such key. Replica clocks must roughly agree, as they do with NTP.
 */
public class OutboxLease {

    static final String COLLECTION = "outbox_leases";

    private final MongoOperations mongo;
    private final String name;
    private final String owner;
    private final Duration ttl;

    public OutboxLease(MongoOperations mongo, String name, String owner, Duration ttl) {
        this.mongo = mongo;
        this.name = name;
        this.owner = owner;
        this.ttl = ttl;
    }

    /**
     * Takes the lease if it is free or expired, or renews it if this replica holds it.
     * One atomic upsert: no document, or one this replica may take, is written; when another
     * replica holds a live lease, nothing matches and the insert fails on the _id instead.
     */
    public boolean tryAcquire() {
        Instant now = Instant.now();
        Query mine = query(where("_id").is(name)
                .orOperator(where("owner").is(owner), where("expiresAt").lt(now)));
        try {
            mongo.upsert(mine, new Update().set("owner", owner).set("expiresAt", now.plus(ttl)), COLLECTION);
            return true;
        } catch (DuplicateKeyException heldByAnotherReplica) {
            return false;
        }
    }

    /** Hands the lease back on shutdown, so another replica takes over now instead of at expiry. */
    public void release() {
        mongo.remove(query(where("_id").is(name).and("owner").is(owner)), COLLECTION);
    }

    public String owner() {
        return owner;
    }
}
