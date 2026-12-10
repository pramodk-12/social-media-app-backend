package com.pramod.user.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class UserDto {
    private String id; // auth-service user id; only used on create
    private String username;
    private String email;
    private String name;
    private String bio;
    private Instant accountCreatedAt;
}
