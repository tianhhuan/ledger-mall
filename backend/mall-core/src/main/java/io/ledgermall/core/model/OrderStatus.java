package io.ledgermall.core.model;

/**
 * L2 merchant fulfillment order status.
 */
public enum OrderStatus {
    PENDING_PAYMENT,
    PAID,
    PARTIALLY_SHIPPED,
    SHIPPED,
    COMPLETED,
    CLOSED
}
