package io.ledgermall.b2b2c;

import io.ledgermall.core.spi.MallLedgerPort.LedgerAccountBalance;
import java.time.Instant;
import java.util.Objects;

/**
 * Merchant summary and profile view (masked bank account only; never exposes ciphertext).
 */
public record MerchantView(
        long merchantId,
        String tenantId,
        String merchantCode,
        String merchantName,
        String merchantType,
        String status,
        String operateStatus,
        String applicationNo,
        String businessLicenseNo,
        String contactName,
        String contactMobile,
        String settlementBankName,
        String settlementBankAccountHolder,
        String settlementBankAccountMasked,
        Integer defaultCommissionBps,
        Long minWithdrawCents,
        Long profileVersion,
        boolean productAuditExempt,
        Integer settlementDelayDays,
        long version,
        Instant createdAt,
        Instant updatedAt,
        LedgerAccountBalance settlementBalance,
        LedgerAccountBalance depositBalance) {
    public MerchantView {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(merchantCode, "merchantCode");
        Objects.requireNonNull(merchantName, "merchantName");
        Objects.requireNonNull(merchantType, "merchantType");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }

    public MerchantView(
            long merchantId,
            String tenantId,
            String merchantCode,
            String merchantName,
            String merchantType,
            String status,
            String operateStatus,
            String applicationNo,
            String businessLicenseNo,
            String contactName,
            String contactMobile,
            String settlementBankName,
            String settlementBankAccountHolder,
            String settlementBankAccountMasked,
            Integer defaultCommissionBps,
            Long minWithdrawCents,
            Long profileVersion,
            long version,
            Instant createdAt,
            Instant updatedAt,
            LedgerAccountBalance settlementBalance) {
        this(merchantId, tenantId, merchantCode, merchantName, merchantType, status, operateStatus,
                applicationNo, businessLicenseNo, contactName, contactMobile, settlementBankName,
                settlementBankAccountHolder, settlementBankAccountMasked, defaultCommissionBps,
                minWithdrawCents, profileVersion, false, null, version, createdAt, updatedAt,
                settlementBalance, null);
    }
}
