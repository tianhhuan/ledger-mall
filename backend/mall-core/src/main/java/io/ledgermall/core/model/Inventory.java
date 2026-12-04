package io.ledgermall.core.model;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import java.time.Instant;
import java.util.Objects;

/**
 * SKU inventory bucket with available, reserved, and sold quantities.
 */
public record Inventory(
        long skuId,
        String tenantId,
        long merchantId,
        String warehouseCode,
        long availableQty,
        long reservedQty,
        long soldQty,
        long version,
        Instant updatedAt) {
    public Inventory {
        if (skuId <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "skuId", "skuId must be positive");
        Objects.requireNonNull(tenantId, "tenantId");
        if (merchantId <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
        Objects.requireNonNull(warehouseCode, "warehouseCode");
        if (availableQty < 0 || reservedQty < 0 || soldQty < 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "qty", "Inventory quantities must be >= 0");
        }
        if (version < 1) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "version", "version must be >= 1");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
