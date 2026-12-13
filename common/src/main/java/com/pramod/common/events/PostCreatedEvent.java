package com.pramod.common.events;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class PostCreatedEvent implements DomainEvent {
    private String postId;
    private String userId;
    private String caption;
    private String createdAt;

    @Override
    public String eventType() {
        return "post.created";
    }
}
