package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record AfterSaleLog(long id, String tenantId, long afterSaleId, String afterSaleNo,
                           AfterSaleStatus fromStatus, AfterSaleStatus toStatus, String action,
                           AfterSaleActorType actorType, Long actorId, String remark, Instant createdAt) {
    public AfterSaleLog {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(afterSaleNo, "afterSaleNo");
        Objects.requireNonNull(toStatus, "toStatus");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(actorType, "actorType");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
