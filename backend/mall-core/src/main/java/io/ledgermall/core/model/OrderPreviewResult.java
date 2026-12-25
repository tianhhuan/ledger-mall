package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

/**
 * Complete read-only checkout preview across L1 payment summary and split L2 merchant groups.
 */
public record OrderPreviewResult(String currency, long goodsAmountCents, long shippingAmountCents,
                                 long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                                 long payAmountCents, String couponNo, List<String> couponNos,
                                 long pointsUsed, long pointsDiscountCents,
                                 List<OrderPreviewGroup> groups,
                                 String fulfillmentType, PickupModels.StoreSnapshot pickupStore) {
    public OrderPreviewResult {
        Objects.requireNonNull(currency, "currency");
        couponNos = couponNos == null ? List.of() : List.copyOf(couponNos);
        groups = List.copyOf(Objects.requireNonNull(groups, "groups"));
        fulfillmentType = fulfillmentType == null || fulfillmentType.isBlank() ? "DELIVERY" : fulfillmentType;
    }

    public OrderPreviewResult(String currency, long goodsAmountCents, long shippingAmountCents,
                              long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                              long payAmountCents, String couponNo, List<OrderPreviewGroup> groups) {
        this(currency, goodsAmountCents, shippingAmountCents, totalDiscountCents, platformDiscountCents,
                merchantDiscountCents, payAmountCents, couponNo,
                couponNo == null ? List.of() : List.of(couponNo), 0L, 0L, groups, "DELIVERY", null);
    }

    public OrderPreviewResult(String currency, long goodsAmountCents, long shippingAmountCents,
                              long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                              long payAmountCents, String couponNo, List<String> couponNos,
                              long pointsUsed, long pointsDiscountCents, List<OrderPreviewGroup> groups) {
        this(currency, goodsAmountCents, shippingAmountCents, totalDiscountCents, platformDiscountCents,
                merchantDiscountCents, payAmountCents, couponNo, couponNos,
                pointsUsed, pointsDiscountCents, groups, "DELIVERY", null);
    }
}
