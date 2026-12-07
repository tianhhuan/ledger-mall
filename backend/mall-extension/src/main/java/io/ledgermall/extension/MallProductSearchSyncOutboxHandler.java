package io.ledgermall.extension;

import io.adminplatform.api.OutboxEvent;
import io.adminplatform.api.OutboxHandler;
import io.ledgermall.core.internal.ProductSearchSupport;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.SearchProductDocument;
import io.ledgermall.core.spi.ProductSearchPort;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import java.util.List;
import java.util.Objects;

/**
 * Outbox consumer for {@code mall.product.search.sync} incremental product index synchronization.
 * Upserts sellable SPUs and deletes off-shelf / unapproved / missing SPUs.
 */
public final class MallProductSearchSyncOutboxHandler implements OutboxHandler {
    private final ProductSearchSupport searchSupport;
    private final ProductSearchPort searchPort;

    public MallProductSearchSyncOutboxHandler(ProductSearchSupport searchSupport, ProductSearchPort searchPort) {
        this.searchSupport = Objects.requireNonNull(searchSupport, "searchSupport");
        this.searchPort = Objects.requireNonNull(searchPort, "searchPort");
    }

    @Override
    public Future<Void> handle(OutboxEvent event) {
        JsonObject payload = event.payload();
        String tenantId = payload.getString("tenantId", MallScope.DEFAULT_TENANT);
        long spuId = payload.getLong("spuId", 0L);
        if (spuId <= 0L) {
            return Future.failedFuture(new IllegalArgumentException(
                    "Missing spuId in product search sync outbox payload for event " + event.id()));
        }
        return searchSupport.loadSearchDocumentsBySpuIds(tenantId, List.of(spuId)).compose(docs -> {
            if (docs.isEmpty()) {
                return searchPort.delete(tenantId, spuId);
            }
            SearchProductDocument doc = docs.getFirst();
            if (doc.isSellable()) {
                return searchPort.upsert(doc);
            }
            return searchPort.delete(tenantId, spuId);
        });
    }
}
