package io.ledgermall.core.command;

import io.ledgermall.core.model.AuditDecision;

public record AuditSpuCommand(long spuId, AuditDecision decision, String auditRemark, boolean autoOnSale) {}
