package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record ShippingTemplateRule(long id, String tenantId, long templateId, String regionCode,
                                   long firstUnit, long firstFeeCents, long extraUnit, long extraFeeCents,
                                   Instant createdAt, Instant updatedAt) {
    public ShippingTemplateRule {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(regionCode, "regionCode");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
