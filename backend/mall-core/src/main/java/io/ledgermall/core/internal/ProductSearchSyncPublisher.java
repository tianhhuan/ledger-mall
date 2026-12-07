package io.ledgermall.core.internal;

import io.ledgermall.core.spi.MallOutboxPort;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Shared helper for publishing incremental product search sync events to {@code sys_outbox_event}.
 */
public final class ProductSearchSyncPublisher {
    public static final String TOPIC_PRODUCT_SEARCH_SYNC = "mall.product.search.sync";
    private static final AtomicLong SEQ = new AtomicLong();

    private ProductSearchSyncPublisher() {}

    public static Future<Void> publish(MallOutboxPort outboxPort, SqlConnection conn, String tenantId, long spuId) {
        if (outboxPort == null || spuId <= 0L) {
            return Future.succeededFuture();
        }
        Instant now = Instant.now();
        String bizKey = "SPU_SYNC:" + tenantId + ":" + spuId + ":" + now.toEpochMilli() + ":" + SEQ.incrementAndGet();
        String payload = new JsonObject()
                .put("tenantId", tenantId)
                .put("spuId", spuId)
                .encode();
        return outboxPort.publish(conn, TOPIC_PRODUCT_SEARCH_SYNC, bizKey, payload, now).mapEmpty();
    }
}
