package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

/**
 * Public storefront SPU review page with rating summary.
 */
public record StoreReviewPage(
        ReviewSummary summary,
        List<ProductReview> items,
        long total,
        int page,
        int pageSize) {
    public StoreReviewPage {
        Objects.requireNonNull(summary, "summary");
        items = items == null ? List.of() : List.copyOf(items);
    }
}
