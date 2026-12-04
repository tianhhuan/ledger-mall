package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

/**
 * Result of processing a payment callback or confirming a balance payment.
 */
public record PaymentCallbackResult(PayOrder payOrder, List<MallOrder> orders, boolean idempotentReplay) {
    public PaymentCallbackResult {
        Objects.requireNonNull(payOrder, "payOrder");
        orders = List.copyOf(Objects.requireNonNull(orders, "orders"));
    }
}
