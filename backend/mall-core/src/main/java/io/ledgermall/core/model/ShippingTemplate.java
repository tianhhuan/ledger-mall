package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record ShippingTemplate(long id, String tenantId, long merchantId, String templateCode, String name,
                               ShippingChargeType chargeType, long freeThresholdCents,
                               ShippingTemplateStatus status, long version, Instant createdAt, Instant updatedAt) {
    public ShippingTemplate {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(templateCode, "templateCode");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(chargeType, "chargeType");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
