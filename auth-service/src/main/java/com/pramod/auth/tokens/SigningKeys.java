package com.pramod.auth.tokens;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The key that signs access tokens, and the public keys anyone may verify them with.
 * <p>
 * The private key stays in this service. What it publishes (the JWK set) holds public keys only, so
 * the gateway, or any other service, can check a token without being able to make one. With the
 * shared HMAC secret this replaces, every service that could check a token could also forge one.
 * <p>
 * Each key's id ({@code kid}) is its RFC 7638 thumbprint: a hash of the public key itself, so it needs
 * no configuration, is the same on every replica, and changes when the key does. Tokens carry it in
 * their header, which lets a verifier pick the right key while two are in use during a rotation.
 */
@Slf4j
@Component
@EnableConfigurationProperties(TokenProperties.class)
public class SigningKeys {

    /** Below this an RSA key can be factored with enough money; NIST has disallowed it since 2013. */
    static final int MIN_KEY_BITS = 2048;

    private final RSAKey signingKey;
    private final JWKSet publicKeys;

    public SigningKeys(TokenProperties properties) {
        this.signingKey = loadSigningKey(properties);

        // Keyed by kid: a published key that is also the signing key appears once
        Map<String, JWK> published = new LinkedHashMap<>();
        published.put(signingKey.getKeyID(), signingKey.toPublicJWK());
        for (String encoded : properties.publishedKeys()) {
            if (StringUtils.hasText(encoded)) {
                RSAKey key = withThumbprintId(new RSAKey.Builder(publicKey(encoded)));
                published.putIfAbsent(key.getKeyID(), key);
            }
        }
        this.publicKeys = new JWKSet(new ArrayList<>(published.values()));
        log.info("Signing access tokens with key {}; publishing {} key(s): {}",
                signingKey.getKeyID(), published.size(), published.keySet());
    }

    /** The private key, with its kid: for the token encoder only. */
    RSAKey signingKey() {
        return signingKey;
    }

    /** Public keys only: safe to serve to anyone. */
    public JWKSet publicKeys() {
        return publicKeys;
    }

    private static RSAKey loadSigningKey(TokenProperties properties) {
        RSAPrivateCrtKey privateKey;
        if (StringUtils.hasText(properties.signingKey())) {
            privateKey = privateKey(properties.signingKey());
        } else if (properties.ephemeralKey()) {
            privateKey = generate();
            log.warn("No signing key configured: signing with a key made at start-up. Access tokens will not "
                    + "survive a restart, and replicas will not accept each other's. Set JWT_PRIVATE_KEY");
        } else {
            throw new IllegalStateException("No signing key: set JWT_PRIVATE_KEY (see .env.example), "
                    + "or security.tokens.ephemeral-key=true for a throwaway one");
        }
        // The public half is in the private key: an RSA CRT private key carries the modulus and exponent
        RSAPublicKey publicKey = publicKeyOf(privateKey);
        return withThumbprintId(new RSAKey.Builder(publicKey).privateKey(privateKey));
    }

    private static RSAKey withThumbprintId(RSAKey.Builder builder) {
        RSAKey key = builder.keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256).build();
        if (key.size() < MIN_KEY_BITS) {
            throw new IllegalStateException("RSA keys must be at least " + MIN_KEY_BITS + " bits, got " + key.size());
        }
        try {
            return new RSAKey.Builder(key).keyID(key.computeThumbprint().toString()).build();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static RSAPrivateCrtKey privateKey(String base64) {
        try {
            return (RSAPrivateCrtKey) KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(decode(base64)));
        } catch (GeneralSecurityException | ClassCastException e) {
            throw new IllegalStateException("JWT_PRIVATE_KEY is not a Base64 PKCS#8 RSA private key", e);
        }
    }

    private static RSAPublicKey publicKey(String base64) {
        try {
            return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(decode(base64)));
        } catch (GeneralSecurityException | ClassCastException e) {
            throw new IllegalStateException("A published key is not a Base64 X.509 RSA public key", e);
        }
    }

    private static RSAPublicKey publicKeyOf(RSAPrivateCrtKey privateKey) {
        try {
            return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(
                    new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent()));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static RSAPrivateCrtKey generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(MIN_KEY_BITS);
            return (RSAPrivateCrtKey) generator.generateKeyPair().getPrivate();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // Tolerates line breaks and spaces, as left by `base64` without -w0 or by pasting a PEM body
    private static byte[] decode(String base64) {
        return Base64.getMimeDecoder().decode(base64.trim());
    }
}
