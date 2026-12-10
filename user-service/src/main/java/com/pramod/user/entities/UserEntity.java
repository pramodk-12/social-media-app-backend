package com.pramod.user.entities;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Document(collection = "users")
public class UserEntity {
    @Id
    private String id; // same id as in auth-service
    @Indexed(unique = true) // serves GET /api/users/username/{username}
    private String username;
    private String email;
    private String name;
    private String bio;
    private String profileImageUrl;
    private Instant accountCreatedAt;
    private String accountStatus;
}
