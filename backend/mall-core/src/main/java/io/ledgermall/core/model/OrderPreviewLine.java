package io.ledgermall.core.model;

import java.util.Map;
import java.util.Objects;

/**
 * Line-level pricing preview before order placement.
 */
public record OrderPreviewLine(long skuId, long spuId, long merchantId, String spuTitle, String skuName,
                               Map<String, Object> spec, ItemType itemType, String warehouseCode,
                               long unitPriceCents, int quantity, long lineSubtotalCents,
                               long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                               long payableAmountCents) {
    public OrderPreviewLine {
        Objects.requireNonNull(spuTitle, "spuTitle");
        Objects.requireNonNull(skuName, "skuName");
        spec = spec == null ? Map.of() : Map.copyOf(spec);
        Objects.requireNonNull(itemType, "itemType");
        Objects.requireNonNull(warehouseCode, "warehouseCode");
    }
}
