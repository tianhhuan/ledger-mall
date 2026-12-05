package io.ledgermall.b2b2c;

import java.time.Instant;
import java.util.Objects;

/**
 * Merchant portal operator record.
 */
public record MerchantOperator(
        long id,
        String tenantId,
        String operatorNo,
        long merchantId,
        String username,
        String displayName,
        String mobile,
        MerchantRole roleCode,
        String status,
        long tokenVersion,
        Instant lastLoginAt,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public MerchantOperator {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(operatorNo, "operatorNo");
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(roleCode, "roleCode");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
