package io.ledgermall.extension;

import io.adminplatform.api.OutboxEvent;
import io.adminplatform.api.OutboxHandler;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.service.DistributionService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import java.util.Objects;

/**
 * Outbox handler for T+N delayed thawing of frozen two-level distribution commissions.
 */
final class MallDistributionThawOutboxHandler implements OutboxHandler {
    private final DistributionService distributionService;

    MallDistributionThawOutboxHandler(DistributionService distributionService) {
        this.distributionService = Objects.requireNonNull(distributionService, "distributionService");
    }

    @Override
    public Future<Void> handle(OutboxEvent event) {
        JsonObject payload = event.payload();
        String tenantId = payload.getString("tenantId", MallScope.DEFAULT_TENANT);
        String orderNo = payload.getString("orderNo");
        if (orderNo == null || orderNo.isBlank()) {
            return Future.succeededFuture();
        }
        return distributionService.thawOrderCommission(MallScope.system(tenantId), orderNo);
    }
}
