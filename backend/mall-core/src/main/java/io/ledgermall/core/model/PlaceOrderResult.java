package io.ledgermall.core.model;

import io.ledgermall.core.spi.PaymentGateway;
import java.util.List;
import java.util.Objects;

/**
 * Result of placing an order, including L1 pay order, L2/L3 order details, and optional gateway initiation.
 */
public record PlaceOrderResult(PayOrder payOrder, List<OrderDetail> orders,
                               PaymentGateway.PaymentInitiation paymentInitiation, boolean idempotentReplay) {
    public PlaceOrderResult {
        Objects.requireNonNull(payOrder, "payOrder");
        orders = List.copyOf(Objects.requireNonNull(orders, "orders"));
    }
}
