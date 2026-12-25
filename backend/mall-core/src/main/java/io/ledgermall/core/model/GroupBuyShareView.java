package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Public share-safe group-buy projection: never exposes member IDs, pay order numbers,
 * receiver contact details, mobile numbers or raw member nicknames.
 */
public record GroupBuyShareView(
        long groupId,
        String groupNo,
        long activityId,
        String activityTitle,
        long itemId,
        long merchantId,
        long spuId,
        long skuId,
        String spuTitle,
        String skuName,
        Long salePriceCents,
        long groupPriceCents,
        int groupSize,
        int purchaseLimit,
        int requiredMembers,
        int joinedMembers,
        int paidMembers,
        GroupBuyGroupStatus status,
        Instant expiresAt,
        Instant succeededAt,
        Instant failedAt,
        String failureReason,
        String leaderDisplayName,
        Instant createdAt,
        Instant serverTime) {
    public GroupBuyShareView {
        Objects.requireNonNull(groupNo, "groupNo");
        Objects.requireNonNull(activityTitle, "activityTitle");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(leaderDisplayName, "leaderDisplayName");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(serverTime, "serverTime");
    }
}
