package io.ledgermall.core.command;

public record ShippingTemplateRuleSpec(String regionCode, long firstUnit, long firstFeeCents,
                                       long extraUnit, long extraFeeCents) {}
