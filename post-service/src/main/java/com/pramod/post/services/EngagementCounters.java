package com.pramod.post.services;

import com.pramod.common.consumer.AppliedEvents;
import com.pramod.common.events.CommentCreatedEvent;
import com.pramod.common.events.CommentDeletedEvent;
import com.pramod.common.events.PostLikedEvent;
import com.pramod.common.events.PostUnlikedEvent;
import com.pramod.post.entities.CommentEntity;
import com.pramod.post.entities.LikeEntity;
import com.pramod.post.entities.PostEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Keeps likeCount and commentCount in step with the engagement events.
 * <p>
 * All events about one post share its key, so they sit on one partition, and one consumer thread
 * applies them one after another: the post's document has a single writer, however many people
 * like it at once. Each $inc commits together with the event's id ({@link AppliedEvents}), so a
 * redelivered event is not counted twice.
 * <p>
 * A like or comment can commit just after its post was deleted, having read the post just before.
 * Its event then finds no post to count on, and removes the orphan itself.
 */
@Service
@RequiredArgsConstructor
public class EngagementCounters {

    private final MongoOperations mongo;
    private final AppliedEvents appliedEvents;

    /** @return false if the event was applied before */
    public boolean likeAdded(PostLikedEvent event, String eventId) {
        return appliedEvents.applyOnce(eventId, () -> {
            if (!change(event.getPostId(), "likeCount", 1)) {
                mongo.remove(query(where("postId").is(event.getPostId()).and("userId").is(event.getUserId())),
                        LikeEntity.class);
            }
        });
    }

    public boolean likeRemoved(PostUnlikedEvent event, String eventId) {
        return appliedEvents.applyOnce(eventId, () -> change(event.getPostId(), "likeCount", -1));
    }

    public boolean commentAdded(CommentCreatedEvent event, String eventId) {
        return appliedEvents.applyOnce(eventId, () -> {
            if (!change(event.getPostId(), "commentCount", 1)) {
                mongo.remove(query(where("_id").is(event.getCommentId())), CommentEntity.class);
            }
        });
    }

    public boolean commentRemoved(CommentDeletedEvent event, String eventId) {
        return appliedEvents.applyOnce(eventId, () -> change(event.getPostId(), "commentCount", -1));
    }

    /** @return false if the post no longer exists */
    private boolean change(String postId, String counter, int by) {
        return mongo.updateFirst(query(where("_id").is(postId)), new Update().inc(counter, by), PostEntity.class)
                .getMatchedCount() > 0;
    }
}
