package io.ledgermall.core.model;

import io.vertx.core.json.JsonObject;
import java.time.Instant;

/**
 * Persisted in-app notification message scoped by tenant, realm, and recipient.
 */
public record NotificationMessage(
        long id,
        String tenantId,
        String recipientRealm,
        long recipientId,
        String eventType,
        String bizNo,
        String title,
        String content,
        JsonObject payload,
        boolean read,
        Instant readAt,
        Instant createdAt
) {
}
