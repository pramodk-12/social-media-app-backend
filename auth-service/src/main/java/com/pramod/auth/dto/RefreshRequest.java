package com.pramod.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Body of /auth/refresh and /auth/logout. */
public record RefreshRequest(
        // Tokens are 43 characters; the cap keeps a huge body from being hashed
        @NotBlank @Size(max = 128) String refreshToken
) {
}
