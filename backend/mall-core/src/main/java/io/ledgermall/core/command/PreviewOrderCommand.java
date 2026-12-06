package io.ledgermall.core.command;

import java.util.List;

/**
 * Read-only checkout preview command.
 */
public record PreviewOrderCommand(List<OrderLineInput> items, boolean fromCart, String couponNo,
                                  Long addressId, String receiverRegionCode) {
    public PreviewOrderCommand {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public PreviewOrderCommand(List<OrderLineInput> items, boolean fromCart, String couponNo,
                               String receiverRegionCode) {
        this(items, fromCart, couponNo, null, receiverRegionCode);
    }

    public PreviewOrderCommand(List<OrderLineInput> items, boolean fromCart, String couponNo) {
        this(items, fromCart, couponNo, null, null);
    }
}
