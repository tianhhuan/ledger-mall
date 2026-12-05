package io.ledgermall.core.command;

import java.util.List;

public record CreateShipmentCommand(String carrierCode, String carrierName, String trackingNo,
                                    String remark, List<CreateShipmentItemInput> items) {
    public CreateShipmentCommand {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
