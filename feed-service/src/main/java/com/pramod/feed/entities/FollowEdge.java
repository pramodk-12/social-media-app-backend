package com.pramod.feed.entities;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * One follow, from follow events: feed-service's own copy of the graph, so neither fan-out nor a feed
 * read calls follow-service.
 * <p>
 * Until Phase 8 this was one document per author holding every follower in an array. That breaks for
 * exactly the accounts that matter most: a document is capped at 16 MB, about 450,000 follower ids,
 * and long before that each new follow had $addToSet scan the whole array and rewrite the whole
 * document. A row per follow has no limit, and a follow writes one small row.
 * <ul>
 *   <li>{@code one_edge_per_pair}: a redelivered follow finds its row and adds nothing; with authorId
 *       first it also streams an author's followers for fan-out, and counts them up to the celebrity
 *       threshold.</li>
 *   <li>{@code by_follower}: who a user follows, to find the celebrities whose timelines their feed
 *       is merged with.</li>
 * </ul>
 */
@Document(collection = "follow_edges")
@CompoundIndexes({
        @CompoundIndex(name = "one_edge_per_pair", def = "{'authorId': 1, 'followerId': 1}", unique = true),
        @CompoundIndex(name = "by_follower", def = "{'followerId': 1, 'authorId': 1}")
})
@Data
public class FollowEdge {

    @Id
    private String id;

    private String authorId;    // followed
    private String followerId;
    private Instant createdAt;
}
