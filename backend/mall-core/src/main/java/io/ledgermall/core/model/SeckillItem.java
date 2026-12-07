package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record SeckillItem(
        long id,
        String tenantId,
        long activityId,
        long merchantId,
        long spuId,
        long skuId,
        String spuTitle,
        String skuName,
        Long salePriceCents,
        long seckillPriceCents,
        int totalStock,
        int remainingStock,
        int onceLimit,
        int userTotalLimit,
        int sortOrder,
        SeckillItemStatus status,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public SeckillItem {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
