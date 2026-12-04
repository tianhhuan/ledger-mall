package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

/**
 * Immutable paged query result.
 */
public record PageResult<T>(List<T> items, long total, int page, int pageSize) {
    public PageResult {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        if (total < 0) throw new IllegalArgumentException("total must be >= 0");
        if (page < 1) throw new IllegalArgumentException("page must be >= 1");
        if (pageSize < 1) throw new IllegalArgumentException("pageSize must be >= 1");
    }
}
