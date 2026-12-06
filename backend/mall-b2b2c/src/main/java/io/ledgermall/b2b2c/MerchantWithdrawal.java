package io.ledgermall.b2b2c;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Merchant withdrawal record, audit log, and detail envelope (masked bank/payout account only).
 */
public record MerchantWithdrawal(
        long id,
        String tenantId,
        String withdrawalNo,
        String idempotencyKey,
        long merchantId,
        String settlementNo,
        String payoutAccountNo,
        long amountCents,
        String currency,
        String bankName,
        String bankAccountHolder,
        String bankAccountMasked,
        String status,
        String ledgerHoldId,
        String payoutChannel,
        String payoutRequestNo,
        String gatewayPayoutNo,
        String payoutOutcomeStatus,
        String payoutLedgerTxId,
        String failedReason,
        long appliedBy,
        Long reviewedBy,
        Instant reviewedAt,
        Instant paidAt,
        Instant lastQueriedAt,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public MerchantWithdrawal {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(withdrawalNo, "withdrawalNo");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(bankName, "bankName");
        Objects.requireNonNull(bankAccountHolder, "bankAccountHolder");
        Objects.requireNonNull(bankAccountMasked, "bankAccountMasked");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }

    public MerchantWithdrawal(
            long id,
            String tenantId,
            String withdrawalNo,
            String idempotencyKey,
            long merchantId,
            String settlementNo,
            long amountCents,
            String currency,
            String bankName,
            String bankAccountHolder,
            String bankAccountMasked,
            String status,
            String ledgerHoldId,
            String payoutChannel,
            String payoutRequestNo,
            String gatewayPayoutNo,
            String payoutLedgerTxId,
            String failedReason,
            long appliedBy,
            Long reviewedBy,
            Instant reviewedAt,
            Instant paidAt,
            long version,
            Instant createdAt,
            Instant updatedAt) {
        this(id, tenantId, withdrawalNo, idempotencyKey, merchantId, settlementNo, null,
                amountCents, currency, bankName, bankAccountHolder, bankAccountMasked, status,
                ledgerHoldId, payoutChannel, payoutRequestNo, gatewayPayoutNo, null,
                payoutLedgerTxId, failedReason, appliedBy, reviewedBy, reviewedAt, paidAt, null,
                version, createdAt, updatedAt);
    }

    public record WithdrawalLog(
            long id,
            String tenantId,
            long withdrawalId,
            String withdrawalNo,
            String fromStatus,
            String toStatus,
            String action,
            String actorType,
            Long actorId,
            String remark,
            Instant createdAt) {}

    public record WithdrawalDetail(
            MerchantWithdrawal withdrawal,
            List<WithdrawalLog> logs,
            boolean idempotentReplay) {
        public WithdrawalDetail(MerchantWithdrawal withdrawal, List<WithdrawalLog> logs) {
            this(withdrawal, logs, false);
        }
    }
}
