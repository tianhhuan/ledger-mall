package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

/**
 * L2 merchant-level fulfillment order.
 */
public record MallOrder(long id, String tenantId, String orderNo, long payOrderId, String payOrderNo,
                        long memberId, long merchantId,
                        FulfillmentType fulfillmentType,
                        Long pickupStoreId, Long pickupStoreMerchantId,
                        String pickupStoreNo, String pickupStoreName,
                        String pickupStoreAddress, String pickupStoreContactName,
                        String pickupStoreContactMobile, String pickupStoreRegionCode,
                        String pickupStoreBusinessHoursJson,
                        long goodsAmountCents, long shippingAmountCents,
                        long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                        long payableAmountCents, long refundedAmountCents, long shippingRefundedCents,
                        long settledPlatformPromoCents, long settledCommissionCents,
                        long refundedPlatformPromoCents, long refundedCommissionCents,
                        OrderStatus status, String receiverName, String receiverMobile, String receiverAddress,
                        Long receiverAddressId, String receiverProvince, String receiverCity,
                        String receiverDistrict, String receiverRegionCode,
                        String buyerRemark, Long payLedgerTxId, Long settlementLedgerTxId,
                        Instant paidAt, Instant completedAt, Instant closedAt, String closeReason,
                        long version, Instant createdAt, Instant updatedAt) {
    public MallOrder {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(orderNo, "orderNo");
        Objects.requireNonNull(payOrderNo, "payOrderNo");
        Objects.requireNonNull(status, "status");
        fulfillmentType = fulfillmentType == null ? FulfillmentType.DELIVERY : fulfillmentType;
        Objects.requireNonNull(receiverName, "receiverName");
        Objects.requireNonNull(receiverMobile, "receiverMobile");
        Objects.requireNonNull(receiverAddress, "receiverAddress");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }

    public MallOrder(long id, String tenantId, String orderNo, long payOrderId, String payOrderNo,
                     long memberId, long merchantId, long goodsAmountCents, long shippingAmountCents,
                     long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                     long payableAmountCents, long refundedAmountCents, long shippingRefundedCents,
                     long settledPlatformPromoCents, long settledCommissionCents,
                     long refundedPlatformPromoCents, long refundedCommissionCents,
                     OrderStatus status, String receiverName, String receiverMobile, String receiverAddress,
                     String buyerRemark, Long payLedgerTxId, Long settlementLedgerTxId,
                     Instant paidAt, Instant completedAt, Instant closedAt, String closeReason,
                     long version, Instant createdAt, Instant updatedAt) {
        this(id, tenantId, orderNo, payOrderId, payOrderNo, memberId, merchantId,
                FulfillmentType.DELIVERY,
                null, null, null, null, null, null, null, null, null,
                goodsAmountCents, shippingAmountCents, totalDiscountCents,
                platformDiscountCents, merchantDiscountCents, payableAmountCents,
                refundedAmountCents, shippingRefundedCents, settledPlatformPromoCents,
                settledCommissionCents, refundedPlatformPromoCents, refundedCommissionCents,
                status, receiverName, receiverMobile, receiverAddress,
                null, null, null, null, null,
                buyerRemark, payLedgerTxId, settlementLedgerTxId,
                paidAt, completedAt, closedAt, closeReason, version, createdAt, updatedAt);
    }

    public MallOrder(long id, String tenantId, String orderNo, long payOrderId, String payOrderNo,
                     long memberId, long merchantId, long goodsAmountCents, long shippingAmountCents,
                     long totalDiscountCents, long platformDiscountCents, long merchantDiscountCents,
                     long payableAmountCents, long refundedAmountCents, long shippingRefundedCents,
                     long settledPlatformPromoCents, long settledCommissionCents,
                     long refundedPlatformPromoCents, long refundedCommissionCents,
                     OrderStatus status, String receiverName, String receiverMobile, String receiverAddress,
                     Long receiverAddressId, String receiverProvince, String receiverCity,
                     String receiverDistrict, String receiverRegionCode,
                     String buyerRemark, Long payLedgerTxId, Long settlementLedgerTxId,
                     Instant paidAt, Instant completedAt, Instant closedAt, String closeReason,
                     long version, Instant createdAt, Instant updatedAt) {
        this(id, tenantId, orderNo, payOrderId, payOrderNo, memberId, merchantId,
                FulfillmentType.DELIVERY,
                null, null, null, null, null, null, null, null, null,
                goodsAmountCents, shippingAmountCents, totalDiscountCents,
                platformDiscountCents, merchantDiscountCents, payableAmountCents,
                refundedAmountCents, shippingRefundedCents, settledPlatformPromoCents,
                settledCommissionCents, refundedPlatformPromoCents, refundedCommissionCents,
                status, receiverName, receiverMobile, receiverAddress,
                receiverAddressId, receiverProvince, receiverCity, receiverDistrict, receiverRegionCode,
                buyerRemark, payLedgerTxId, settlementLedgerTxId,
                paidAt, completedAt, closedAt, closeReason, version, createdAt, updatedAt);
    }
}
