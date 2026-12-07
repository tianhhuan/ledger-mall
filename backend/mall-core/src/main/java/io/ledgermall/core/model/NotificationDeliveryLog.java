package io.ledgermall.core.model;

import io.vertx.core.json.JsonObject;
import java.time.Instant;

/**
 * Audit and retry record for an external notification channel delivery attempt.
 */
public record NotificationDeliveryLog(
        long id,
        String tenantId,
        String eventType,
        String channel,
        String recipientRealm,
        long recipientId,
        String recipientTarget,
        String bizNo,
        String idempotencyKey,
        String title,
        String content,
        JsonObject payloadJson,
        String status,
        String provider,
        int latencyMs,
        String errorCode,
        String errorMessage,
        int retryCount,
        int maxRetries,
        Instant nextRetryAt,
        Instant sentAt,
        Instant createdAt,
        Instant updatedAt
) {
}
