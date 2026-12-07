package io.ledgermall.core.service;

import io.ledgermall.core.internal.DefaultNotificationTemplateService;
import io.ledgermall.core.model.NotificationDeliveryLog;
import io.ledgermall.core.model.NotificationTemplate;
import io.ledgermall.core.model.PageResult;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import java.util.List;
import java.util.Optional;

/**
 * Service for managing multi-channel notification templates and delivery audit/retry logs.
 */
public interface NotificationTemplateService {

    String CHANNEL_IN_APP = "IN_APP";
    String CHANNEL_SMS = "SMS";
    String CHANNEL_EMAIL = "EMAIL";
    String CHANNEL_WEBHOOK = "WEBHOOK";

    String STATUS_PENDING = "PENDING";
    String STATUS_SENT = "SENT";
    String STATUS_FAILED = "FAILED";

    static NotificationTemplateService create(Pool pool) {
        return new DefaultNotificationTemplateService(pool);
    }

    Future<List<NotificationTemplate>> listTemplates(String tenantId, String eventType, String channel);

    Future<Optional<NotificationTemplate>> findTemplate(String tenantId, String eventType, String channel);

    Future<NotificationTemplate> upsertTemplate(
            String tenantId,
            String eventType,
            String channel,
            boolean enabled,
            String titleTemplate,
            String contentTemplate,
            String smsTemplateCode,
            String signName,
            String webhookTarget,
            String remark);

    Future<PageResult<NotificationDeliveryLog>> listDeliveryLogs(
            String tenantId,
            String channel,
            String status,
            String eventType,
            String bizNo,
            int page,
            int pageSize);

    Future<NotificationDeliveryLog> getDeliveryLog(String tenantId, long logId);

    Future<NotificationDeliveryLog> recordDeliverySuccess(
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
            String provider,
            int latencyMs);

    Future<NotificationDeliveryLog> recordDeliveryFailure(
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
            String provider,
            int latencyMs,
            String errorCode,
            String errorMessage,
            boolean retryable);

    Future<List<NotificationDeliveryLog>> findPendingRetries(int limit);

    Future<NotificationDeliveryLog> markRetrySuccess(long logId, int latencyMs, String provider);

    Future<NotificationDeliveryLog> markRetryFailure(
            long logId,
            int latencyMs,
            String provider,
            String errorCode,
            String errorMessage,
            boolean retryable);
}
