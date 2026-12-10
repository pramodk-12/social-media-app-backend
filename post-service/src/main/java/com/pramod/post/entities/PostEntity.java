package com.pramod.post.entities;

import lombok.*;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Document(collection = "posts")
public class PostEntity {
    @Id
    private String id;
    private String userId;
    private String caption;
    private String location;
    private String imageUrl; // legacy: only set on posts created before imageKey existed
    private String imageKey; // storage key; the public URL is derived from it when read
    private String createdAt;
}

