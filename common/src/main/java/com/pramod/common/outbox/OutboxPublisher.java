package com.pramod.common.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.MongoChangeStreamCursor;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.changestream.ChangeStreamDocument;
import com.pramod.common.events.EventHeaders;
import com.pramod.common.time.Timestamps;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.transport.ReceiverContext;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.kafka.core.KafkaTemplate;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * The read side of the transactional outbox: sends recorded events to Kafka, oldest first, and
 * marks them SENT once the broker has acknowledged them. Delivery is at-least-once: a crash between
 * the acknowledgement and the SENT mark sends the event again, with the same {@code ce_id}.
 * <ul>
 *     <li><b>One sender per service.</b> Every replica runs this, but only the holder of the
 *     {@link OutboxLease} publishes, so events are neither sent twice in parallel nor reordered.</li>
 *     <li><b>Woken by the database, not a timer.</b> A MongoDB change stream on the outbox collection
 *     rings a doorbell for every committed insert, from any replica, so an event leaves within
 *     milliseconds. The rows stay the source of truth: the change stream only says "look now", and
 *     a sweep every {@code outbox.poll-interval} catches any ring that was missed.</li>
 *     <li><b>Batched.</b> A round puts up to {@code outbox.batch-size} records in flight together and
 *     then waits for all their acknowledgements, instead of one round trip per event.</li>
 * </ul>
 * Ordering: rows are sent in {@code createdAt} order, and Kafka keeps the order of records with the
 * same key. A failed send ends the round, so later events for that key are not sent ahead of it.
 */
public class OutboxPublisher implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private static final Duration SEND_TIMEOUT = Duration.ofSeconds(10);

    private final MongoOperations mongo;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final ObservationRegistry observationRegistry;
    private final OutboxProperties properties;
    private final OutboxLease lease;
    private final String source;

    private final Timer publishLag;
    private final Counter sendFailures;
    private final Counter unreadableEvents;
    private final AtomicInteger leader = new AtomicInteger();

    // Rung by the change stream; a ring that arrives during a round makes the next round start at once
    private final Semaphore doorbell = new Semaphore(0);
    private volatile boolean running;
    private Thread publisherThread;
    private Thread watcherThread;

    public OutboxPublisher(MongoOperations mongo,
                           KafkaTemplate<String, Object> kafkaTemplate,
                           ObjectMapper objectMapper,
                           ObservationRegistry observationRegistry,
                           MeterRegistry meterRegistry,
                           OutboxProperties properties,
                           String serviceName) {
        this.mongo = mongo;
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.observationRegistry = observationRegistry;
        this.properties = properties;
        this.source = "/" + serviceName;
        // pid@host plus a random part: unique per process, and readable in the lease document
        String owner = ManagementFactory.getRuntimeMXBean().getName() + "/" + UUID.randomUUID().toString().substring(0, 8);
        this.lease = new OutboxLease(mongo, serviceName + "-outbox", owner, properties.leaseTtl());

        // How long an event waited between its transaction and Kafka's acknowledgement. This is the
        // delay users feel as "my post is not in my followers' feeds yet".
        this.publishLag = Timer.builder("outbox.publish.lag")
                .description("Time from writing an outbox event to the broker acknowledging it")
                .publishPercentileHistogram()
                .register(meterRegistry);
        this.sendFailures = Counter.builder("outbox.publish.failures")
                .description("Outbox events not sent: reason=send stay NEW and are retried, reason=unreadable are marked FAILED")
                .tag("reason", "send")
                .register(meterRegistry);
        this.unreadableEvents = Counter.builder("outbox.publish.failures")
                .description("Outbox events not sent: reason=send stay NEW and are retried, reason=unreadable are marked FAILED")
                .tag("reason", "unreadable")
                .register(meterRegistry);
        // A growing backlog means Kafka is unreachable or no replica holds the lease: events are
        // safe in Mongo, but nothing downstream is updating
        Gauge.builder("outbox.events.pending", mongo,
                        m -> m.count(query(where("status").is(OutboxEvent.STATUS_NEW)), OutboxEvent.class))
                .description("Outbox events not yet acknowledged by Kafka")
                .register(meterRegistry);
        // Exactly one replica per service should report 1
        Gauge.builder("outbox.leader", leader, AtomicInteger::get)
                .description("1 while this replica holds the outbox lease and publishes")
                .register(meterRegistry);
    }

    @Override
    public void start() {
        createIndexes();
        running = true;
        publisherThread = Thread.ofPlatform().name("outbox-publisher").daemon().start(this::publishLoop);
        watcherThread = Thread.ofPlatform().name("outbox-watcher").daemon().start(this::watchInserts);
    }

    @Override
    public void stop() {
        running = false;
        doorbell.release(); // wake the publisher so it sees running == false
        join(publisherThread);
        join(watcherThread);
        try {
            lease.release();
        } catch (RuntimeException e) {
            log.warn("Could not release the outbox lease; another replica takes over when it expires", e);
        }
        leader.set(0);
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /**
     * Sends unsent events oldest first, a batch at a time, until none are left, a send fails or the
     * lease is lost.
     *
     * @return how many events were acknowledged by Kafka
     */
    public int publishPending() throws InterruptedException {
        int sent = 0;
        while (true) {
            List<OutboxEvent> batch = mongo.find(query(where("status").is(OutboxEvent.STATUS_NEW))
                            .with(Sort.by("createdAt", "_id"))
                            .limit(properties.batchSize()),
                    OutboxEvent.class);
            if (batch.isEmpty()) {
                return sent;
            }
            Round round = send(batch);
            sent += round.delivered();
            // A failure ends the round: sending the events behind it now could reorder a key.
            // A full batch means more may be waiting; renewing the lease first keeps a slow drain
            // from outliving it.
            if (round.failed() || batch.size() < properties.batchSize() || !lease.tryAcquire()) {
                return sent;
            }
        }
    }

    private void publishLoop() {
        while (running) {
            try {
                if (lease.tryAcquire()) {
                    leader.set(1);
                    publishPending();
                } else {
                    leader.set(0);
                }
                // Wait for a ring, or the sweep interval. drainPermits: many rings are one round
                doorbell.tryAcquire(properties.pollInterval().toMillis(), TimeUnit.MILLISECONDS);
                doorbell.drainPermits();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                log.warn("Outbox round failed; retrying in {}", properties.pollInterval(), e);
                sleepQuietly(properties.pollInterval());
            }
        }
    }

    /**
     * Rings the doorbell for each insert into the outbox collection, by any replica. Inserts made in
     * a transaction appear here only once it commits, which is exactly when they may be sent.
     */
    private void watchInserts() {
        while (running) {
            try (MongoChangeStreamCursor<ChangeStreamDocument<Document>> inserts = mongo
                    .getCollection(OutboxEvent.COLLECTION)
                    .watch(List.of(
                            Aggregates.match(Filters.eq("operationType", "insert")),
                            // Only the signal matters, not the document
                            Aggregates.project(Projections.include("operationType"))))
                    .maxAwaitTime(1, TimeUnit.SECONDS)
                    .cursor()) {
                while (running) {
                    if (inserts.tryNext() != null) {
                        doorbell.release();
                    }
                }
            } catch (RuntimeException e) {
                if (running) {
                    log.warn("Outbox change stream failed; polling every {} until it reconnects",
                            properties.pollInterval(), e);
                    sleepQuietly(properties.pollInterval());
                }
            }
        }
    }

    private Round send(List<OutboxEvent> batch) throws InterruptedException {
        List<CompletableFuture<?>> acks = new ArrayList<>(batch.size());
        for (OutboxEvent event : batch) {
            acks.add(sendOne(event));
        }

        List<OutboxEvent> delivered = new ArrayList<>();
        List<String> unreadable = new ArrayList<>();
        boolean failed = false;
        long deadline = System.nanoTime() + SEND_TIMEOUT.toNanos();
        for (int i = 0; i < batch.size(); i++) {
            OutboxEvent event = batch.get(i);
            try {
                acks.get(i).get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                delivered.add(event);
            } catch (ExecutionException e) {
                if (e.getCause() instanceof UnreadableEventException) {
                    unreadable.add(event.getId());
                    unreadableEvents.increment();
                    log.error("Outbox event {} cannot be read and will not be sent", event.getId(), e.getCause());
                } else {
                    failed = true;
                    sendFailures.increment();
                    log.error("Failed to publish outbox event {}", event.getId(), e.getCause());
                }
            } catch (TimeoutException e) {
                failed = true;
                sendFailures.increment();
                log.error("No acknowledgement for outbox event {} within {}", event.getId(), SEND_TIMEOUT);
            }
        }

        Instant now = Timestamps.now();
        if (!delivered.isEmpty()) {
            mongo.updateMulti(query(where("_id").in(delivered.stream().map(OutboxEvent::getId).toList())),
                    new Update().set("status", OutboxEvent.STATUS_SENT).set("sentAt", now), OutboxEvent.class);
            delivered.forEach(event -> publishLag.record(Duration.between(event.getCreatedAt(), now)));
        }
        if (!unreadable.isEmpty()) {
            mongo.updateMulti(query(where("_id").in(unreadable)),
                    new Update().set("status", OutboxEvent.STATUS_FAILED), OutboxEvent.class);
        }
        return new Round(delivered.size(), failed);
    }

    private CompletableFuture<?> sendOne(OutboxEvent event) {
        ProducerRecord<String, Object> record;
        try {
            // The typed event, so the JSON serializer adds the type header consumers dispatch on
            Object payload = objectMapper.readValue(event.getPayload(), Class.forName(event.getPayloadType()));
            record = new ProducerRecord<>(event.getTopic(), null, event.getMessageKey(), payload, envelope(event));
        } catch (Exception e) {
            // A class that no longer exists, a row without a topic: left NEW, it would fail every
            // round and hold up every event behind it
            return CompletableFuture.failedFuture(new UnreadableEventException(e));
        }
        try {
            // The row is treated like an incoming message: its stored traceparent becomes the parent
            // of this span, and the Kafka send inside it becomes a child of that
            return Observation.createNotStarted("outbox.publish", () -> storedTraceOf(event), observationRegistry)
                    .contextualName("outbox publish " + event.getEventType())
                    .lowCardinalityKeyValue("event.type", event.getEventType())
                    .highCardinalityKeyValue("event.id", event.getEventId())
                    .observe(() -> kafkaTemplate.send(record));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private Headers envelope(OutboxEvent event) {
        RecordHeaders headers = new RecordHeaders();
        add(headers, EventHeaders.SPEC_VERSION, EventHeaders.SPEC_VERSION_1_0);
        add(headers, EventHeaders.ID, event.getEventId());
        add(headers, EventHeaders.SOURCE, source);
        add(headers, EventHeaders.TYPE, event.getEventType());
        add(headers, EventHeaders.SUBJECT, event.getMessageKey());
        add(headers, EventHeaders.TIME, event.getCreatedAt().toString());
        add(headers, EventHeaders.CONTENT_TYPE, "application/json");
        return headers;
    }

    private static void add(Headers headers, String name, String value) {
        if (value != null) {
            headers.add(name, value.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void createIndexes() {
        IndexOperations indexes = mongo.indexOps(OutboxEvent.class);
        // The one query: "unsent, oldest first". Status first, so SENT history is never scanned
        indexes.ensureIndex(new Index().on("status", Sort.Direction.ASC).on("createdAt", Sort.Direction.ASC)
                .on("_id", Sort.Direction.ASC).named("unsent_oldest_first"));
        // MongoDB deletes rows once sentAt is older than the retention; rows without sentAt never expire
        indexes.ensureIndex(new Index().on("sentAt", Sort.Direction.ASC).expire(properties.retention())
                .named("sent_expiry"));
    }

    private static ReceiverContext<Map<String, String>> storedTraceOf(OutboxEvent event) {
        ReceiverContext<Map<String, String>> context = new ReceiverContext<>(Map::get);
        context.setCarrier(event.getTraceContext() != null ? event.getTraceContext() : Map.of());
        context.setRemoteServiceName("outbox");
        return context;
    }

    private static void join(Thread thread) {
        if (thread == null) {
            return;
        }
        try {
            thread.join(SEND_TIMEOUT.plusSeconds(2).toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void sleepQuietly(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    OutboxLease lease() {
        return lease;
    }

    private record Round(int delivered, boolean failed) {
    }

    /** A row that cannot be turned into a record: no number of retries will fix it. */
    private static final class UnreadableEventException extends RuntimeException {
        UnreadableEventException(Throwable cause) {
            super(cause);
        }
    }
}
