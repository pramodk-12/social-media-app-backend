package com.pramod.common.events;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A like was taken back. Published only when a like actually existed. */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class PostUnlikedEvent implements DomainEvent {
    private String postId;
    private String userId;   // who had liked
    private String authorId; // who owns the post

    @Override
    public String eventType() {
        return "post.unliked";
    }
}
