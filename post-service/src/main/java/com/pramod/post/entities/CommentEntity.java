package com.pramod.post.entities;

import com.pramod.common.pagination.TimeOrdered;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * A comment on a post. Unlike a like it has no natural key: the same person may post the same
 * words twice on purpose. Client retries are told apart by {@link CommentRequest} instead.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Document(collection = "comments")
@CompoundIndex(name = "post_newest_first", def = "{'postId': 1, 'createdAt': -1, '_id': -1}")
public class CommentEntity implements TimeOrdered {

    @Id
    private String id;
    private String postId;
    private String userId;
    private String text;
    private Instant createdAt;
}
