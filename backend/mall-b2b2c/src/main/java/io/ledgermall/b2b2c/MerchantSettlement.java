package io.ledgermall.b2b2c;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Merchant periodic settlement statement and line items.
 */
public record MerchantSettlement(
        long id,
        String tenantId,
        String settlementNo,
        long merchantId,
        Instant periodStart,
        Instant periodEnd,
        int orderCount,
        int afterSaleCount,
        long grossOrderAmountCents,
        long commissionCents,
        long refundClawbackCents,
        long debtAdvanceCents,
        long debtOffsetCents,
        long netSettlementCents,
        long ledgerBalanceSnapshotCents,
        long debtBalanceSnapshotCents,
        String status,
        String withdrawalNo,
        Long confirmedBy,
        Instant confirmedAt,
        Instant paidAt,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public MerchantSettlement {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(settlementNo, "settlementNo");
        Objects.requireNonNull(periodStart, "periodStart");
        Objects.requireNonNull(periodEnd, "periodEnd");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }

    public record SettlementItem(
            long id,
            String tenantId,
            long settlementId,
            String settlementNo,
            long merchantId,
            String itemType,
            String bizNo,
            String orderNo,
            long grossAmountCents,
            long platformPromoCents,
            long commissionCents,
            long netImpactCents,
            Instant bizSettledAt,
            Instant createdAt) {}

    public record SettlementDetail(MerchantSettlement settlement, List<SettlementItem> items) {}
}
