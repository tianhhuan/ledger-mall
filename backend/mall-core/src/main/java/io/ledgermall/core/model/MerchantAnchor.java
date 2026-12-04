package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Minimal merchant anchor stored in mall_merchant for single/multi-merchant resolution.
 */
public record MerchantAnchor(
        long id,
        String tenantId,
        String merchantCode,
        String merchantName,
        MerchantType merchantType,
        MerchantStatus status,
        String ledgerAccountNo,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public enum MerchantType {
        SELF_OPERATED,
        THIRD_PARTY
    }

    public enum MerchantStatus {
        ACTIVE,
        FROZEN,
        CLOSED
    }

    public MerchantAnchor {
        if (id <= 0) throw new IllegalArgumentException("id must be positive");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(merchantCode, "merchantCode");
        Objects.requireNonNull(merchantName, "merchantName");
        Objects.requireNonNull(merchantType, "merchantType");
        Objects.requireNonNull(status, "status");
        if (version < 1) throw new IllegalArgumentException("version must be >= 1");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
