package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * L1 consolidated payment order across one or more L2 merchant fulfillment orders.
 */
public record PayOrder(long id, String tenantId, String payOrderNo, String idempotencyKey, long memberId,
                       String currency, long goodsAmountCents, long shippingAmountCents,
                       long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                       long payAmountCents, String payChannel, String tradeType, String gatewayTradeNo,
                       String gatewayOrderNo, String payUrl, Map<String, Object> paymentParams,
                       String ledgerHoldId, Long ledgerTxId, String couponNo, PayOrderStatus status,
                       Instant expiresAt, Instant paidAt, Instant closedAt, String closeReason,
                       Instant lastQueriedAt, long version, Instant createdAt, Instant updatedAt) {
    public PayOrder(long id, String tenantId, String payOrderNo, String idempotencyKey, long memberId,
                    String currency, long goodsAmountCents, long shippingAmountCents,
                    long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                    long payAmountCents, String payChannel, String gatewayTradeNo,
                    String ledgerHoldId, Long ledgerTxId, String couponNo, PayOrderStatus status,
                    Instant expiresAt, Instant paidAt, Instant closedAt, String closeReason,
                    long version, Instant createdAt, Instant updatedAt) {
        this(id, tenantId, payOrderNo, idempotencyKey, memberId, currency, goodsAmountCents,
                shippingAmountCents, totalDiscountCents, platformDiscountCents, merchantDiscountCents,
                payAmountCents, payChannel, null, gatewayTradeNo, null, null, null,
                ledgerHoldId, ledgerTxId, couponNo, status, expiresAt, paidAt, closedAt,
                closeReason, null, version, createdAt, updatedAt);
    }

    public PayOrder {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(payOrderNo, "payOrderNo");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(payChannel, "payChannel");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        paymentParams = paymentParams == null ? null : Map.copyOf(paymentParams);
    }
}
