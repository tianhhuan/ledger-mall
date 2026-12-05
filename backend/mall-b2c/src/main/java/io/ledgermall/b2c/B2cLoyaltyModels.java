package io.ledgermall.b2c;

import io.ledgermall.core.model.UserCoupon;
import java.time.Instant;
import java.util.Objects;

/**
 * Domain view records for B2C member tiers, loyalty accounts, and points ledger entries.
 */
public final class B2cLoyaltyModels {
    private B2cLoyaltyModels() {}

    public record MemberTier(
            long id,
            String tierCode,
            String tierName,
            long minGrowthValue,
            int pointsRateBps,
            int sortOrder,
            String status,
            Instant createdAt,
            Instant updatedAt) {}

    public record MemberLoyaltyAccount(
            long memberId,
            String tierCode,
            long growthValue,
            long pointsBalance,
            long lifetimePointsEarned,
            long lifetimePointsSpent,
            long version,
            Instant createdAt,
            Instant updatedAt) {}

    public record LoyaltyProfileView(
            MemberLoyaltyAccount account,
            MemberTier currentTier,
            MemberTier nextTier) {
        public LoyaltyProfileView {
            Objects.requireNonNull(account, "account");
        }
    }

    public record PointsLedgerEntry(
            long id,
            long memberId,
            String changeType,
            long deltaPoints,
            long balanceAfter,
            long growthDelta,
            String refType,
            String refId,
            String idempotencyKey,
            String remark,
            Instant createdAt) {}

    public record RedeemCouponResult(
            MemberLoyaltyAccount account,
            PointsLedgerEntry ledgerEntry,
            UserCoupon coupon,
            boolean idempotentReplay) {}

    public record AdjustPointsResult(
            MemberLoyaltyAccount account,
            PointsLedgerEntry ledgerEntry,
            boolean idempotentReplay) {}
}
