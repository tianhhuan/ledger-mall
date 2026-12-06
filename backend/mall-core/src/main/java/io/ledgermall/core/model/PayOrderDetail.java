package io.ledgermall.core.model;

import io.ledgermall.core.spi.PaymentGateway.PaymentInitiation;
import java.util.List;
import java.util.Objects;

/**
 * Payment order view along with associated merchant orders and channel initiation details.
 */
public record PayOrderDetail(PayOrder payOrder, List<MallOrder> orders, PaymentInitiation paymentInitiation) {
    public PayOrderDetail {
        Objects.requireNonNull(payOrder, "payOrder");
        orders = orders == null ? List.of() : List.copyOf(orders);
    }
}
