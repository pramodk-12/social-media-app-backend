package com.pramod.common.events;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A comment was removed, by the person who wrote it or by the post's owner. */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class CommentDeletedEvent implements DomainEvent {
    private String commentId;
    private String postId;
    private String userId;   // who wrote the comment
    private String authorId; // who owns the post

    @Override
    public String eventType() {
        return "comment.deleted";
    }
}
