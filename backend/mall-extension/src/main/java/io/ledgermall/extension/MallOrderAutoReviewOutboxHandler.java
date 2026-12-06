package io.ledgermall.extension;

import io.adminplatform.api.OutboxEvent;
import io.adminplatform.api.OutboxHandler;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.service.ProductReviewService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import java.util.Objects;

/**
 * Outbox consumer for {@code mall.order.auto_review} delayed 5-star default review events.
 */
public final class MallOrderAutoReviewOutboxHandler implements OutboxHandler {
    private final ProductReviewService reviewService;

    public MallOrderAutoReviewOutboxHandler(ProductReviewService reviewService) {
        this.reviewService = Objects.requireNonNull(reviewService, "reviewService");
    }

    @Override
    public Future<Void> handle(OutboxEvent event) {
        JsonObject payload = event.payload();
        String tenantId = payload.getString("tenantId", MallScope.DEFAULT_TENANT);
        String orderNo = payload.getString("orderNo");
        if (orderNo == null || orderNo.isBlank()) {
            return Future.failedFuture(new IllegalArgumentException(
                    "Missing orderNo in auto_review outbox payload for event " + event.id()));
        }
        MallScope scope = MallScope.system(tenantId);
        return reviewService.autoReviewCompletedOrder(scope, orderNo).mapEmpty();
    }
}
