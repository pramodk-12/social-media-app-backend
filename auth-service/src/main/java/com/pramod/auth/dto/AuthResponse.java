package com.pramod.auth.dto;

/**
 * Returned by login and refresh.
 *
 * @param accessToken             send as "Authorization: Bearer ..." on every API call
 * @param expiresInSeconds        the access token's lifetime
 * @param refreshToken            exchange at /auth/refresh for a new pair, once; keep it secret
 * @param refreshExpiresInSeconds the refresh token's lifetime
 */
public record AuthResponse(
        String accessToken,
        String tokenType,
        long expiresInSeconds,
        String refreshToken,
        long refreshExpiresInSeconds
) {
}
