package io.ledgermall.core.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record AfterSale(long id, String tenantId, String afterSaleNo, String idempotencyKey, String refundNo,
                        String refundChannel, long orderId, String orderNo, String payOrderNo,
                        long memberId, long merchantId, AfterSaleType afterSaleType, AfterSaleStatus status,
                        String reasonCode, String description, List<String> evidenceUrls, boolean orderSettledSnapshot,
                        long refundGoodsCents, long refundShippingCents, long refundBuyerCents,
                        long refundPlatformPromoCents, long refundMerchantPromoCents,
                        long refundCommissionCents, long payableDeductCents, long receivableAdvanceCents,
                        boolean receivableAdvanceFlag, boolean restockOnRefund, String returnCarrierCode,
                        String returnTrackingNo, Instant returnShippedAt, Long merchantReviewedBy,
                        Instant merchantReviewedAt, String merchantReviewRemark, Instant merchantDeadlineAt,
                        Long arbitratedBy, Instant arbitratedAt, String arbitrationRemark,
                        String gatewayRefundNo, String refundStatusDetail, String refundFailedReason,
                        Instant lastRefundQueriedAt, Long refundLedgerTxId, Instant refundedAt,
                        long version, Instant createdAt, Instant updatedAt) {
    public AfterSale(long id, String tenantId, String afterSaleNo, String idempotencyKey, String refundNo,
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
        this(id, tenantId, afterSaleNo, idempotencyKey, refundNo, null, orderId, orderNo, payOrderNo,
                memberId, merchantId, afterSaleType, status, reasonCode, description, List.of(),
                orderSettledSnapshot, refundGoodsCents, refundShippingCents, refundBuyerCents,
                refundPlatformPromoCents, refundMerchantPromoCents, refundCommissionCents,
                payableDeductCents, receivableAdvanceCents, receivableAdvanceFlag, restockOnRefund,
                returnCarrierCode, returnTrackingNo, returnShippedAt, merchantReviewedBy,
                merchantReviewedAt, merchantReviewRemark, merchantDeadlineAt, arbitratedBy,
                arbitratedAt, arbitrationRemark, gatewayRefundNo, null, null, null,
                refundLedgerTxId, refundedAt, version, createdAt, updatedAt);
    }

    public AfterSale {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(afterSaleNo, "afterSaleNo");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(orderNo, "orderNo");
        Objects.requireNonNull(payOrderNo, "payOrderNo");
        Objects.requireNonNull(afterSaleType, "afterSaleType");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(reasonCode, "reasonCode");
        evidenceUrls = evidenceUrls == null ? List.of() : List.copyOf(evidenceUrls);
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
