package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record GroupBuyMineItem(
        long participantId,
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
        int quantity,
        long unitPriceCents,
        boolean leader,
        GroupBuyParticipantStatus participantStatus,
        GroupBuyGroupStatus groupStatus,
        int requiredMembers,
        int joinedMembers,
        int paidMembers,
        Instant expiresAt,
        Instant succeededAt,
        Instant failedAt,
        String failureReason,
        String payOrderNo,
        String orderNo,
        String orderStatus,
        Instant paidAt,
        Instant releasedAt,
        String releaseReason,
        String afterSaleNo,
        Instant refundedAt,
        String refundFailureReason,
        String afterSaleStatus,
        String refundStatusDetail,
        Long refundBuyerCents,
        Instant createdAt,
        Instant updatedAt) {
    public GroupBuyMineItem {
        Objects.requireNonNull(groupNo, "groupNo");
        Objects.requireNonNull(participantStatus, "participantStatus");
        Objects.requireNonNull(groupStatus, "groupStatus");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(payOrderNo, "payOrderNo");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
