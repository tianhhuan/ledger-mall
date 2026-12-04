package io.ledgermall.core.model;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import java.time.Instant;
import java.util.Objects;

/**
 * Inventory reservation record keyed by (tenantId, reservationNo, skuId).
 */
public record InventoryReservation(
        long id,
        String tenantId,
        long merchantId,
        String reservationNo,
        String bizType,
        String bizNo,
        long skuId,
        long qty,
        ReservationStatus status,
        Instant expiresAt,
        Instant confirmedAt,
        Instant releasedAt,
        String releaseReason,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public InventoryReservation {
        if (id <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "id", "id must be positive");
        Objects.requireNonNull(tenantId, "tenantId");
        if (merchantId <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
        Objects.requireNonNull(reservationNo, "reservationNo");
        Objects.requireNonNull(bizType, "bizType");
        Objects.requireNonNull(bizNo, "bizNo");
        if (skuId <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "skuId", "skuId must be positive");
        if (qty <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "qty", "qty must be > 0");
        Objects.requireNonNull(status, "status");
        if (version < 1) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "version", "version must be >= 1");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
