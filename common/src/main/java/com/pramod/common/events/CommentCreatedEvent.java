package com.pramod.common.events;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * A comment was added to a post. Carries ids, not the text: consumers that need the words read
 * them from post-service, so a comment deleted or edited later is not kept alive in the topic.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class CommentCreatedEvent implements DomainEvent {
    private String commentId;
    private String postId;
    private String userId;   // who commented
    private String authorId; // who owns the post
    private String createdAt; // ISO-8601

    @Override
    public String eventType() {
        return "comment.created";
    }
}
