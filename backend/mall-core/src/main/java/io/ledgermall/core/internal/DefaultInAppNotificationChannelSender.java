package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.spi.NotificationChannelSender;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Tuple;
import java.util.Objects;
import java.util.Set;

/**
 * Built-in {@code IN_APP} notification channel sender backed by {@code mall_notification_message}.
 */
public final class DefaultInAppNotificationChannelSender implements NotificationChannelSender {

    public static final String CHANNEL_IN_APP = "IN_APP";
    private static final Set<String> VALID_REALMS = Set.of("mall", "merchant", "admin");

    private final Pool pool;

    public DefaultInAppNotificationChannelSender(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    @Override
    public String channelCode() {
        return CHANNEL_IN_APP;
    }

    @Override
    public Future<Void> send(NotificationDispatchCommand command) {
        if (command == null) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "command", "command is required"));
        }
        String tenantId = normalizeRequired(command.tenantId(), "tenantId", 64);
        String realm = normalizeRequired(command.recipientRealm(), "recipientRealm", 16);
        if (!VALID_REALMS.contains(realm)) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "recipientRealm", "Unsupported recipientRealm: " + realm));
        }
        if (command.recipientId() <= 0L) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "recipientId", "recipientId must be positive"));
        }
        String eventType = normalizeRequired(command.eventType(), "eventType", 64);
        String bizNo = normalizeRequired(command.bizNo(), "bizNo", 128);
        String title = normalizeRequired(command.title(), "title", 200);
        String content = normalizeRequired(command.content(), "content", 1000);
        String idempotencyKey = normalizeRequired(command.idempotencyKey(), "idempotencyKey", 160);
        String payloadJson = command.payloadJson() == null ? null : command.payloadJson().encode();

        return pool.preparedQuery("""
                        INSERT IGNORE INTO mall_notification_message (
                            tenant_id, recipient_realm, recipient_id, event_type, biz_no,
                            title, content, payload_json, idempotency_key, read_at, created_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, UTC_TIMESTAMP(3))
                        """)
                .execute(Tuple.from(new Object[]{
                        tenantId, realm, command.recipientId(), eventType, bizNo,
                        title, content, payloadJson, idempotencyKey
                }))
                .mapEmpty();
    }

    private static String normalizeRequired(String value, String field, int maxLen) {
        if (value == null || value.isBlank()) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, field, field + " is required");
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }
}
