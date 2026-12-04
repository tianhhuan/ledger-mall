package io.ledgermall.core.model;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import java.time.Instant;
import java.util.Objects;

/**
 * Hierarchical product category (max depth 3, materialized path).
 */
public record Category(
        long id,
        String tenantId,
        long parentId,
        String categoryCode,
        String name,
        int level,
        String path,
        int sortOrder,
        CategoryStatus status,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public Category {
        if (id <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "id", "id must be positive");
        Objects.requireNonNull(tenantId, "tenantId");
        if (parentId < 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "parentId", "parentId must be >= 0");
        Objects.requireNonNull(categoryCode, "categoryCode");
        Objects.requireNonNull(name, "name");
        if (level < 1 || level > 3) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "level", "category level must be between 1 and 3");
        }
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(status, "status");
        if (version < 1) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "version", "version must be >= 1");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
