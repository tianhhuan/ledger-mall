package io.ledgermall.core.spi;

import io.vertx.core.Future;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;

/**
 * Minimal outbox port isolating mall-core from core-persistence.
 */
public interface MallOutboxPort {
    Future<Long> publish(SqlConnection conn, String topic, String bizKey, String payloadJson, Instant availableAt);
}
