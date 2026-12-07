package io.ledgermall.core.model;

import java.time.Instant;

/**
 * Per-event, per-channel notification template and enablement configuration.
 */
public record NotificationTemplate(
        long id,
        String tenantId,
        String eventType,
        String channel,
        boolean enabled,
        String titleTemplate,
        String contentTemplate,
        String smsTemplateCode,
        String signName,
        String webhookTarget,
        String remark,
        Instant createdAt,
        Instant updatedAt
) {
}
