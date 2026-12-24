package io.ledgermall.b2c;

import io.ledgermall.core.model.UserCoupon;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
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

    public record CheckinRule(
            long id,
            String tenantId,
            String timezone,
            long basePoints,
            int cycleDays,
            long cycleBonusPoints,
            Instant effectiveFrom,
            String status,
            Long createdBy,
            long version,
            Instant createdAt,
            Instant updatedAt) {}

    public record CheckinRecord(
            long id,
            String tenantId,
            long memberId,
            LocalDate businessDate,
            String timezone,
            long ruleId,
            int cycleDay,
            int streakDays,
            long basePoints,
            long bonusPoints,
            long totalPoints,
            Long ledgerEntryId,
            Instant createdAt) {}

    public record CheckinCalendarDay(
            LocalDate businessDate,
            boolean checkedIn,
            long points,
            int cycleDay,
            boolean isToday) {}

    public record CheckinStatusView(
            boolean configured,
            LocalDate todayBusinessDate,
            String timezone,
            boolean checkedInToday,
            int currentStreakDays,
            int nextCycleDay,
            long todayBasePoints,
            long todayBonusPoints,
            List<CheckinCalendarDay> calendar,
            CheckinRule currentRule) {
        public CheckinStatusView {
            calendar = calendar == null ? List.of() : List.copyOf(calendar);
        }
    }

    public record CheckinResultView(
            CheckinRecord record,
            MemberLoyaltyAccount account,
            PointsLedgerEntry ledgerEntry,
            boolean idempotentReplay,
            CheckinStatusView status) {}
}
