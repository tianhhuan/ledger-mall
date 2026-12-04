package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

/**
 * Complete read-only checkout preview across L1 payment summary and split L2 merchant groups.
 */
public record OrderPreviewResult(String currency, long goodsAmountCents, long shippingAmountCents,
                                 long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                                 long payAmountCents, String couponNo, List<OrderPreviewGroup> groups) {
    public OrderPreviewResult {
        Objects.requireNonNull(currency, "currency");
        groups = List.copyOf(Objects.requireNonNull(groups, "groups"));
    }
}
