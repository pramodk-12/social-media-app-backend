package com.pramod.post.repositories;

import com.pramod.post.entities.OutboxEvent;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface OutboxRepository extends MongoRepository<OutboxEvent, String> {

    // Bounded and ordered: a backlog is drained in batches, oldest first
    List<OutboxEvent> findTop100ByStatusOrderByCreatedAtAsc(String status);

    // The backlog gauge; served by the status-first index
    long countByStatus(String status);
}
