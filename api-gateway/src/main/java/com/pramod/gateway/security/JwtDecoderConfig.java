package com.pramod.gateway.security;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;

/**
 * What makes a token valid at the gateway:
 * <ul>
 *   <li>signed with RS256 by a key auth-service publishes. The algorithm is fixed here, never read
 *       from the token: a verifier that trusts the token's own "alg" header can be handed "none", or
 *       HS256 with the public key used as the HMAC secret, and accept a forgery;</li>
 *   <li>not expired (60 s of clock skew allowed), issued by auth-service, meant for this API (aud),
 *       and naming a user (sub).</li>
 * </ul>
 */
@Configuration
@EnableConfigurationProperties(JwtProperties.class)
public class JwtDecoderConfig {

    @Bean(initMethod = "start", destroyMethod = "stop")
    JwksKeySource jwksKeySource(WebClient.Builder webClient, JwtProperties properties, MeterRegistry meterRegistry) {
        return new JwksKeySource(webClient, properties, meterRegistry);
    }

    @Bean
    ReactiveJwtDecoder jwtDecoder(JwksKeySource keys, JwtProperties properties) {
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withJwkSource(keys)
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(properties.issuer()),
                new JwtClaimValidator<List<String>>(JwtClaimNames.AUD,
                        aud -> aud != null && aud.contains(properties.audience())),
                new JwtClaimValidator<String>(JwtClaimNames.SUB, sub -> sub != null && !sub.isBlank())));
        return decoder;
    }
}
