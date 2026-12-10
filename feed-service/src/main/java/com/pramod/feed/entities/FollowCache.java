package com.pramod.feed.entities;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.List;

/**
 * Local copy of each author's followers, built from follow events, so fan-out needs no call
 * to follow-service.
 * <p>
 * The unique index keeps one document per author. Without it, two first follows of the same
 * author processed at once could both create a document, and every later findByUserId would
 * fail with "non unique result". With it, the losing insert fails and the redelivered event
 * finds the winner's document.
 */
@Document(collection = "follow_cache")
@Data
public class FollowCache {

    @Id
    private String id;

    @Indexed(unique = true)
    private String userId;           // author
    private List<String> followers;  // list of followers
}
