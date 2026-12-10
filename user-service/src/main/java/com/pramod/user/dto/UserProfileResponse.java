package com.pramod.user.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.pramod.user.entities.UserEntity;

import java.time.Instant;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record UserProfileResponse(
        String id,
        String username,
        String name,
        String bio,
        String profileImageUrl,
        Instant accountCreatedAt,
        String email // only in the owner's view
) {

    /** What anyone may see. */
    public static UserProfileResponse publicView(UserEntity user) {
        return new UserProfileResponse(user.getId(), user.getUsername(), user.getName(), user.getBio(),
                user.getProfileImageUrl(), user.getAccountCreatedAt(), null);
    }

    /** What the profile's owner sees. */
    public static UserProfileResponse ownerView(UserEntity user) {
        return new UserProfileResponse(user.getId(), user.getUsername(), user.getName(), user.getBio(),
                user.getProfileImageUrl(), user.getAccountCreatedAt(), user.getEmail());
    }
}
