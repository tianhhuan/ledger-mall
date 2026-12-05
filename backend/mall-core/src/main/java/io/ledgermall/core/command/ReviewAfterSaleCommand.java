package io.ledgermall.core.command;

import io.ledgermall.core.model.AfterSaleDecision;

public record ReviewAfterSaleCommand(AfterSaleDecision decision, String remark) {}
