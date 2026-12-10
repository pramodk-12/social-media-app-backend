package com.pramod.common.pagination;

import java.util.List;
import java.util.function.Function;

/**
 * One page of a newest-first list. Pass nextCursor back as ?cursor= to get the next page;
 * it is null on the last page.
 */
public record CursorPage<T>(List<T> items, String nextCursor) {

    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 100;

    public <R> CursorPage<R> map(Function<? super T, ? extends R> mapper) {
        return new CursorPage<>(items.stream().<R>map(mapper).toList(), nextCursor);
    }
}
