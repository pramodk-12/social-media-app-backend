package com.pramod.common.pagination;

import org.bson.types.ObjectId;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import java.util.List;

/**
 * Newest-first keyset (cursor) pagination over MongoDB.
 * <p>
 * Offset pagination ({@code skip(page * size)}) makes the database walk past every skipped
 * document, so page 1000 costs a thousand times page 1. And when new posts arrive between
 * requests, everything shifts: items are repeated or silently skipped.
 * <p>
 * Keyset pagination instead asks for "items strictly older than the last one I saw":
 * <pre>
 *   createdAt &lt; c.createdAt  OR  (createdAt == c.createdAt AND _id &lt; c.id)
 * </pre>
 * With an index on {filter field, createdAt: -1, _id: -1}, Mongo jumps straight to that
 * position, so every page costs the same however deep it is, and concurrent inserts
 * can't shift it.
 * <p>
 * The query also carries the redundant bound {@code createdAt <= c.createdAt}. The planner
 * cannot derive index bounds from an $or nested in an $and, so without it the plan depends on
 * the data: measured on 1,000 posts, one page read 41 documents to return 21, because the scan
 * started at the user's newest post. With the bound, the scan starts at the cursor every time
 * and reads limit + 1 documents, plus any that share the cursor's millisecond. The trade-off: you can't jump to an arbitrary page number, which an
 * infinite-scrolling feed never needs.
 */
public final class KeysetPagination {

    private static final Sort NEWEST_FIRST = Sort.by(Sort.Direction.DESC, "createdAt", "id");

    private KeysetPagination() {
    }

    public static <T extends TimeOrdered> CursorPage<T> newestFirst(MongoOperations mongo,
                                                                    Class<T> type,
                                                                    Criteria filter,
                                                                    String cursor,
                                                                    int limit) {
        Criteria criteria = filter;
        if (cursor != null) {
            Cursor after = Cursor.decode(cursor);
            criteria = new Criteria().andOperator(filter,
                    Criteria.where("createdAt").lte(after.createdAt()),
                    new Criteria().orOperator(
                    Criteria.where("createdAt").lt(after.createdAt()),
                    Criteria.where("createdAt").is(after.createdAt()).and("id").lt(new ObjectId(after.id()))));
        }

        // Fetch one extra row: if it exists there is a next page, with no separate count query
        Query query = new Query(criteria).with(NEWEST_FIRST).limit(limit + 1);
        List<T> rows = mongo.find(query, type);

        if (rows.size() <= limit) {
            return new CursorPage<>(rows, null);
        }
        List<T> page = rows.subList(0, limit);
        return new CursorPage<>(List.copyOf(page), Cursor.of(page.get(limit - 1)).encode());
    }
}
