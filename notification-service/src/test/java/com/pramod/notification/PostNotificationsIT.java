package com.pramod.notification;

import com.pramod.common.events.CommentCreatedEvent;
import com.pramod.common.events.CommentDeletedEvent;
import com.pramod.common.events.DomainEvent;
import com.pramod.common.events.EventHeaders;
import com.pramod.common.events.PostDeletedEvent;
import com.pramod.common.events.PostLikedEvent;
import com.pramod.common.events.PostUnlikedEvent;
import com.pramod.common.events.Topics;
import com.pramod.notification.entities.NotificationEntity;
import com.pramod.testsupport.TestcontainersConfiguration;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.core.KafkaTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * post.events through a real broker into notifications: likes and comments notify the post's
 * owner once, and taking them back, or deleting the post, takes the notifications away.
 * Every event about one post is sent under its id, as post-service publishes them.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PostNotificationsIT {

    private static final Duration EVENTUALLY = Duration.ofSeconds(30);

    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void aLike_notifiesTheOwnerOnce_andAnUnlikeTakesItBack() {
        String author = unique("author"), fan = unique("fan"), postId = unique("post");
        PostLikedEvent like = new PostLikedEvent(postId, fan, author, Instant.now().toString());
        String likeId = UUID.randomUUID().toString();

        double duplicatesBefore = duplicates("post.liked");
        send(postId, like, likeId);
        send(postId, like, likeId); // redelivered
        send(postId, new PostLikedEvent(postId, author, author, Instant.now().toString()), newId()); // own post

        await().atMost(EVENTUALLY).until(() -> duplicates("post.liked") > duplicatesBefore);
        List<NotificationEntity> notifications = notificationsFor(author);
        assertThat(notifications).hasSize(1);
        assertThat(notifications.get(0).getType()).isEqualTo("LIKE");
        assertThat(notifications.get(0).getActorId()).isEqualTo(fan);
        assertThat(notifications.get(0).getPostId()).isEqualTo(postId);

        send(postId, new PostUnlikedEvent(postId, fan, author), newId());
        await().atMost(EVENTUALLY).until(() -> notificationsFor(author).isEmpty());
    }

    @Test
    void aComment_notifiesTheOwner_andDeletingItTakesTheNotificationAway() {
        String author = unique("author"), fan = unique("fan"), postId = unique("post");
        String kept = unique("comment"), removed = unique("comment");

        send(postId, new CommentCreatedEvent(kept, postId, fan, author, Instant.now().toString()), newId());
        send(postId, new CommentCreatedEvent(removed, postId, fan, author, Instant.now().toString()), newId());
        send(postId, new CommentCreatedEvent(unique("own"), postId, author, author, Instant.now().toString()), newId());
        await().atMost(EVENTUALLY).until(() -> notificationsFor(author).size() == 2);

        send(postId, new CommentDeletedEvent(removed, postId, fan, author), newId());
        await().atMost(EVENTUALLY).untilAsserted(() -> assertThat(notificationsFor(author))
                .extracting(NotificationEntity::getCommentId).containsExactly(kept));
    }

    @Test
    void deletingAPost_removesTheNotificationsAboutIt() {
        String author = unique("author"), fan = unique("fan"), postId = unique("post"), other = unique("post");
        send(postId, new PostLikedEvent(postId, fan, author, Instant.now().toString()), newId());
        send(postId, new CommentCreatedEvent(unique("comment"), postId, fan, author, Instant.now().toString()), newId());
        send(other, new PostLikedEvent(other, fan, author, Instant.now().toString()), newId());
        await().atMost(EVENTUALLY).until(() -> notificationsFor(author).size() == 3);

        send(postId, new PostDeletedEvent(postId, author, Instant.now().toString()), newId());
        await().atMost(EVENTUALLY).untilAsserted(() -> assertThat(notificationsFor(author))
                .extracting(NotificationEntity::getPostId).containsExactly(other));
    }

    private void send(String postId, DomainEvent event, String eventId) {
        ProducerRecord<String, Object> record = new ProducerRecord<>(Topics.POST_EVENTS, postId, event);
        record.headers().add(EventHeaders.ID, eventId.getBytes(StandardCharsets.UTF_8));
        record.headers().add(EventHeaders.TYPE, event.eventType().getBytes(StandardCharsets.UTF_8));
        kafkaTemplate.send(record).join();
    }

    private List<NotificationEntity> notificationsFor(String userId) {
        return mongo.find(query(where("userId").is(userId)), NotificationEntity.class);
    }

    private double duplicates(String type) {
        Counter counter = meterRegistry.find("events.skipped").tags("type", type, "reason", "duplicate").counter();
        return counter == null ? 0 : counter.count();
    }

    private static String newId() {
        return UUID.randomUUID().toString();
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }
}
