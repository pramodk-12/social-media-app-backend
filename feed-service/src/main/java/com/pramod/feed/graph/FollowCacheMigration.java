package com.pramod.feed.graph;

import com.pramod.common.time.Timestamps;
import com.pramod.feed.entities.FollowEdge;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.data.mongodb.core.BulkOperations;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.util.List;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * One-time move from follow_cache (one document per author, followers in an array) to follow_edges
 * (one row per follow), run at start-up.
 * <p>
 * Runs while beans are being created, before the Kafka listeners start (they start once the context
 * is ready). Otherwise an unfollow applied first could be undone by the migration copying the old
 * array. Safe to run again after a crash: each edge is an upsert, and the old collection is dropped
 * only after every edge is written.
 */
@Slf4j
@Component
public class FollowCacheMigration {

    static final String LEGACY = "follow_cache";

    private final MongoOperations mongo;

    public FollowCacheMigration(MongoOperations mongo) {
        this.mongo = mongo;
    }

    @PostConstruct
    public void migrate() {
        if (!mongo.collectionExists(LEGACY)) {
            return;
        }
        long edges = 0;
        for (Document author : mongo.getCollection(LEGACY).find()) {
            String authorId = author.getString("userId");
            List<String> followers = author.getList("followers", String.class, List.of());
            if (authorId == null || followers.isEmpty()) {
                continue;
            }
            BulkOperations bulk = mongo.bulkOps(BulkOperations.BulkMode.UNORDERED, FollowEdge.class);
            for (String followerId : followers) {
                bulk.upsert(query(where("authorId").is(authorId).and("followerId").is(followerId)),
                        new Update().setOnInsert("createdAt", Timestamps.now()));
            }
            bulk.execute();
            edges += followers.size();
        }
        mongo.dropCollection(LEGACY);
        log.info("Moved {} follows from {} to follow_edges", edges, LEGACY);
    }
}
