package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

/**
 * Merchant-grouped preview representing an L2 order to be created on checkout.
 */
public record OrderPreviewGroup(long merchantId, long goodsAmountCents, long shippingAmountCents,
                                long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                                long payableAmountCents, List<OrderPreviewLine> lines) {
    public OrderPreviewGroup {
        lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
    }
}
