package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable cart line enriched with current SKU/SPU/inventory status.
 */
public record CartItem(long id, String tenantId, long memberId, long merchantId, long spuId, long skuId,
                       String spuTitle, String skuName, Map<String, Object> spec, long unitPriceCents,
                       int quantity, boolean selected, long availableQty, boolean available,
                       long version, Instant createdAt, Instant updatedAt) {
    public CartItem {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(spuTitle, "spuTitle");
        Objects.requireNonNull(skuName, "skuName");
        spec = spec == null ? Map.of() : Map.copyOf(spec);
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
