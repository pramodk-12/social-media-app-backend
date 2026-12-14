package com.pramod.feed.entities;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * An author whose posts are no longer fanned out (see Celebrities). Only celebrities have a row.
 * <p>
 * Promotion is one-way: an author who drops back under the threshold stays a celebrity. Demoting
 * would need their recent posts copied into every follower's feed, or those posts would vanish
 * from feeds; and an account hovering at the threshold would flip on every follow and unfollow.
 */
@Document(collection = "authors")
@Data
public class Author {

    @Id
    private String id;
    private boolean celebrity;
    private Instant celebritySince;
}
