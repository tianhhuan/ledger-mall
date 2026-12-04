package io.ledgermall.core.model;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import java.time.Instant;
import java.util.Objects;

/**
 * Append-only inventory mutation log entry.
 */
public record InventoryLog(
        long id,
        String tenantId,
        long merchantId,
        long skuId,
        InventoryChangeType changeType,
        String bizNo,
        String idempotencyKey,
        long deltaAvailable,
        long deltaReserved,
        Long operatorId,
        String remark,
        Instant createdAt) {
    public InventoryLog {
        if (id <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "id", "id must be positive");
        Objects.requireNonNull(tenantId, "tenantId");
        if (merchantId <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
        if (skuId <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "skuId", "skuId must be positive");
        Objects.requireNonNull(changeType, "changeType");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
