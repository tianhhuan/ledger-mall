package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

public record ShippingTemplateDetail(ShippingTemplate template, List<ShippingTemplateRule> rules) {
    public ShippingTemplateDetail {
        Objects.requireNonNull(template, "template");
        rules = rules == null ? List.of() : List.copyOf(rules);
    }
}
