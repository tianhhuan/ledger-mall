package io.ledgermall.core.model;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * L1 consolidated payment order across one or more L2 merchant fulfillment orders.
 */
public record PayOrder(long id, String tenantId, String payOrderNo, String idempotencyKey, long memberId,
                       String orderType, Long seckillActivityId,
                       String currency, long goodsAmountCents, long shippingAmountCents,
                       long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                       long payAmountCents, String payChannel, String tradeType, String gatewayTradeNo,
                       String gatewayOrderNo, String payUrl, Map<String, Object> paymentParams,
                       String ledgerHoldId, Long ledgerTxId, String couponNo, List<String> couponNos,
                       long pointsUsed, long pointsDiscountCents, PayOrderStatus status,
                       Instant expiresAt, Instant paidAt, Instant closedAt, String closeReason,
                       Instant lastQueriedAt, long version, Instant createdAt, Instant updatedAt) {
    public PayOrder(long id, String tenantId, String payOrderNo, String idempotencyKey, long memberId,
                    String currency, long goodsAmountCents, long shippingAmountCents,
                    long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                    long payAmountCents, String payChannel, String tradeType, String gatewayTradeNo,
                    String gatewayOrderNo, String payUrl, Map<String, Object> paymentParams,
                    String ledgerHoldId, Long ledgerTxId, String couponNo, PayOrderStatus status,
                    Instant expiresAt, Instant paidAt, Instant closedAt, String closeReason,
                    Instant lastQueriedAt, long version, Instant createdAt, Instant updatedAt) {
        this(id, tenantId, payOrderNo, idempotencyKey, memberId, "NORMAL", null,
                currency, goodsAmountCents, shippingAmountCents, totalDiscountCents, platformDiscountCents,
                merchantDiscountCents, payAmountCents, payChannel, tradeType, gatewayTradeNo, gatewayOrderNo,
                payUrl, paymentParams, ledgerHoldId, ledgerTxId, couponNo,
                couponNo == null ? List.of() : List.of(couponNo), 0L, 0L, status, expiresAt, paidAt,
                closedAt, closeReason, lastQueriedAt, version, createdAt, updatedAt);
    }

    public PayOrder(long id, String tenantId, String payOrderNo, String idempotencyKey, long memberId,
                    String currency, long goodsAmountCents, long shippingAmountCents,
                    long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                    long payAmountCents, String payChannel, String gatewayTradeNo,
                    String ledgerHoldId, Long ledgerTxId, String couponNo, PayOrderStatus status,
                    Instant expiresAt, Instant paidAt, Instant closedAt, String closeReason,
                    long version, Instant createdAt, Instant updatedAt) {
        this(id, tenantId, payOrderNo, idempotencyKey, memberId, "NORMAL", null,
                currency, goodsAmountCents, shippingAmountCents, totalDiscountCents, platformDiscountCents,
                merchantDiscountCents, payAmountCents, payChannel, null, gatewayTradeNo, null, null, null,
                ledgerHoldId, ledgerTxId, couponNo, couponNo == null ? List.of() : List.of(couponNo),
                0L, 0L, status, expiresAt, paidAt, closedAt, closeReason, null, version, createdAt, updatedAt);
    }

    public PayOrder {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(payOrderNo, "payOrderNo");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        orderType = (orderType == null || orderType.isBlank()) ? "NORMAL" : orderType;
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(payChannel, "payChannel");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        paymentParams = paymentParams == null ? null : Map.copyOf(paymentParams);
        if (couponNos == null) {
            couponNos = couponNo == null ? List.of() : List.of(couponNo);
        } else {
            couponNos = List.copyOf(couponNos);
        }
    }
}
