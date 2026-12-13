package com.pramod.notification;

import com.pramod.common.events.EventHeaders;
import com.pramod.common.events.FollowCreatedEvent;
import com.pramod.common.events.Topics;
import com.pramod.notification.entities.NotificationEntity;
import com.pramod.testsupport.KafkaTopicReader;
import com.pramod.testsupport.TestcontainersConfiguration;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.testcontainers.kafka.KafkaContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/** follow.events through a real broker into notifications, delivered at least once. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class FollowNotificationsIT {

    private static final Duration EVENTUALLY = Duration.ofSeconds(30);

    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private KafkaContainer kafka;
    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void redeliveredFollow_notifiesOnce_butFollowingAgainNotifiesAgain() {
        String fan = unique("fan"), author = unique("author");
        FollowCreatedEvent follow = new FollowCreatedEvent(fan, author);
        String firstFollow = UUID.randomUUID().toString();

        double duplicatesBefore = skipped("follow.created", "duplicate");
        send(follow, firstFollow);
        send(follow, firstFollow);   // the same event, delivered twice

        await().atMost(EVENTUALLY).until(() -> skipped("follow.created", "duplicate") > duplicatesBefore);
        assertThat(notificationsFor(author)).isEqualTo(1);

        // Unfollowed and followed again: a new event with its own id, and a new notification
        send(follow, UUID.randomUUID().toString());
        await().atMost(EVENTUALLY).until(() -> notificationsFor(author) == 2);
    }

    @Test
    void bytesThatAreNotAnEvent_areDeadLetteredByThisService_andTheNextEventStillArrives() {
        String fan = unique("fan"), author = unique("author"), garbage = "{not json " + UUID.randomUUID();
        try (KafkaProducer<String, String> raw = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class))) {
            ProducerRecord<String, String> record = new ProducerRecord<>(Topics.FOLLOW_EVENTS, author, garbage);
            record.headers().add("__TypeId__", FollowCreatedEvent.class.getName().getBytes(StandardCharsets.UTF_8));
            raw.send(record);
        }
        send(new FollowCreatedEvent(fan, author), UUID.randomUUID().toString());

        try (KafkaTopicReader dlq = new KafkaTopicReader(kafka.getBootstrapServers(), Topics.deadLetter(Topics.FOLLOW_EVENTS))) {
            var deadLetter = dlq.await(r -> garbage.equals(r.value()), 1, EVENTUALLY, Duration.ZERO).get(0);
            assertThat(new String(deadLetter.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_CONSUMER_GROUP).value(),
                    StandardCharsets.UTF_8)).isEqualTo("notification-service-group");
        }
        await().atMost(EVENTUALLY).until(() -> notificationsFor(author) == 1);
    }

    /** As the outbox publishes it: keyed by the followed user, with the event's id in ce_id. */
    private void send(FollowCreatedEvent event, String eventId) {
        ProducerRecord<String, Object> record = new ProducerRecord<>(Topics.FOLLOW_EVENTS, event.getFollowingId(), event);
        record.headers().add(EventHeaders.ID, eventId.getBytes(StandardCharsets.UTF_8));
        record.headers().add(EventHeaders.TYPE, event.eventType().getBytes(StandardCharsets.UTF_8));
        kafkaTemplate.send(record).join();
    }

    private long notificationsFor(String userId) {
        return mongo.count(query(where("userId").is(userId)), NotificationEntity.class);
    }

    private double skipped(String type, String reason) {
        Counter counter = meterRegistry.find("events.skipped").tags("type", type, "reason", reason).counter();
        return counter == null ? 0 : counter.count();
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }
}
