package com.pramod.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.pramod.common.security.GatewayHeaders;
import com.pramod.post.entities.OutboxEvent;
import com.pramod.post.entities.PostEntity;
import com.pramod.post.repositories.OutboxRepository;
import com.pramod.testsupport.KafkaTopicReader;
import com.pramod.testsupport.TestcontainersConfiguration;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.testcontainers.kafka.KafkaContainer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * The transactional outbox against a real MongoDB replica set (multi-document transactions)
 * and a real Kafka broker.
 * <p>
 * Spring Boot switches tracing and metrics export off in tests; {@code @AutoConfigureObservability}
 * turns them back on, so trace propagation and the Prometheus endpoint can be checked too.
 */
@AutoConfigureObservability
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "post.upload.dir=target/it-uploads")
@Import(TestcontainersConfiguration.class)
class PostOutboxIT {

    private static final Path UPLOADS = Path.of("target/it-uploads");
    // A PNG signature and IHDR header: enough for the magic-byte check
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 13, 'I', 'H', 'D', 'R'};

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private KafkaContainer kafka;
    @MockitoSpyBean
    private OutboxRepository outboxRepository;

    @Test
    void createPost_commitsPostAndOutboxRow_thenPublisherDeliversEventKeyedByPostId() {
        String author = unique("author");

        ResponseEntity<JsonNode> created = createPost(author, "hello outbox");
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String postId = created.getBody().get("id").asText();

        // The scheduled publisher (every 5 s) sends the row and marks it SENT
        try (KafkaTopicReader reader = new KafkaTopicReader(kafka.getBootstrapServers(), "post.created")) {
            var events = reader.await(r -> postId.equals(r.key()), 1, Duration.ofSeconds(30), Duration.ofSeconds(1));
            assertThat(events).hasSize(1);
            assertThat(events.get(0).value()).contains(author).contains("hello outbox");
        }
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(mongo.findOne(query(where("aggregateId").is(postId)), OutboxEvent.class).getStatus())
                        .isEqualTo(OutboxEvent.STATUS_SENT));
    }

    @Test
    void requestTrace_survivesTheOutbox_andTravelsInTheKafkaRecordHeaders() {
        String author = unique("tracer");
        // As if the gateway had started this trace: the service must continue it, not start its own
        String traceId = randomHex(16);
        HttpHeaders headers = identity(author);
        headers.set("traceparent", "00-" + traceId + "-" + randomHex(8) + "-01");

        ResponseEntity<JsonNode> created = createPost(headers, "traced");
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String postId = created.getBody().get("id").asText();

        // Stored with the row inside the request...
        OutboxEvent row = mongo.findOne(query(where("aggregateId").is(postId)), OutboxEvent.class);
        assertThat(row.getTraceContext()).containsKey("traceparent");
        assertThat(row.getTraceContext().get("traceparent")).contains(traceId);

        // ...and continued by the scheduled publisher, seconds later on another thread, so the
        // record consumers receive belongs to the same trace as the HTTP request
        try (KafkaTopicReader reader = new KafkaTopicReader(kafka.getBootstrapServers(), "post.created")) {
            var events = reader.await(r -> postId.equals(r.key()), 1, Duration.ofSeconds(30), Duration.ofSeconds(1));
            assertThat(events).hasSize(1);
            var header = events.get(0).headers().lastHeader("traceparent");
            assertThat(header).as("traceparent header on the Kafka record").isNotNull();
            assertThat(new String(header.value(), StandardCharsets.UTF_8)).contains(traceId);
        }
    }

    @Test
    void errorResponses_carryTheTraceId() {
        String traceId = randomHex(16);
        HttpHeaders headers = identity(unique("reader"));
        headers.set("traceparent", "00-" + traceId + "-" + randomHex(8) + "-01");

        ResponseEntity<JsonNode> missing = http.exchange("/api/posts/" + new org.bson.types.ObjectId(),
                HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);

        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody().get("traceId").asText()).isEqualTo(traceId);
    }

    @Test
    void prometheusEndpoint_exposesTheOutboxMetrics() {
        String author = unique("metrics");
        createPost(author, "counted");

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            String metrics = http.getForObject("/actuator/prometheus", String.class);
            assertThat(metrics)
                    .contains("outbox_events_pending{")
                    .contains("outbox_publish_lag_seconds_count{")
                    .contains("http_server_requests_seconds_bucket{")
                    .contains("application=\"post-service\"");
        });
    }

    @Test
    void failureInsideTheTransaction_rollsBackThePost_andDeletesTheStoredImage() throws IOException {
        String author = unique("author");
        doThrow(new IllegalStateException("simulated outbox write failure"))
                .when(outboxRepository).save(any(OutboxEvent.class));
        long imagesBefore = countImages();

        ResponseEntity<JsonNode> response = createPost(author, "never committed");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        // The post was inserted first, inside the transaction: the abort must have undone it
        assertThat(mongo.count(query(where("userId").is(author)), PostEntity.class)).isZero();
        // The image is written before the transaction, so it is removed by compensation instead
        assertThat(countImages()).isEqualTo(imagesBefore);
    }

    @Test
    void secondPage_usesTheCompoundIndex_withoutSorting_andReadsOnlyThePage() {
        String author = unique("pager");
        Instant t0 = Instant.parse("2026-01-01T00:00:00Z");
        List<PostEntity> seeded = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            seeded.add(PostEntity.builder().userId(author).caption("p" + i).createdAt(t0.plusSeconds(i)).build());
        }
        mongo.insertAll(seeded);

        String cursor = getPage(author, null).get("nextCursor").asText();
        mongo.getDb().runCommand(new Document("profile", 2));
        JsonNode page2 = getPage(author, cursor);
        mongo.getDb().runCommand(new Document("profile", 0));

        List<String> captions = new ArrayList<>();
        page2.get("items").forEach(item -> captions.add(item.get("caption").asText()));
        assertThat(captions).containsExactly("p19", "p18", "p17", "p16", "p15", "p14", "p13", "p12", "p11", "p10");

        Document plan = mongo.find(new Query(where("ns").is(mongo.getDb().getName() + ".posts")
                                .and("command.filter.$and").exists(true))
                        .with(Sort.by(Sort.Direction.DESC, "ts")).limit(1),
                Document.class, "system.profile").get(0);
        assertThat(plan.getString("planSummary")).contains("IXSCAN { userId: 1, createdAt: -1, _id: -1 }");
        assertThat(plan.getBoolean("hasSortStage", false)).as("in-memory sort").isFalse();
        // limit 10 + 1 look-ahead row + the cursor's own row, which the range bound includes
        assertThat(plan.getInteger("docsExamined")).isLessThanOrEqualTo(12);
    }

    private JsonNode getPage(String author, String cursor) {
        String url = "/api/posts/user/" + author + "?limit=10" + (cursor == null ? "" : "&cursor=" + cursor);
        return http.exchange(url, HttpMethod.GET, new HttpEntity<>(identity(author)), JsonNode.class).getBody();
    }

    private ResponseEntity<JsonNode> createPost(String author, String caption) {
        return createPost(identity(author), caption);
    }

    private ResponseEntity<JsonNode> createPost(HttpHeaders headers, String caption) {
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("image", new ByteArrayResource(PNG) {
            @Override
            public String getFilename() {
                return "photo.png";
            }
        });
        form.add("caption", caption);
        return http.postForEntity("/api/posts", new HttpEntity<>(form, headers), JsonNode.class);
    }

    /** What the gateway would forward after validating the caller's JWT. */
    private static HttpHeaders identity(String userId) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(GatewayHeaders.USER_ID, userId);
        headers.set(GatewayHeaders.USER_NAME, userId);
        return headers;
    }

    private static long countImages() throws IOException {
        if (!Files.exists(UPLOADS)) {
            return 0;
        }
        try (Stream<Path> files = Files.list(UPLOADS)) {
            return files.count();
        }
    }

    private static String randomHex(int bytes) {
        byte[] random = new byte[bytes];
        ThreadLocalRandom.current().nextBytes(random);
        return HexFormat.of().formatHex(random);
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }
}
