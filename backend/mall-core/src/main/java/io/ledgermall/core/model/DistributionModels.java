package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public final class DistributionModels {
    private DistributionModels() {}

    public record DistributionConfig(
            String tenantId,
            boolean enabled,
            int level1Bps,
            int level2Bps,
            int freezeDays,
            Instant updatedAt) {
        public DistributionConfig {
            Objects.requireNonNull(tenantId, "tenantId");
            Objects.requireNonNull(updatedAt, "updatedAt");
        }
    }

    public record DistributorProfile(
            long id,
            String tenantId,
            long memberId,
            Long parentMemberId,
            Long grandparentMemberId,
            String inviteCode,
            String status,
            long totalCommissionCents,
            long frozenCommissionCents,
            long availableCommissionCents,
            long ledgerAvailableCents,
            Instant createdAt,
            Instant updatedAt) {
        public DistributorProfile {
            Objects.requireNonNull(tenantId, "tenantId");
            Objects.requireNonNull(inviteCode, "inviteCode");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(createdAt, "createdAt");
            Objects.requireNonNull(updatedAt, "updatedAt");
        }
    }

    public record DistributionOrder(
            long id,
            String tenantId,
            long orderId,
            String orderNo,
            String payOrderNo,
            long buyerMemberId,
            long beneficiaryMemberId,
            int level,
            long commissionBaseCents,
            int commissionBps,
            long commissionCents,
            String ledgerHoldId,
            String status,
            Instant freezeUntil,
            Instant settledAt,
            Instant releasedAt,
            String releaseReason,
            Instant createdAt) {
        public DistributionOrder {
            Objects.requireNonNull(tenantId, "tenantId");
            Objects.requireNonNull(orderNo, "orderNo");
            Objects.requireNonNull(payOrderNo, "payOrderNo");
            Objects.requireNonNull(ledgerHoldId, "ledgerHoldId");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(freezeUntil, "freezeUntil");
            Objects.requireNonNull(createdAt, "createdAt");
        }
    }
}
