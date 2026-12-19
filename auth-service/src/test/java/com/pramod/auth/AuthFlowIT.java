package com.pramod.auth;

import com.pramod.common.events.EventHeaders;
import com.pramod.common.events.Topics;
import com.pramod.testsupport.KafkaTopicReader;
import com.pramod.testsupport.TestcontainersConfiguration;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.testcontainers.kafka.KafkaContainer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Registration against real MongoDB and Kafka: the guarantees here come from the unique indexes
 * and the broker, which mocks cannot reproduce.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "security.tokens.ephemeral-key=true")
@Import(TestcontainersConfiguration.class)
class AuthFlowIT {

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private KafkaContainer kafka;

    @Test
    void register_thenLoginWithDifferentCase_returnsToken() {
        String name = unique("Alice");

        ResponseEntity<Map> registered = register(name, name + "@Example.com");
        assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(registered.getBody()).containsEntry("username", name.toLowerCase());
        String userId = (String) registered.getBody().get("userId");

        // Committed with the account, published through the outbox under the user's id
        try (KafkaTopicReader reader = new KafkaTopicReader(kafka.getBootstrapServers(), Topics.USER_EVENTS)) {
            var events = reader.await(r -> userId.equals(r.key()), 1, Duration.ofSeconds(20), Duration.ZERO);
            assertThat(events).hasSize(1);
            assertThat(EventHeaders.value(events.get(0).headers(), EventHeaders.TYPE)).isEqualTo("user.created");
            assertThat(EventHeaders.value(events.get(0).headers(), EventHeaders.SOURCE)).isEqualTo("/auth-service");
        }

        ResponseEntity<Map> login = http.postForEntity("/auth/login",
                Map.of("username", name.toUpperCase(), "password", "password123"), Map.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat((String) login.getBody().get("accessToken")).isNotBlank();
        assertThat((String) login.getBody().get("refreshToken")).hasSize(43);
        assertThat(login.getBody()).containsEntry("tokenType", "Bearer").containsEntry("expiresInSeconds", 900);
    }

    /** What the gateway does with a token, done by hand: fetch the public keys, check the signature. */
    @Test
    void theAccessToken_verifiesWithTheKeysPublishedAtTheWellKnownPath() throws Exception {
        String name = unique("keys");
        register(name, name + "@example.com");
        String token = (String) http.postForEntity("/auth/login",
                Map.of("username", name, "password", "password123"), Map.class).getBody().get("accessToken");

        ResponseEntity<String> jwks = http.getForEntity("/.well-known/jwks.json", String.class);
        assertThat(jwks.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jwks.getHeaders().getCacheControl()).contains("max-age=300");
        JWKSet keys = JWKSet.parse(jwks.getBody());
        assertThat(keys.getKeys()).allMatch(k -> !k.isPrivate());

        SignedJWT jwt = SignedJWT.parse(token);
        RSAKey key = (RSAKey) keys.getKeyByKeyId(jwt.getHeader().getKeyID());
        assertThat(jwt.verify(new RSASSAVerifier(key))).isTrue();
        assertThat(jwt.getJWTClaimsSet().getStringClaim("preferred_username")).isEqualTo(name.toLowerCase());
    }

    @Test
    void concurrentRegistrationsOfOneUsername_exactlyOneWins_andOneEventIsPublished() throws Exception {
        String name = unique("race");
        int attempts = 8;
        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<HttpStatus>> results = new ArrayList<>();
        for (int i = 0; i < attempts; i++) {
            String email = name + i + "@example.com"; // different emails: only the username collides
            results.add(pool.submit(() -> {
                start.await(); // release all threads together to maximise the overlap
                return HttpStatus.valueOf(register(name, email).getStatusCode().value());
            }));
        }
        start.countDown();
        List<HttpStatus> statuses = new ArrayList<>();
        for (Future<HttpStatus> result : results) {
            statuses.add(result.get());
        }
        pool.shutdown();

        assertThat(statuses).filteredOn(s -> s == HttpStatus.CREATED).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == HttpStatus.CONFLICT).hasSize(attempts - 1);
        assertThat(mongo.count(query(where("username").is(name)), "auth-users")).isEqualTo(1);

        // The losers' transactions rolled back with their inserts, so their events never existed
        try (KafkaTopicReader reader = new KafkaTopicReader(kafka.getBootstrapServers(), Topics.USER_EVENTS)) {
            var events = reader.await(r -> r.value().contains("\"" + name + "\""), 1,
                    Duration.ofSeconds(20), Duration.ofSeconds(2));
            assertThat(events).as("user.created events for %s", name).hasSize(1);
        }
    }

    private ResponseEntity<Map> register(String username, String email) {
        return http.postForEntity("/auth/register",
                Map.of("username", username, "email", email, "password", "password123"), Map.class);
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }
}
