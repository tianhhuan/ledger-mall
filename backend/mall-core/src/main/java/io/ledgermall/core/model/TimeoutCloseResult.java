package io.ledgermall.core.model;

import java.util.Objects;

/**
 * Result of handling a delayed outbox order-timeout close event.
 */
public record TimeoutCloseResult(String payOrderNo, boolean closed, PayOrderStatus currentStatus) {
    public TimeoutCloseResult {
        Objects.requireNonNull(payOrderNo, "payOrderNo");
        Objects.requireNonNull(currentStatus, "currentStatus");
    }
}
