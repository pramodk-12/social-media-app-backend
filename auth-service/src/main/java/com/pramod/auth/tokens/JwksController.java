package com.pramod.auth.tokens;

import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Map;

/**
 * The public keys that verify access tokens, as a JWK set (RFC 7517), at the path OpenID Connect
 * made conventional. Public on purpose: a public key lets you check a signature, not make one.
 */
@RestController
@RequiredArgsConstructor
public class JwksController {

    public static final String PATH = "/.well-known/jwks.json";

    private final SigningKeys keys;

    @Operation(summary = "Public keys that verify access tokens (JWK set)")
    @GetMapping(value = PATH, produces = "application/jwk-set+json")
    public ResponseEntity<Map<String, Object>> jwks() {
        return ResponseEntity.ok()
                // Matches the gateway's refresh interval: a cache in between holds it no longer than it would
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic())
                .body(keys.publicKeys().toJSONObject(true));
    }
}
