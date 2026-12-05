package io.ledgermall.core.command;

import io.ledgermall.core.model.AfterSaleType;
import java.util.List;

public record ApplyAfterSaleCommand(String idempotencyKey, String orderNo, AfterSaleType afterSaleType,
                                    String reasonCode, String description, long refundShippingCents,
                                    Boolean restockOnRefund, List<ApplyAfterSaleItemInput> items) {
    public ApplyAfterSaleCommand {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
