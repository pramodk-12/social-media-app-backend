package com.pramod.common.pagination;

import java.time.Instant;

/**
 * A document listed newest first. (createdAt, id) is its sort key: createdAt alone isn't
 * unique, so the id breaks ties and gives every document a distinct position.
 */
public interface TimeOrdered {

    String getId();

    Instant getCreatedAt();
}
