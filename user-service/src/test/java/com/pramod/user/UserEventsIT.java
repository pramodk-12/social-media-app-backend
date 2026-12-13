package com.pramod.user;

import com.pramod.common.events.Topics;
import com.pramod.common.events.UserCreatedEvent;
import com.pramod.testsupport.KafkaTopicReader;
import com.pramod.testsupport.TestcontainersConfiguration;
import com.pramod.user.entities.UserEntity;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.testcontainers.kafka.KafkaContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/** user.events through a real broker into a real MongoDB. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class UserEventsIT {

    private static final Duration EVENTUALLY = Duration.ofSeconds(30);

    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private KafkaContainer kafka;
    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Autowired
    private MeterRegistry meterRegistry;

    /**
     * The bug this phase fixed: the profile was created with a full-document save, so a redelivered
     * user.created replaced the profile and wiped the name and bio set since.
     */
    @Test
    void redeliveredUserCreated_keepsTheProfileTheUserHasEditedSince() {
        String userId = new ObjectId().toHexString(), username = unique("ada");
        UserCreatedEvent created = new UserCreatedEvent(userId, username, username + "@example.com", Instant.now().toString());
        kafkaTemplate.send(Topics.USER_EVENTS, userId, created);
        await().atMost(EVENTUALLY).until(() -> mongo.findById(userId, UserEntity.class) != null);

        mongo.updateFirst(query(where("id").is(userId)), new Update().set("name", "Ada").set("bio", "Writes compilers"),
                UserEntity.class);
        double duplicatesBefore = skipped("user.created", "duplicate");
        kafkaTemplate.send(Topics.USER_EVENTS, userId, created);

        await().atMost(EVENTUALLY).until(() -> skipped("user.created", "duplicate") > duplicatesBefore);
        UserEntity profile = mongo.findById(userId, UserEntity.class);
        assertThat(profile.getName()).isEqualTo("Ada");
        assertThat(profile.getBio()).isEqualTo("Writes compilers");
        assertThat(profile.getUsername()).isEqualTo(username);
        assertThat(profile.getAccountStatus()).isEqualTo("ACTIVE");
    }

    /**
     * Before this phase user-service had no dead-letter topic: Spring's default tried a bad event ten
     * times, logged it and moved on, and the event was gone.
     */
    @Test
    void poisonEvent_isDeadLettered_andTheEventBehindItStillArrives() {
        String poisonId = new ObjectId().toHexString(), goodId = new ObjectId().toHexString();
        String key = unique("partition"), poisonName = unique("poison"), goodName = unique("good");
        kafkaTemplate.send(Topics.USER_EVENTS, key, new UserCreatedEvent(poisonId, poisonName, poisonName + "@example.com", "not-a-date"));
        kafkaTemplate.send(Topics.USER_EVENTS, key, new UserCreatedEvent(goodId, goodName, goodName + "@example.com", Instant.now().toString()));

        try (KafkaTopicReader dlq = new KafkaTopicReader(kafka.getBootstrapServers(), Topics.deadLetter(Topics.USER_EVENTS))) {
            var deadLetter = dlq.await(r -> r.value().contains(poisonId), 1, EVENTUALLY, Duration.ZERO).get(0);
            assertThat(new String(deadLetter.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_CONSUMER_GROUP).value(),
                    StandardCharsets.UTF_8)).isEqualTo("user-service-group");
        }
        await().atMost(EVENTUALLY).until(() -> mongo.findById(goodId, UserEntity.class) != null);
        assertThat(mongo.findById(poisonId, UserEntity.class)).isNull();
        assertThat(meterRegistry.get("kafka.dlq.records").tag("topic", Topics.USER_EVENTS).counter().count())
                .isGreaterThanOrEqualTo(1);
    }

    private double skipped(String type, String reason) {
        Counter counter = meterRegistry.find("events.skipped").tags("type", type, "reason", reason).counter();
        return counter == null ? 0 : counter.count();
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }
}
