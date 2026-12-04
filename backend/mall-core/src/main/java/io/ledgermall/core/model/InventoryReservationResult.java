package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

/**
 * Result of reserve, confirm, or release inventory reservation operations.
 */
public record InventoryReservationResult(
        String reservationNo,
        ReservationStatus status,
        boolean idempotentReplay,
        List<InventoryReservation> reservations) {
    public InventoryReservationResult {
        Objects.requireNonNull(reservationNo, "reservationNo");
        Objects.requireNonNull(status, "status");
        reservations = List.copyOf(Objects.requireNonNull(reservations, "reservations"));
    }
}
