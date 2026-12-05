package io.ledgermall.core.command;

import io.ledgermall.core.model.ShippingChargeType;
import io.ledgermall.core.model.ShippingTemplateStatus;
import java.util.List;

public record UpdateShippingTemplateCommand(long templateId, String name, ShippingChargeType chargeType,
                                            long freeThresholdCents, ShippingTemplateStatus status,
                                            long version, List<ShippingTemplateRuleSpec> rules) {
    public UpdateShippingTemplateCommand {
        rules = rules == null ? List.of() : List.copyOf(rules);
    }
}
