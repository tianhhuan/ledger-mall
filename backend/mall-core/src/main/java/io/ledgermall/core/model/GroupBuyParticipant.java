package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record GroupBuyParticipant(
        long id,
        String tenantId,
        long groupId,
        String groupNo,
        long activityId,
        long itemId,
        long memberId,
        String payOrderNo,
        int quantity,
        long unitPriceCents,
        boolean leader,
        GroupBuyParticipantStatus status,
        Instant paidAt,
        Instant releasedAt,
        String releaseReason,
        String afterSaleNo,
        Instant refundedAt,
        String refundFailureReason,
        Instant createdAt,
        Instant updatedAt) {
    public GroupBuyParticipant {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(groupNo, "groupNo");
        Objects.requireNonNull(payOrderNo, "payOrderNo");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
