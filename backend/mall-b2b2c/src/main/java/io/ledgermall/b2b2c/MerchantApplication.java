package io.ledgermall.b2b2c;

import java.time.Instant;
import java.util.Objects;

/**
 * Merchant onboarding application record (never exposes encrypted cipher or password hash in HTTP views).
 */
public record MerchantApplication(
        long id,
        String tenantId,
        String applicationNo,
        String idempotencyKey,
        String merchantCode,
        String merchantName,
        String businessLicenseNo,
        String contactName,
        String contactMobile,
        String settlementBankName,
        String settlementBankAccountHolder,
        String settlementBankAccountMasked,
        String ownerUsername,
        int requestedCommissionBps,
        String status,
        Long approvedMerchantId,
        Long reviewedBy,
        Instant reviewedAt,
        String reviewRemark,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public MerchantApplication {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(applicationNo, "applicationNo");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(merchantCode, "merchantCode");
        Objects.requireNonNull(merchantName, "merchantName");
        Objects.requireNonNull(businessLicenseNo, "businessLicenseNo");
        Objects.requireNonNull(contactName, "contactName");
        Objects.requireNonNull(contactMobile, "contactMobile");
        Objects.requireNonNull(settlementBankName, "settlementBankName");
        Objects.requireNonNull(settlementBankAccountHolder, "settlementBankAccountHolder");
        Objects.requireNonNull(settlementBankAccountMasked, "settlementBankAccountMasked");
        Objects.requireNonNull(ownerUsername, "ownerUsername");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }

    public record ApplicationResult(MerchantApplication application, boolean idempotentReplay) {}
}
