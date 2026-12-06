package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Standard product guarantee service badge definition.
 */
public record GuaranteeService(
        long id,
        String tenantId,
        String serviceCode,
        String name,
        String description,
        String icon,
        int sortOrder,
        GuaranteeServiceStatus status,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public GuaranteeService {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(serviceCode, "serviceCode");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
