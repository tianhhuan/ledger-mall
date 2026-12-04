package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

/**
 * Aggregated shopping cart view for a member.
 */
public record CartView(long memberId, List<CartItem> items, long selectedSubtotalCents, int selectedTotalQty) {
    public CartView {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
    }
}
