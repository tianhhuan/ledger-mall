package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record SeckillActivity(
        long id,
        String tenantId,
        long merchantId,
        String title,
        Instant startAt,
        Instant endAt,
        SeckillActivityStatus status,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public SeckillActivity {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(startAt, "startAt");
        Objects.requireNonNull(endAt, "endAt");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
