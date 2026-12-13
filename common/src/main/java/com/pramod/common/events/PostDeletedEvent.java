package com.pramod.common.events;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class PostDeletedEvent implements DomainEvent {
    private String postId;
    private String userId;
    private String deletedAt; // ISO-8601, like every timestamp in an event

    @Override
    public String eventType() {
        return "post.deleted";
    }
}
