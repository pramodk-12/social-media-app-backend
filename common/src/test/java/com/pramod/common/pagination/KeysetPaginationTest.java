package com.pramod.common.pagination;

import com.pramod.common.exception.BadRequestException;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class KeysetPaginationTest {

    record Item(String id, Instant createdAt) implements TimeOrdered {
        @Override
        public String getId() {
            return id;
        }

        @Override
        public Instant getCreatedAt() {
            return createdAt;
        }
    }

    private final MongoOperations mongo = mock(MongoOperations.class);

    private static List<Item> items(int count) {
        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        return IntStream.range(0, count)
                .mapToObj(i -> new Item(new ObjectId().toHexString(), start.minusSeconds(i)))
                .toList();
    }

    private Query capturedQuery() {
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(Item.class));
        return query.getValue();
    }

    @Test
    void cursor_roundTrips() {
        Cursor cursor = new Cursor(Instant.parse("2026-01-01T10:15:30.123Z"), new ObjectId().toHexString());

        assertEquals(cursor, Cursor.decode(cursor.encode()));
    }

    @Test
    void tamperedCursor_isA400() {
        assertThrows(BadRequestException.class, () -> Cursor.decode("not-a-cursor"));
        assertThrows(BadRequestException.class, () -> Cursor.decode(
                new Cursor(Instant.now(), "not-an-object-id").encode()));
    }

    @Test
    void fullPage_fetchesOneExtraRow_andReturnsCursorOfLastItem() {
        List<Item> rows = items(3); // limit 2 + the probe row
        when(mongo.find(any(Query.class), eq(Item.class))).thenReturn(rows);

        CursorPage<Item> page = KeysetPagination.newestFirst(mongo, Item.class, Criteria.where("userId").is("u1"), null, 2);

        assertEquals(rows.subList(0, 2), page.items());
        assertEquals(Cursor.of(rows.get(1)), Cursor.decode(page.nextCursor()));
        Query query = capturedQuery();
        assertEquals(3, query.getLimit());
        assertEquals(new Document("createdAt", -1).append("id", -1), query.getSortObject());
    }

    @Test
    void lastPage_hasNoNextCursor() {
        when(mongo.find(any(Query.class), eq(Item.class))).thenReturn(items(2));

        CursorPage<Item> page = KeysetPagination.newestFirst(mongo, Item.class, Criteria.where("userId").is("u1"), null, 2);

        assertEquals(2, page.items().size());
        assertNull(page.nextCursor());
    }

    @Test
    void withCursor_filtersStrictlyAfterIt_breakingTiesOnId() {
        when(mongo.find(any(Query.class), eq(Item.class))).thenReturn(List.of());
        Cursor cursor = new Cursor(Instant.parse("2026-01-01T00:00:00Z"), new ObjectId().toHexString());

        KeysetPagination.newestFirst(mongo, Item.class, Criteria.where("userId").is("u1"), cursor.encode(), 2);

        // Unmapped query (MongoTemplate converts Instant to a BSON date later), so inspect it as text
        String filter = capturedQuery().getQueryObject().toString();
        assertTrue(filter.contains("userId=u1"), filter);
        assertTrue(filter.contains("$or"), filter);
        // the redundant range that gives the index scan a tight starting bound
        assertTrue(filter.contains("createdAt=Document{{$lte=" + cursor.createdAt()), filter);
        assertTrue(filter.contains("createdAt=Document{{$lt=" + cursor.createdAt()), filter);
        assertTrue(filter.contains("id=Document{{$lt=" + cursor.id()), filter);
    }
}
