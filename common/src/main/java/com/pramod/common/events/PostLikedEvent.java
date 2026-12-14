package com.pramod.common.events;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Someone liked a post. On post.events under the post's id, so a later unlike always follows it. */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class PostLikedEvent implements DomainEvent {
    private String postId;
    private String userId;   // who liked
    private String authorId; // who owns the post
    private String likedAt;  // ISO-8601

    @Override
    public String eventType() {
        return "post.liked";
    }
}
