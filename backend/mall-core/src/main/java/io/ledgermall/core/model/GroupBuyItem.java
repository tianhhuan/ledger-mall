package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record GroupBuyItem(
        long id,
        String tenantId,
        long activityId,
        long merchantId,
        long spuId,
        long skuId,
        String spuTitle,
        String skuName,
        Long salePriceCents,
        long groupPriceCents,
        int groupSize,
        int totalStock,
        int remainingStock,
        int purchaseLimit,
        int groupValidMinutes,
        int sortOrder,
        GroupBuyItemStatus status,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public GroupBuyItem {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
