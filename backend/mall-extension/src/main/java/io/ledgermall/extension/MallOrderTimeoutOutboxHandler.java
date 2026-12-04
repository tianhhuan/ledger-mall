package io.ledgermall.extension;

import io.adminplatform.api.OutboxEvent;
import io.adminplatform.api.OutboxHandler;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.service.OrderService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import java.util.Objects;

/**
 * Outbox consumer for {@code mall.order.timeout_close} delayed payment timeout close events.
 */
public final class MallOrderTimeoutOutboxHandler implements OutboxHandler {
    private final OrderService orderService;

    public MallOrderTimeoutOutboxHandler(OrderService orderService) {
        this.orderService = Objects.requireNonNull(orderService, "orderService");
    }

    @Override
    public Future<Void> handle(OutboxEvent event) {
        JsonObject payload = event.payload();
        String tenantId = payload.getString("tenantId", MallScope.DEFAULT_TENANT);
        String payOrderNo = payload.getString("payOrderNo");
        if (payOrderNo == null || payOrderNo.isBlank()) {
            return Future.failedFuture(new IllegalArgumentException(
                    "Missing payOrderNo in timeout_close outbox payload for event " + event.id()));
        }
        MallScope scope = MallScope.system(tenantId);
        return orderService.timeoutClosePayOrder(scope, payOrderNo).mapEmpty();
    }
}
