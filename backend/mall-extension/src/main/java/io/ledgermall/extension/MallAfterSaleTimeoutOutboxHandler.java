package io.ledgermall.extension;

import io.adminplatform.api.OutboxEvent;
import io.adminplatform.api.OutboxHandler;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.service.AfterSaleService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import java.util.Objects;

/**
 * Outbox consumer for {@code mall.after_sale.merchant_timeout} delayed merchant review timeout escalation events.
 */
public final class MallAfterSaleTimeoutOutboxHandler implements OutboxHandler {
    private final AfterSaleService afterSaleService;

    public MallAfterSaleTimeoutOutboxHandler(AfterSaleService afterSaleService) {
        this.afterSaleService = Objects.requireNonNull(afterSaleService, "afterSaleService");
    }

    @Override
    public Future<Void> handle(OutboxEvent event) {
        JsonObject payload = event.payload();
        String tenantId = payload.getString("tenantId", MallScope.DEFAULT_TENANT);
        String afterSaleNo = payload.getString("afterSaleNo");
        if (afterSaleNo == null || afterSaleNo.isBlank()) {
            return Future.failedFuture(new IllegalArgumentException(
                    "Missing afterSaleNo in merchant_timeout outbox payload for event " + event.id()));
        }
        MallScope scope = MallScope.system(tenantId);
        return afterSaleService.handleMerchantTimeout(scope, afterSaleNo);
    }
}
