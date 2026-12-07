package io.ledgermall.core.spi;

import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;

/**
 * SPI for asynchronous notification delivery channels (e.g. IN_APP, SMS, EMAIL, WEBHOOK).
 */
public interface NotificationChannelSender {

    /**
     * Channel identifier (e.g. {@code IN_APP}).
     */
    String channelCode();

    /**
     * Dispatches a single notification message idempotently.
     */
    Future<Void> send(NotificationDispatchCommand command);

    record NotificationDispatchCommand(
            String tenantId,
            String recipientRealm,
            long recipientId,
            String eventType,
            String bizNo,
            String title,
            String content,
            JsonObject payloadJson,
            String idempotencyKey
    ) {
    }
}
