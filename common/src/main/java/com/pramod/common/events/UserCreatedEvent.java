package com.pramod.common.events;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class UserCreatedEvent implements DomainEvent {
    private String userId;
    private String username;
    private String email;
    private String createdAt;

    @Override
    public String eventType() {
        return "user.created";
    }
}
