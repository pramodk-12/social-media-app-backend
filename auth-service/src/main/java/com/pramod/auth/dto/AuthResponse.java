package com.pramod.auth.dto;

public record AuthResponse(
        String token,
        String tokenType,
        long expiresInSeconds
) {
}
