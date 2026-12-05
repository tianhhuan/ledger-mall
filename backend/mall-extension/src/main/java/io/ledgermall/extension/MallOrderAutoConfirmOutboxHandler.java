package io.ledgermall.extension;

import io.adminplatform.api.OutboxEvent;
import io.adminplatform.api.OutboxHandler;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.service.OrderService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import java.util.Objects;

/**
 * Outbox consumer for {@code mall.order.auto_confirm} delayed shipment auto-confirmation events.
 */
public final class MallOrderAutoConfirmOutboxHandler implements OutboxHandler {
    private final OrderService orderService;

    public MallOrderAutoConfirmOutboxHandler(OrderService orderService) {
        this.orderService = Objects.requireNonNull(orderService, "orderService");
    }

    @Override
    public Future<Void> handle(OutboxEvent event) {
        JsonObject payload = event.payload();
        String tenantId = payload.getString("tenantId", MallScope.DEFAULT_TENANT);
        String orderNo = payload.getString("orderNo");
        if (orderNo == null || orderNo.isBlank()) {
            return Future.failedFuture(new IllegalArgumentException(
                    "Missing orderNo in auto_confirm outbox payload for event " + event.id()));
        }
        MallScope scope = MallScope.system(tenantId);
        return orderService.autoConfirmOrder(scope, orderNo);
    }
}
