package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

/**
 * Aggregate L2 order with its L3 items and promo allocation audit rows.
 */
public record OrderDetail(MallOrder order, List<OrderItem> items, List<OrderPromoAllocation> promoAllocations) {
    public OrderDetail {
        Objects.requireNonNull(order, "order");
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        promoAllocations = List.copyOf(Objects.requireNonNull(promoAllocations, "promoAllocations"));
    }
}
