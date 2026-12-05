package io.ledgermall.core.command;

import io.ledgermall.core.model.ShippingChargeType;
import java.util.List;

public record CreateShippingTemplateCommand(Long merchantId, String templateCode, String name,
                                            ShippingChargeType chargeType, long freeThresholdCents,
                                            List<ShippingTemplateRuleSpec> rules) {
    public CreateShippingTemplateCommand {
        rules = rules == null ? List.of() : List.copyOf(rules);
    }
}
