package com.pramod.auth.entities;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
@Document(collection  = "auth-users")
public class AuthUserEntity {
        @Id
        private String id;

        // Unique indexes are the only uniqueness check that holds under concurrency:
        // two simultaneous registrations both pass an "exists?" query, but only one insert wins.
        // Values are stored lowercase, so "Alice" and "alice" collide too.
        @Indexed(unique = true)
        private String username;

        @Indexed(unique = true)
        private String email;

        private String passwordHash;
        private Instant accountCreatedAt;
        private String accountStatus;
}
