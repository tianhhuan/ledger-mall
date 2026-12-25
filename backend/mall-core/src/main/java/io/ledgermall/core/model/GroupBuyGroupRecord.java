package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record GroupBuyGroupRecord(
        long id,
        String groupNo,
        long activityId,
        String activityTitle,
        long itemId,
        long merchantId,
        long skuId,
        long spuId,
        String spuTitle,
        String skuName,
        long groupPriceCents,
        long leaderMemberId,
        int requiredMembers,
        int joinedMembers,
        int paidMembers,
        GroupBuyGroupStatus status,
        Instant expiresAt,
        Instant succeededAt,
        Instant failedAt,
        String failureReason,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public GroupBuyGroupRecord {
        Objects.requireNonNull(groupNo, "groupNo");
        Objects.requireNonNull(activityTitle, "activityTitle");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
