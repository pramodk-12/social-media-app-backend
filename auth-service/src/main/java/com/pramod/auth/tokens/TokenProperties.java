package com.pramod.auth.tokens;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.List;

/**
 * How auth-service signs access tokens and how long sessions last (security.tokens.*).
 *
 * @param issuer          the iss claim; the gateway accepts no other
 * @param audience        the aud claim: the API these tokens are for
 * @param accessTokenTtl  lifetime of an access token. Short, because one cannot be taken back: logout
 *                        and a disabled account only stop the refresh, so a stolen access token works
 *                        until it expires
 * @param refreshTokenTtl lifetime of a refresh token. Each refresh replaces it with a new one that
 *                        gets the full lifetime again, so a session in use stays alive
 * @param sessionMaxAge   the most a session can last however often it is refreshed: then the user
 *                        logs in again
 * @param signingKey      the RSA private key that signs access tokens: PKCS#8 DER, Base64 (see
 *                        .env.example). Never leaves this service
 * @param publishedKeys   extra RSA public keys (X.509 DER, Base64) to publish in the JWK set without
 *                        signing with them: the next key, published ahead of the switch, or the last
 *                        one, kept until the tokens it signed have expired
 * @param ephemeralKey    no signingKey: make a new key at start-up. Only for tests and a quick local
 *                        run: every restart invalidates every access token, and two replicas would
 *                        each sign with their own key
 */
@ConfigurationProperties("security.tokens")
public record TokenProperties(
        @DefaultValue("social-media-auth") String issuer,
        @DefaultValue("social-media-api") String audience,
        @DefaultValue("15m") Duration accessTokenTtl,
        @DefaultValue("30d") Duration refreshTokenTtl,
        @DefaultValue("90d") Duration sessionMaxAge,
        String signingKey,
        @DefaultValue List<String> publishedKeys,
        @DefaultValue("false") boolean ephemeralKey
) {
}
