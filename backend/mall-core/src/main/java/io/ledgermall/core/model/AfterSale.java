package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record AfterSale(long id, String tenantId, String afterSaleNo, String idempotencyKey, String refundNo,
                        long orderId, String orderNo, String payOrderNo, long memberId, long merchantId,
                        AfterSaleType afterSaleType, AfterSaleStatus status, String reasonCode, String description,
                        boolean orderSettledSnapshot, long refundGoodsCents, long refundShippingCents,
                        long refundBuyerCents, long refundPlatformPromoCents, long refundMerchantPromoCents,
                        long refundCommissionCents, long payableDeductCents, long receivableAdvanceCents,
                        boolean receivableAdvanceFlag, boolean restockOnRefund, String returnCarrierCode,
                        String returnTrackingNo, Instant returnShippedAt, Long merchantReviewedBy,
                        Instant merchantReviewedAt, String merchantReviewRemark, Instant merchantDeadlineAt,
                        Long arbitratedBy, Instant arbitratedAt, String arbitrationRemark,
                        String gatewayRefundNo, Long refundLedgerTxId, Instant refundedAt,
                        long version, Instant createdAt, Instant updatedAt) {
    public AfterSale {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(afterSaleNo, "afterSaleNo");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(orderNo, "orderNo");
        Objects.requireNonNull(payOrderNo, "payOrderNo");
        Objects.requireNonNull(afterSaleType, "afterSaleType");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(reasonCode, "reasonCode");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
