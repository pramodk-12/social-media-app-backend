package com.pramod.post.services;

import com.pramod.common.pagination.TimeOrdered;
import com.pramod.post.entities.CommentEntity;
import com.pramod.post.entities.LikeEntity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.util.List;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * Removes a deleted post's likes and comments, a batch at a time.
 * <p>
 * Deleting them in the transaction that deletes the post would make that transaction as large as
 * the post is popular, and MongoDB caps a transaction's size and running time: a post with a
 * million likes could never be deleted. Instead the post and its post.deleted event commit alone,
 * and this runs when post-service reads that event back. Each batch is its own small write, and
 * running it again (a redelivered event) finds nothing left to delete.
 * <p>
 * A like or comment that commits just after the delete is removed by its own event instead
 * (see EngagementCounters).
 */
@Slf4j
@Service
public class EngagementCleanup {

    private final MongoOperations mongo;
    private final int batchSize;

    public EngagementCleanup(MongoOperations mongo, @Value("${engagement.cleanup.batch-size:1000}") int batchSize) {
        this.mongo = mongo;
        this.batchSize = batchSize;
    }

    public void removeEngagement(String postId) {
        long likes = removeInBatches(postId, LikeEntity.class);
        long comments = removeInBatches(postId, CommentEntity.class);
        log.info("Removed {} likes and {} comments of deleted post {}", likes, comments, postId);
    }

    private <T extends TimeOrdered> long removeInBatches(String postId, Class<T> type) {
        long removed = 0;
        while (true) {
            Query batch = Query.query(where("postId").is(postId)).limit(batchSize);
            batch.fields().include("_id");
            List<String> ids = mongo.find(batch, type).stream().map(TimeOrdered::getId).toList();
            if (ids.isEmpty()) {
                return removed;
            }
            removed += mongo.remove(Query.query(where("_id").in(ids)), type).getDeletedCount();
            if (ids.size() < batchSize) {
                return removed;
            }
        }
    }
}
