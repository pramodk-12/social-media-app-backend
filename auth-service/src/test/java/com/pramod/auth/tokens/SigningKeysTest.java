package com.pramod.auth.tokens;

import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SigningKeysTest {

    private static final KeyPair KEY = keyPair(2048);

    @Test
    void theKeyId_isTheKeysThumbprint_soEveryReplicaAgreesOnItWithoutConfiguration() throws Exception {
        SigningKeys one = new SigningKeys(properties(privateKey(KEY), List.of()));
        SigningKeys two = new SigningKeys(properties(privateKey(KEY), List.of()));

        assertThat(one.signingKey().getKeyID())
                .isEqualTo(two.signingKey().getKeyID())
                .isEqualTo(one.signingKey().computeThumbprint().toString());
    }

    @Test
    void thePublishedSet_holdsPublicKeysOnly() {
        SigningKeys keys = new SigningKeys(properties(privateKey(KEY), List.of()));

        assertThat(keys.publicKeys().getKeys()).hasSize(1).allMatch(k -> !k.isPrivate());
        assertThat(keys.publicKeys().toString()).doesNotContain("\"d\"", "\"p\"", "\"q\"");
    }

    @Test
    void aPublishedKey_isServedBesideTheSigningKey_once() {
        KeyPair next = keyPair(2048);
        SigningKeys keys = new SigningKeys(properties(privateKey(KEY),
                List.of(publicKey(next), publicKey(next), publicKey(KEY))));

        List<String> ids = keys.publicKeys().getKeys().stream().map(JWK::getKeyID).toList();
        assertThat(ids).hasSize(2).first().isEqualTo(keys.signingKey().getKeyID());
    }

    @Test
    void weakKeys_andAMissingKey_stopStartUp() {
        assertThatThrownBy(() -> new SigningKeys(properties(privateKey(keyPair(1024)), List.of())))
                .hasMessageContaining("at least 2048 bits");
        assertThatThrownBy(() -> new SigningKeys(properties(null, List.of())))
                .hasMessageContaining("JWT_PRIVATE_KEY");
        assertThatThrownBy(() -> new SigningKeys(properties("bm90IGEga2V5", List.of())))
                .hasMessageContaining("PKCS#8");
    }

    @Test
    void anIssuedToken_verifiesWithThePublishedKey_andCarriesTheClaimsTheGatewayChecks() throws Exception {
        TokenProperties properties = properties(privateKey(KEY), List.of());
        SigningKeys keys = new SigningKeys(properties);
        String token = new AccessTokenIssuer(properties, keys).issue("user-1", "alice", "session-1");

        SignedJWT jwt = SignedJWT.parse(token);
        RSAKey published = (RSAKey) keys.publicKeys().getKeyByKeyId(jwt.getHeader().getKeyID());
        assertThat(jwt.getHeader().getAlgorithm().getName()).isEqualTo("RS256");
        assertThat(jwt.verify(new RSASSAVerifier(published))).isTrue();

        var claims = jwt.getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo("user-1");
        assertThat(claims.getStringClaim("preferred_username")).isEqualTo("alice");
        assertThat(claims.getStringClaim("sid")).isEqualTo("session-1");
        assertThat(claims.getIssuer()).isEqualTo("social-media-auth");
        assertThat(claims.getAudience()).containsExactly("social-media-api");
        assertThat(claims.getJWTID()).isNotBlank();
        assertThat(Duration.between(Instant.now(), claims.getExpirationTime().toInstant()))
                .isBetween(Duration.ofMinutes(14), Duration.ofMinutes(15));
    }

    @Test
    void ephemeralKey_isOnlyUsedWhenAskedFor() {
        TokenProperties ephemeral = new TokenProperties("social-media-auth", "social-media-api", Duration.ofMinutes(15),
                Duration.ofDays(30), Duration.ofDays(90), null, List.of(), true);

        assertThat(new SigningKeys(ephemeral).publicKeys().getKeys()).hasSize(1);
    }

    private static TokenProperties properties(String signingKey, List<String> published) {
        return new TokenProperties("social-media-auth", "social-media-api", Duration.ofMinutes(15),
                Duration.ofDays(30), Duration.ofDays(90), signingKey, published, false);
    }

    private static KeyPair keyPair(int bits) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(bits);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String privateKey(KeyPair pair) {
        return Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
    }

    private static String publicKey(KeyPair pair) {
        return Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
    }
}
