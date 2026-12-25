package io.ledgermall.core.model;

import java.util.Objects;

public record GroupBuyCheckoutPlan(GroupBuyActivity activity, GroupBuyItem item,
                                   Long existingGroupId, int quantity, long unitPriceCents) {
    public GroupBuyCheckoutPlan {
        Objects.requireNonNull(activity, "activity");
        Objects.requireNonNull(item, "item");
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive");
        }
    }
}
