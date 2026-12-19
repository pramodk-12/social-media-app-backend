package com.pramod.auth;

import com.nimbusds.jwt.SignedJWT;
import com.pramod.testsupport.TestcontainersConfiguration;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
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
 * Sessions and refresh tokens against a real MongoDB: rotation, reuse detection, logout, expiry, and
 * two refreshes racing with one token. The single-use guarantee comes from MongoDB's findAndModify,
 * which only a real database exercises.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "security.tokens.ephemeral-key=true")
@Import(TestcontainersConfiguration.class)
class SessionIT {

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private MongoTemplate mongo;

    @Test
    void aRefreshToken_isExchangedForANewPair_inTheSameSession() throws Exception {
        Map<String, Object> login = login(newUser());
        String first = (String) login.get("refreshToken");

        ResponseEntity<Map> refreshed = refresh(first);
        assertThat(refreshed.getStatusCode().value()).isEqualTo(200);
        String second = (String) refreshed.getBody().get("refreshToken");
        assertThat(second).isNotEqualTo(first);
        assertThat(refreshed.getBody().get("accessToken")).isNotEqualTo(login.get("accessToken"));
        assertThat(sessionOf((String) refreshed.getBody().get("accessToken")))
                .isEqualTo(sessionOf((String) login.get("accessToken")));

        assertThat(refresh(second).getStatusCode().value()).isEqualTo(200);
    }

    /**
     * The point of rotation: a refresh token that comes back after it was used has been copied. Nothing
     * says whether the user or a thief is presenting it now, so the session ends for both.
     */
    @Test
    void aUsedRefreshTokenPresentedAgain_endsTheWholeSession() {
        String first = (String) login(newUser()).get("refreshToken");
        String second = (String) refresh(first).getBody().get("refreshToken");

        ResponseEntity<Map> replayed = refresh(first);
        assertThat(replayed.getStatusCode().value()).isEqualTo(401);
        assertThat(replayed.getBody()).containsEntry("detail", "Invalid or expired refresh token");

        // The legitimate holder's newer token dies with the session
        assertThat(refresh(second).getStatusCode().value()).isEqualTo(401);
        assertThat(session(first).getString("revokedReason")).isEqualTo("reuse");
    }

    @Test
    void logout_endsTheSession_andSaysNothingAboutUnknownTokens() {
        String token = (String) login(newUser()).get("refreshToken");

        assertThat(post("/auth/logout", token).getStatusCode().value()).isEqualTo(204);
        assertThat(refresh(token).getStatusCode().value()).isEqualTo(401);
        assertThat(session(token).getString("revokedReason")).isEqualTo("logout");

        assertThat(post("/auth/logout", "no-such-token").getStatusCode().value()).isEqualTo(204);
    }

    /** Only the hash is stored: a copy of the collection holds nothing anyone can present. */
    @Test
    void refreshTokens_areStoredAsHashes() {
        String token = (String) login(newUser()).get("refreshToken");

        Document stored = mongo.getCollection("refresh_tokens").find(new Document("_id", sha256(token))).first();
        assertThat(stored).isNotNull();
        assertThat(stored.toJson()).doesNotContain(token);
    }

    /**
     * Eight refreshes with one token at the same instant: findAndModify hands the token to one of
     * them at most. The rest look like reuse, so the session is revoked, and whatever the winner got
     * is dead too.
     */
    @Test
    void concurrentRefreshesWithOneToken_atMostOneWins_andTheSessionEnds() throws Exception {
        String token = (String) login(newUser()).get("refreshToken");
        int attempts = 8;
        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<Map>>> results = new ArrayList<>();
        for (int i = 0; i < attempts; i++) {
            results.add(pool.submit(() -> {
                start.await();
                return refresh(token);
            }));
        }
        start.countDown();
        List<ResponseEntity<Map>> responses = new ArrayList<>();
        for (Future<ResponseEntity<Map>> result : results) {
            responses.add(result.get());
        }
        pool.shutdown();

        List<ResponseEntity<Map>> won = responses.stream().filter(r -> r.getStatusCode().value() == 200).toList();
        assertThat(won.size()).isLessThanOrEqualTo(1);
        assertThat(responses).filteredOn(r -> r.getStatusCode().value() == 401).hasSize(attempts - won.size());
        assertThat(session(token).getString("revokedReason")).isEqualTo("reuse");
        for (ResponseEntity<Map> winner : won) {
            assertThat(refresh((String) winner.getBody().get("refreshToken")).getStatusCode().value()).isEqualTo(401);
        }
    }

    @Test
    void anExpiredRefreshToken_orAnExpiredSession_isRefused() {
        String expiredToken = (String) login(newUser()).get("refreshToken");
        mongo.getCollection("refresh_tokens").updateOne(new Document("_id", sha256(expiredToken)),
                new Document("$set", new Document("expiresAt", java.util.Date.from(Instant.now().minusSeconds(1)))));
        assertThat(refresh(expiredToken).getStatusCode().value()).isEqualTo(401);

        String inOldSession = (String) login(newUser()).get("refreshToken");
        mongo.getCollection("sessions").updateOne(new Document("_id", session(inOldSession).getString("_id")),
                new Document("$set", new Document("expiresAt", java.util.Date.from(Instant.now().minusSeconds(1)))));
        assertThat(refresh(inOldSession).getStatusCode().value()).isEqualTo(401);
    }

    /** Disabling an account takes effect at the next refresh: at most one access-token lifetime later. */
    @Test
    void aDisabledAccount_cannotRefresh() {
        String username = newUser();
        String token = (String) login(username).get("refreshToken");
        mongo.updateFirst(query(where("username").is(username)), new Update().set("accountStatus", "DISABLED"), "auth-users");

        assertThat(refresh(token).getStatusCode().value()).isEqualTo(401);
        assertThat(session(token).getString("revokedReason")).isEqualTo("account_inactive");
    }

    @Test
    void mongoDeletesExpiredTokensAndSessions_onItsOwn() {
        for (String collection : List.of("refresh_tokens", "sessions")) {
            List<Document> ttl = new ArrayList<>();
            mongo.getCollection(collection).listIndexes().forEach(i -> {
                if (i.containsKey("expireAfterSeconds")) {
                    ttl.add(i);
                }
            });
            assertThat(ttl).as(collection).singleElement()
                    .satisfies(i -> assertThat(((Document) i.get("key")).keySet()).containsExactly("expiresAt"));
        }
    }

    @Test
    void aRefreshWithoutAToken_isABadRequest() {
        assertThat(http.postForEntity("/auth/refresh", Map.of(), Map.class).getStatusCode().value()).isEqualTo(400);
    }

    private String newUser() {
        String name = "s" + UUID.randomUUID().toString().substring(0, 8);
        http.postForEntity("/auth/register",
                Map.of("username", name, "email", name + "@example.com", "password", "password123"), Map.class);
        return name;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> login(String username) {
        return http.postForEntity("/auth/login", Map.of("username", username, "password", "password123"), Map.class).getBody();
    }

    private ResponseEntity<Map> refresh(String token) {
        return post("/auth/refresh", token);
    }

    private ResponseEntity<Map> post(String path, String token) {
        return http.postForEntity(path, Map.of("refreshToken", token), Map.class);
    }

    private Document session(String refreshToken) {
        Document token = mongo.getCollection("refresh_tokens").find(new Document("_id", sha256(refreshToken))).first();
        return mongo.getCollection("sessions").find(new Document("_id", token.getString("sessionId"))).first();
    }

    private static String sessionOf(String accessToken) throws Exception {
        return SignedJWT.parse(accessToken).getJWTClaimsSet().getStringClaim("sid");
    }

    private static String sha256(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
