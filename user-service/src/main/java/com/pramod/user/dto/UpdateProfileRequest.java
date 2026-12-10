package com.pramod.user.dto;

import jakarta.validation.constraints.Size;

/**
 * Partial update of the caller's own profile: a null field is left unchanged.
 * Username and email are owned by auth-service and can't be changed here.
 */
public record UpdateProfileRequest(
        @Size(max = 50) String name,
        @Size(max = 160) String bio
) {
}
