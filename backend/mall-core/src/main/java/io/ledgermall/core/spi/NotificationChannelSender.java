package io.ledgermall.core.spi;

import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;

/**
 * SPI for asynchronous notification delivery channels (e.g. IN_APP, SMS, EMAIL, WEBHOOK).
 */
public interface NotificationChannelSender {

    /**
     * Channel identifier (e.g. {@code IN_APP}, {@code SMS}, {@code EMAIL}, {@code WEBHOOK}).
     */
    String channelCode();

    /**
     * Runtime provider identifier (e.g. {@code INTERNAL}, {@code MOCK}, {@code ALIYUN}, {@code SMTP}, {@code DINGTALK}).
     */
    default String provider() {
        return "INTERNAL";
    }

    /**
     * Whether this channel has sufficient runtime configuration (or runs in sandbox mode).
     */
    default boolean isConfigured() {
        return true;
    }

    /**
     * Whether this channel currently runs in mock/sandbox mode rather than calling an external gateway.
     */
    default boolean isSandboxMode() {
        return false;
    }

    /**
     * Masked endpoint/host hint safe for admin diagnostics (never contains secrets, tokens, or credentials).
     */
    default String maskedEndpoint() {
        return null;
    }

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
