package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record ShipmentItem(long id, String tenantId, long shipmentId, String shipmentNo, long orderId,
                           long orderItemId, long skuId, int quantity, Instant createdAt) {
    public ShipmentItem {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(shipmentNo, "shipmentNo");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
