package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * L3 immutable order item snapshot.
 */
public record OrderItem(long id, String tenantId, long orderId, String orderNo, String payOrderNo,
                        long merchantId, long spuId, long skuId, String spuTitle, String skuName,
                        Map<String, Object> specSnapshot, ItemType itemType, String warehouseCode,
                        long unitPriceCents, int quantity, long lineSubtotalCents,
                        long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                        long payableAmountCents, int refundedQty, long refundedAmountCents, Instant createdAt) {
    public OrderItem {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(orderNo, "orderNo");
        Objects.requireNonNull(payOrderNo, "payOrderNo");
        Objects.requireNonNull(spuTitle, "spuTitle");
        Objects.requireNonNull(skuName, "skuName");
        specSnapshot = specSnapshot == null ? Map.of() : Map.copyOf(specSnapshot);
        Objects.requireNonNull(itemType, "itemType");
        Objects.requireNonNull(warehouseCode, "warehouseCode");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
