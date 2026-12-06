package io.ledgermall.core.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record LogisticsTrackingResult(
        String shipmentNo,
        String orderNo,
        String carrierCode,
        String carrierName,
        String trackingNo,
        String phoneTail4,
        ShipmentStatus shipmentStatus,
        String trackingState,
        boolean delivered,
        boolean cacheHit,
        String cacheKey,
        Instant deliveredAt,
        List<LogisticsTrackNode> tracks) {
    public LogisticsTrackingResult {
        Objects.requireNonNull(shipmentNo, "shipmentNo");
        Objects.requireNonNull(orderNo, "orderNo");
        Objects.requireNonNull(carrierCode, "carrierCode");
        Objects.requireNonNull(carrierName, "carrierName");
        Objects.requireNonNull(trackingNo, "trackingNo");
        Objects.requireNonNull(shipmentStatus, "shipmentStatus");
        Objects.requireNonNull(trackingState, "trackingState");
        Objects.requireNonNull(cacheKey, "cacheKey");
        tracks = tracks == null ? List.of() : List.copyOf(tracks);
    }
}
