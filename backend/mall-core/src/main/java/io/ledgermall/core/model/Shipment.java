package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record Shipment(long id, String tenantId, String shipmentNo, long orderId, String orderNo, long merchantId,
                       String carrierCode, String carrierName, String trackingNo, ShipmentStatus status,
                       String remark, Long shippedBy, Instant shippedAt, Instant deliveredAt,
                       Instant lastTrackedAt, Instant createdAt) {
    public Shipment {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(shipmentNo, "shipmentNo");
        Objects.requireNonNull(orderNo, "orderNo");
        Objects.requireNonNull(carrierCode, "carrierCode");
        Objects.requireNonNull(carrierName, "carrierName");
        Objects.requireNonNull(trackingNo, "trackingNo");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(shippedAt, "shippedAt");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    public Shipment(long id, String tenantId, String shipmentNo, long orderId, String orderNo, long merchantId,
                    String carrierCode, String carrierName, String trackingNo, ShipmentStatus status,
                    String remark, Long shippedBy, Instant shippedAt, Instant createdAt) {
        this(id, tenantId, shipmentNo, orderId, orderNo, merchantId, carrierCode, carrierName, trackingNo, status,
                remark, shippedBy, shippedAt, null, null, createdAt);
    }
}
