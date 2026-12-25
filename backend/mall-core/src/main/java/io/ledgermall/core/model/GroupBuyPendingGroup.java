package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record GroupBuyPendingGroup(
        long groupId,
        String groupNo,
        long activityId,
        long itemId,
        long merchantId,
        long spuId,
        long skuId,
        String spuTitle,
        String skuName,
        Long salePriceCents,
        long groupPriceCents,
        int purchaseLimit,
        int remainingStock,
        int requiredMembers,
        int joinedMembers,
        int paidMembers,
        String leaderDisplayName,
        Instant expiresAt,
        Instant createdAt) {
    public GroupBuyPendingGroup {
        Objects.requireNonNull(groupNo, "groupNo");
        Objects.requireNonNull(leaderDisplayName, "leaderDisplayName");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
