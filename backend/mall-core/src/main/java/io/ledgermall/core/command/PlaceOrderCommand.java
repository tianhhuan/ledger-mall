package io.ledgermall.core.command;

import java.util.List;

/**
 * Idempotent order placement command.
 */
public record PlaceOrderCommand(String idempotencyKey, List<OrderLineInput> items, boolean fromCart,
                                String couponNo, String payChannel, String tradeType,
                                String openId, String returnUrl,
                                String receiverName, String receiverMobile,
                                String receiverAddress, String buyerRemark,
                                Integer ttlSeconds, String receiverRegionCode) {
    public PlaceOrderCommand {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public PlaceOrderCommand(String idempotencyKey, List<OrderLineInput> items, boolean fromCart,
                             String couponNo, String payChannel, String receiverName,
                             String receiverMobile, String receiverAddress, String buyerRemark,
                             Integer ttlSeconds, String receiverRegionCode) {
        this(idempotencyKey, items, fromCart, couponNo, payChannel, null, null, null,
                receiverName, receiverMobile, receiverAddress, buyerRemark, ttlSeconds, receiverRegionCode);
    }

    public PlaceOrderCommand(String idempotencyKey, List<OrderLineInput> items, boolean fromCart,
                             String couponNo, String payChannel, String receiverName,
                             String receiverMobile, String receiverAddress, String buyerRemark,
                             Integer ttlSeconds) {
        this(idempotencyKey, items, fromCart, couponNo, payChannel, null, null, null,
                receiverName, receiverMobile, receiverAddress, buyerRemark, ttlSeconds, null);
    }
}
