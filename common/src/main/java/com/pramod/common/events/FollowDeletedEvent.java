package com.pramod.common.events;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class FollowDeletedEvent implements DomainEvent {
    private String followerId;
    private String followingId;

    @Override
    public String eventType() {
        return "follow.deleted";
    }
}
