package io.ledgermall.core.command;

import io.ledgermall.core.model.FulfillmentType;
import java.util.List;

/**
 * Idempotent order placement command supporting stacked coupons, points deduction, and seckill mode.
 */
public record PlaceOrderCommand(String idempotencyKey, List<OrderLineInput> items, boolean fromCart,
                                String couponNo, List<String> couponNos, long pointsToUse,
                                Long seckillActivityId,
                                String payChannel, String tradeType,
                                String openId, String returnUrl,
                                Long addressId,
                                String receiverName, String receiverMobile,
                                String receiverAddress,
                                String receiverProvince, String receiverCity, String receiverDistrict,
                                String buyerRemark,
                                Integer ttlSeconds, String receiverRegionCode,
                                Long groupBuyItemId, Long groupBuyGroupId,
                                FulfillmentType fulfillmentType, Long pickupStoreId) {
    public PlaceOrderCommand {
        items = items == null ? List.of() : List.copyOf(items);
        couponNos = couponNos == null ? List.of() : List.copyOf(couponNos);
        fulfillmentType = fulfillmentType == null ? FulfillmentType.DELIVERY : fulfillmentType;
    }

    public PlaceOrderCommand(String idempotencyKey, List<OrderLineInput> items, boolean fromCart,
                             String couponNo, List<String> couponNos, long pointsToUse,
                             Long seckillActivityId,
                             String payChannel, String tradeType,
                             String openId, String returnUrl,
                             Long addressId,
                             String receiverName, String receiverMobile,
                             String receiverAddress,
                             String receiverProvince, String receiverCity, String receiverDistrict,
                             String buyerRemark,
                             Integer ttlSeconds, String receiverRegionCode,
                             Long groupBuyItemId, Long groupBuyGroupId) {
        this(idempotencyKey, items, fromCart, couponNo, couponNos, pointsToUse, seckillActivityId,
                payChannel, tradeType, openId, returnUrl, addressId,
                receiverName, receiverMobile, receiverAddress, receiverProvince, receiverCity, receiverDistrict,
                buyerRemark, ttlSeconds, receiverRegionCode, groupBuyItemId, groupBuyGroupId,
                FulfillmentType.DELIVERY, null);
    }

    public PlaceOrderCommand(String idempotencyKey, List<OrderLineInput> items, boolean fromCart,
                             String couponNo, List<String> couponNos, long pointsToUse,
                             Long seckillActivityId,
                             String payChannel, String tradeType,
                             String openId, String returnUrl,
                             Long addressId,
                             String receiverName, String receiverMobile,
                             String receiverAddress,
                             String receiverProvince, String receiverCity, String receiverDistrict,
                             String buyerRemark,
                             Integer ttlSeconds, String receiverRegionCode) {
        this(idempotencyKey, items, fromCart, couponNo, couponNos, pointsToUse, seckillActivityId,
                payChannel, tradeType, openId, returnUrl, addressId,
                receiverName, receiverMobile, receiverAddress,
                receiverProvince, receiverCity, receiverDistrict,
                buyerRemark, ttlSeconds, receiverRegionCode, null, null,
                FulfillmentType.DELIVERY, null);
    }

    public PlaceOrderCommand(String idempotencyKey, List<OrderLineInput> items, boolean fromCart,
                             String couponNo, String payChannel, String tradeType,
                             String openId, String returnUrl,
                             Long addressId,
                             String receiverName, String receiverMobile,
                             String receiverAddress,
                             String receiverProvince, String receiverCity, String receiverDistrict,
                             String buyerRemark,
                             Integer ttlSeconds, String receiverRegionCode) {
        this(idempotencyKey, items, fromCart, couponNo, List.of(), 0L, null,
                payChannel, tradeType, openId, returnUrl, addressId,
                receiverName, receiverMobile, receiverAddress,
                receiverProvince, receiverCity, receiverDistrict,
                buyerRemark, ttlSeconds, receiverRegionCode, null, null,
                FulfillmentType.DELIVERY, null);
    }

    public PlaceOrderCommand(String idempotencyKey, List<OrderLineInput> items, boolean fromCart,
                             String couponNo, String payChannel, String tradeType,
                             String openId, String returnUrl,
                             String receiverName, String receiverMobile,
                             String receiverAddress, String buyerRemark,
                             Integer ttlSeconds, String receiverRegionCode) {
        this(idempotencyKey, items, fromCart, couponNo, List.of(), 0L, null,
                payChannel, tradeType, openId, returnUrl, null,
                receiverName, receiverMobile, receiverAddress, null, null, null,
                buyerRemark, ttlSeconds, receiverRegionCode);
    }

    public PlaceOrderCommand(String idempotencyKey, List<OrderLineInput> items, boolean fromCart,
                             String couponNo, String payChannel, String receiverName,
                             String receiverMobile, String receiverAddress, String buyerRemark,
                             Integer ttlSeconds, String receiverRegionCode) {
        this(idempotencyKey, items, fromCart, couponNo, List.of(), 0L, null,
                payChannel, null, null, null, null,
                receiverName, receiverMobile, receiverAddress, null, null, null,
                buyerRemark, ttlSeconds, receiverRegionCode);
    }

    public PlaceOrderCommand(String idempotencyKey, List<OrderLineInput> items, boolean fromCart,
                             String couponNo, String payChannel, String receiverName,
                             String receiverMobile, String receiverAddress, String buyerRemark,
                             Integer ttlSeconds) {
        this(idempotencyKey, items, fromCart, couponNo, List.of(), 0L, null,
                payChannel, null, null, null, null,
                receiverName, receiverMobile, receiverAddress, null, null, null,
                buyerRemark, ttlSeconds, null);
    }
}
