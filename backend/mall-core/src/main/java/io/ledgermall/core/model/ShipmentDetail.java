package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

public record ShipmentDetail(Shipment shipment, List<ShipmentItem> items) {
    public ShipmentDetail {
        Objects.requireNonNull(shipment, "shipment");
        items = items == null ? List.of() : List.copyOf(items);
    }
}
