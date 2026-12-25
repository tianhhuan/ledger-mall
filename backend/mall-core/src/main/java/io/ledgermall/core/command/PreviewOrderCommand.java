package io.ledgermall.core.command;

import io.ledgermall.core.model.FulfillmentType;
import java.util.List;

/**
 * Read-only checkout preview command supporting single or stacked coupons, points deduction, and seckill mode.
 */
public record PreviewOrderCommand(List<OrderLineInput> items, boolean fromCart, String couponNo,
                                  List<String> couponNos, long pointsToUse, Long seckillActivityId,
                                  Long addressId, String receiverRegionCode,
                                  FulfillmentType fulfillmentType, Long pickupStoreId) {
    public PreviewOrderCommand {
        items = items == null ? List.of() : List.copyOf(items);
        couponNos = couponNos == null ? List.of() : List.copyOf(couponNos);
        fulfillmentType = fulfillmentType == null ? FulfillmentType.DELIVERY : fulfillmentType;
    }

    public PreviewOrderCommand(List<OrderLineInput> items, boolean fromCart, String couponNo,
                               List<String> couponNos, long pointsToUse, Long seckillActivityId,
                               Long addressId, String receiverRegionCode) {
        this(items, fromCart, couponNo, couponNos, pointsToUse, seckillActivityId,
                addressId, receiverRegionCode, FulfillmentType.DELIVERY, null);
    }

    public PreviewOrderCommand(List<OrderLineInput> items, boolean fromCart, String couponNo,
                               Long addressId, String receiverRegionCode) {
        this(items, fromCart, couponNo, List.of(), 0L, null, addressId, receiverRegionCode,
                FulfillmentType.DELIVERY, null);
    }

    public PreviewOrderCommand(List<OrderLineInput> items, boolean fromCart, String couponNo,
                               String receiverRegionCode) {
        this(items, fromCart, couponNo, List.of(), 0L, null, null, receiverRegionCode,
                FulfillmentType.DELIVERY, null);
    }

    public PreviewOrderCommand(List<OrderLineInput> items, boolean fromCart, String couponNo) {
        this(items, fromCart, couponNo, List.of(), 0L, null, null, null,
                FulfillmentType.DELIVERY, null);
    }
}
