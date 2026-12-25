package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record GroupBuyGroup(
        long id,
        String tenantId,
        String groupNo,
        long activityId,
        long itemId,
        long merchantId,
        long skuId,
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
    public GroupBuyGroup {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(groupNo, "groupNo");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
