package io.ledgermall.core.command;

import io.ledgermall.core.model.AfterSaleDecision;

public record ArbitrateAfterSaleCommand(AfterSaleDecision decision, String remark) {}
