package io.ledgermall.core.internal;

import static io.ledgermall.core.internal.MallSql.checked;
import static io.ledgermall.core.internal.MallSql.first;
import static io.ledgermall.core.internal.MallSql.query;
import static io.ledgermall.core.internal.MallSql.require;
import static io.ledgermall.core.internal.MallSql.requireNonBlank;
import static io.ledgermall.core.internal.MallSql.rows;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.NotificationDeliveryLog;
import io.ledgermall.core.model.NotificationTemplate;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.service.NotificationService;
import io.ledgermall.core.service.NotificationTemplateService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Default MySQL-backed {@link NotificationTemplateService}.
 */
public final class DefaultNotificationTemplateService implements NotificationTemplateService {

    private static final Set<String> VALID_CHANNELS = Set.of(
            CHANNEL_IN_APP, CHANNEL_SMS, CHANNEL_EMAIL, CHANNEL_WEBHOOK);
    private static final Set<String> VALID_REALMS = Set.of(
            NotificationService.REALM_MALL,
            NotificationService.REALM_MERCHANT,
            NotificationService.REALM_ADMIN);
    private static final Set<String> VALID_STATUSES = Set.of(
            STATUS_PENDING, STATUS_SENT, STATUS_FAILED);

    private static final int DEFAULT_MAX_RETRIES = 3;
    private static final int BASE_BACKOFF_SECONDS = 30;
    private static final int MAX_BACKOFF_SECONDS = 3600;

    private final Pool pool;

    public DefaultNotificationTemplateService(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    @Override
    public Future<List<NotificationTemplate>> listTemplates(String tenantId, String eventType, String channel) {
        return checked(() -> {
            String normTenant = requireTenant(tenantId);
            String normEvent = normalizeOptional(eventType, "eventType", 64);
            String normChannel = normalizeOptionalChannel(channel);
            StringBuilder sql = new StringBuilder("""
                    SELECT id, tenant_id, event_type, channel, enabled, title_template, content_template,
                           sms_template_code, sign_name, webhook_target, remark, created_at, updated_at
                    FROM mall_notification_template
                    WHERE tenant_id = ?
                    """);
            List<Object> args = new ArrayList<>();
            args.add(normTenant);
            if (normEvent != null) {
                sql.append(" AND event_type = ?");
                args.add(normEvent);
            }
            if (normChannel != null) {
                sql.append(" AND channel = ?");
                args.add(normChannel);
            }
            sql.append(" ORDER BY event_type ASC, FIELD(channel, 'IN_APP', 'SMS', 'EMAIL', 'WEBHOOK'), id ASC");
            return query(pool, sql.toString(), args.toArray())
                    .map(rs -> rows(rs, DefaultNotificationTemplateService::mapTemplate));
        });
    }

    @Override
    public Future<Optional<NotificationTemplate>> findTemplate(String tenantId, String eventType, String channel) {
        return checked(() -> {
            String normTenant = requireTenant(tenantId);
            String normEvent = requireNonBlank(eventType, "eventType", 64);
            String normChannel = requireChannel(channel);
            return first(pool, """
                            SELECT id, tenant_id, event_type, channel, enabled, title_template, content_template,
                                   sms_template_code, sign_name, webhook_target, remark, created_at, updated_at
                            FROM mall_notification_template
                            WHERE tenant_id = ? AND event_type = ? AND channel = ?
                            LIMIT 1
                            """, normTenant, normEvent, normChannel)
                    .map(row -> row == null ? Optional.empty() : Optional.of(mapTemplate(row)));
        });
    }

    @Override
    public Future<NotificationTemplate> upsertTemplate(
            String tenantId,
            String eventType,
            String channel,
            boolean enabled,
            String titleTemplate,
            String contentTemplate,
            String smsTemplateCode,
            String signName,
            String webhookTarget,
            String remark) {
        return checked(() -> {
            String normTenant = requireTenant(tenantId);
            String normEvent = requireNonBlank(eventType, "eventType", 64);
            String normChannel = requireChannel(channel);
            String normTitle = requireNonBlank(titleTemplate, "titleTemplate", 200);
            String normContent = requireNonBlank(contentTemplate, "contentTemplate", 1000);
            String normSmsCode = normalizeOptional(smsTemplateCode, "smsTemplateCode", 128);
            String normSign = normalizeOptional(signName, "signName", 64);
            String normWebhookTarget = normalizeOptional(webhookTarget, "webhookTarget", 32);
            String normRemark = normalizeOptional(remark, "remark", 255);

            return query(pool, """
                            INSERT INTO mall_notification_template (
                                tenant_id, event_type, channel, enabled, title_template, content_template,
                                sms_template_code, sign_name, webhook_target, remark, created_at, updated_at
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                            ON DUPLICATE KEY UPDATE
                                enabled = VALUES(enabled),
                                title_template = VALUES(title_template),
                                content_template = VALUES(content_template),
                                sms_template_code = VALUES(sms_template_code),
                                sign_name = VALUES(sign_name),
                                webhook_target = VALUES(webhook_target),
                                remark = VALUES(remark),
                                updated_at = UTC_TIMESTAMP(3)
                            """,
                    normTenant, normEvent, normChannel, enabled, normTitle, normContent,
                    normSmsCode, normSign, normWebhookTarget, normRemark)
                    .compose(ignored -> findTemplate(normTenant, normEvent, normChannel))
                    .map(opt -> opt.orElseThrow(() -> new MallException(
                            MallErrorCode.NOTIFICATION_NOT_FOUND, "template", "Failed to reload notification template")));
        });
    }

    @Override
    public Future<PageResult<NotificationDeliveryLog>> listDeliveryLogs(
            String tenantId,
            String channel,
            String status,
            String eventType,
            String bizNo,
            int page,
            int pageSize) {
        return checked(() -> {
            String normTenant = requireTenant(tenantId);
            String normChannel = normalizeOptionalChannel(channel);
            String normStatus = normalizeOptionalStatus(status);
            String normEvent = normalizeOptional(eventType, "eventType", 64);
            String normBizNo = normalizeOptional(bizNo, "bizNo", 128);
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");

            StringBuilder where = new StringBuilder("WHERE tenant_id = ?");
            List<Object> args = new ArrayList<>();
            args.add(normTenant);
            if (normChannel != null) {
                where.append(" AND channel = ?");
                args.add(normChannel);
            }
            if (normStatus != null) {
                where.append(" AND status = ?");
                args.add(normStatus);
            }
            if (normEvent != null) {
                where.append(" AND event_type = ?");
                args.add(normEvent);
            }
            if (normBizNo != null) {
                where.append(" AND biz_no = ?");
                args.add(normBizNo);
            }

            Object[] countArgs = args.toArray();
            return first(pool, "SELECT COUNT(*) AS cnt FROM mall_notification_delivery_log " + where, countArgs)
                    .compose(countRow -> {
                        long total = countRow == null ? 0L : countRow.getLong("cnt");
                        if (total == 0L) {
                            return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                        }
                        int offset = (page - 1) * pageSize;
                        List<Object> listArgs = new ArrayList<>(args);
                        listArgs.add(pageSize);
                        listArgs.add(offset);
                        return query(pool, """
                                        SELECT id, tenant_id, event_type, channel, recipient_realm, recipient_id,
                                               recipient_target, biz_no, idempotency_key, title, content, payload_json,
                                               status, provider, latency_ms, error_code, error_message,
                                               retry_count, max_retries, next_retry_at, sent_at, created_at, updated_at
                                        FROM mall_notification_delivery_log
                                        """ + where + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
                                listArgs.toArray())
                                .map(rs -> new PageResult<>(
                                        rows(rs, DefaultNotificationTemplateService::mapDeliveryLog),
                                        total, page, pageSize));
                    });
        });
    }

    @Override
    public Future<NotificationDeliveryLog> getDeliveryLog(String tenantId, long logId) {
        return checked(() -> {
            String normTenant = requireTenant(tenantId);
            require(logId > 0L, "logId", "logId must be positive");
            return first(pool, """
                            SELECT id, tenant_id, event_type, channel, recipient_realm, recipient_id,
                                   recipient_target, biz_no, idempotency_key, title, content, payload_json,
                                   status, provider, latency_ms, error_code, error_message,
                                   retry_count, max_retries, next_retry_at, sent_at, created_at, updated_at
                            FROM mall_notification_delivery_log
                            WHERE tenant_id = ? AND id = ?
                            LIMIT 1
                            """, normTenant, logId)
                    .map(row -> {
                        if (row == null) {
                            throw new MallException(
                                    MallErrorCode.NOTIFICATION_NOT_FOUND, "logId", "Notification delivery log not found: " + logId);
                        }
                        return mapDeliveryLog(row);
                    });
        });
    }

    @Override
    public Future<NotificationDeliveryLog> recordDeliverySuccess(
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
            int latencyMs) {
        return checked(() -> {
            String normTenant = requireTenant(tenantId);
            String normEvent = requireNonBlank(eventType, "eventType", 64);
            String normChannel = requireChannel(channel);
            String normRealm = requireRealm(recipientRealm);
            require(recipientId > 0L, "recipientId", "recipientId must be positive");
            String normTarget = truncateOptional(recipientTarget, 255);
            String normBizNo = requireNonBlank(bizNo, "bizNo", 128);
            String normIdem = requireNonBlank(idempotencyKey, "idempotencyKey", 160);
            String normTitle = truncateRequired(title, "title", 200);
            String normContent = truncateRequired(content, "content", 1000);
            String normProvider = requireNonBlank(provider, "provider", 32);
            int safeLatency = Math.max(0, latencyMs);
            String payloadStr = payloadJson == null ? null : payloadJson.encode();

            return query(pool, """
                            INSERT INTO mall_notification_delivery_log (
                                tenant_id, event_type, channel, recipient_realm, recipient_id, recipient_target,
                                biz_no, idempotency_key, title, content, payload_json, status, provider,
                                latency_ms, error_code, error_message, retry_count, max_retries,
                                next_retry_at, sent_at, created_at, updated_at
                            ) VALUES (
                                ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'SENT', ?, ?, NULL, NULL, 0, ?,
                                NULL, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
                            )
                            ON DUPLICATE KEY UPDATE
                                status = IF(status = 'SENT', status, 'SENT'),
                                provider = VALUES(provider),
                                latency_ms = VALUES(latency_ms),
                                error_code = NULL,
                                error_message = NULL,
                                next_retry_at = NULL,
                                sent_at = COALESCE(sent_at, UTC_TIMESTAMP(3)),
                                updated_at = UTC_TIMESTAMP(3)
                            """,
                    normTenant, normEvent, normChannel, normRealm, recipientId, normTarget,
                    normBizNo, normIdem, normTitle, normContent, payloadStr, normProvider,
                    safeLatency, DEFAULT_MAX_RETRIES)
                    .compose(ignored -> findByIdempotencyKey(normTenant, normChannel, normIdem));
        });
    }

    @Override
    public Future<NotificationDeliveryLog> recordDeliveryFailure(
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
            boolean retryable) {
        return checked(() -> {
            String normTenant = requireTenant(tenantId);
            String normEvent = requireNonBlank(eventType, "eventType", 64);
            String normChannel = requireChannel(channel);
            String normRealm = requireRealm(recipientRealm);
            require(recipientId > 0L, "recipientId", "recipientId must be positive");
            String normTarget = truncateOptional(recipientTarget, 255);
            String normBizNo = requireNonBlank(bizNo, "bizNo", 128);
            String normIdem = requireNonBlank(idempotencyKey, "idempotencyKey", 160);
            String normTitle = truncateRequired(title, "title", 200);
            String normContent = truncateRequired(content, "content", 1000);
            String normProvider = requireNonBlank(provider, "provider", 32);
            int safeLatency = Math.max(0, latencyMs);
            String normErrorCode = truncateOptional(errorCode, 64);
            String normErrorMsg = truncateOptional(errorMessage, 512);
            String payloadStr = payloadJson == null ? null : payloadJson.encode();
            int backoffSec = retryable ? BASE_BACKOFF_SECONDS : 0;

            return query(pool, """
                            INSERT INTO mall_notification_delivery_log (
                                tenant_id, event_type, channel, recipient_realm, recipient_id, recipient_target,
                                biz_no, idempotency_key, title, content, payload_json, status, provider,
                                latency_ms, error_code, error_message, retry_count, max_retries,
                                next_retry_at, sent_at, created_at, updated_at
                            ) VALUES (
                                ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'FAILED', ?, ?, ?, ?, 0, ?,
                                IF(? > 0, DATE_ADD(UTC_TIMESTAMP(3), INTERVAL ? SECOND), NULL),
                                NULL, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
                            )
                            ON DUPLICATE KEY UPDATE
                                status = IF(status = 'SENT', status, 'FAILED'),
                                provider = IF(status = 'SENT', provider, VALUES(provider)),
                                latency_ms = IF(status = 'SENT', latency_ms, VALUES(latency_ms)),
                                error_code = IF(status = 'SENT', error_code, VALUES(error_code)),
                                error_message = IF(status = 'SENT', error_message, VALUES(error_message)),
                                next_retry_at = IF(status = 'SENT', next_retry_at, VALUES(next_retry_at)),
                                updated_at = UTC_TIMESTAMP(3)
                            """,
                    normTenant, normEvent, normChannel, normRealm, recipientId, normTarget,
                    normBizNo, normIdem, normTitle, normContent, payloadStr, normProvider,
                    safeLatency, normErrorCode, normErrorMsg, DEFAULT_MAX_RETRIES,
                    backoffSec, backoffSec)
                    .compose(ignored -> findByIdempotencyKey(normTenant, normChannel, normIdem));
        });
    }

    @Override
    public Future<List<NotificationDeliveryLog>> findPendingRetries(int limit) {
        return checked(() -> {
            int safeLimit = Math.max(1, Math.min(limit, 100));
            return query(pool, """
                            SELECT id, tenant_id, event_type, channel, recipient_realm, recipient_id,
                                   recipient_target, biz_no, idempotency_key, title, content, payload_json,
                                   status, provider, latency_ms, error_code, error_message,
                                   retry_count, max_retries, next_retry_at, sent_at, created_at, updated_at
                            FROM mall_notification_delivery_log
                            WHERE status = 'FAILED'
                              AND retry_count < max_retries
                              AND next_retry_at IS NOT NULL
                              AND next_retry_at <= UTC_TIMESTAMP(3)
                            ORDER BY next_retry_at ASC, id ASC
                            LIMIT ?
                            """, safeLimit)
                    .map(rs -> rows(rs, DefaultNotificationTemplateService::mapDeliveryLog));
        });
    }

    @Override
    public Future<NotificationDeliveryLog> markRetrySuccess(long logId, int latencyMs, String provider) {
        return checked(() -> {
            require(logId > 0L, "logId", "logId must be positive");
            String normProvider = requireNonBlank(provider, "provider", 32);
            int safeLatency = Math.max(0, latencyMs);
            return query(pool, """
                            UPDATE mall_notification_delivery_log
                            SET status = 'SENT',
                                provider = ?,
                                latency_ms = ?,
                                error_code = NULL,
                                error_message = NULL,
                                retry_count = retry_count + 1,
                                next_retry_at = NULL,
                                sent_at = UTC_TIMESTAMP(3),
                                updated_at = UTC_TIMESTAMP(3)
                            WHERE id = ?
                            """, normProvider, safeLatency, logId)
                    .compose(ignored -> getDeliveryLogById(logId));
        });
    }

    @Override
    public Future<NotificationDeliveryLog> markRetryFailure(
            long logId,
            int latencyMs,
            String provider,
            String errorCode,
            String errorMessage,
            boolean retryable) {
        return checked(() -> {
            require(logId > 0L, "logId", "logId must be positive");
            String normProvider = requireNonBlank(provider, "provider", 32);
            int safeLatency = Math.max(0, latencyMs);
            String normErrorCode = truncateOptional(errorCode, 64);
            String normErrorMsg = truncateOptional(errorMessage, 512);
            return query(pool, """
                            UPDATE mall_notification_delivery_log
                            SET status = 'FAILED',
                                provider = ?,
                                latency_ms = ?,
                                error_code = ?,
                                error_message = ?,
                                retry_count = retry_count + 1,
                                next_retry_at = IF(
                                    ? AND (retry_count + 1) < max_retries,
                                    DATE_ADD(UTC_TIMESTAMP(3), INTERVAL LEAST(?, ? * POW(2, retry_count)) SECOND),
                                    NULL
                                ),
                                updated_at = UTC_TIMESTAMP(3)
                            WHERE id = ?
                            """,
                    normProvider, safeLatency, normErrorCode, normErrorMsg,
                    retryable, MAX_BACKOFF_SECONDS, BASE_BACKOFF_SECONDS, logId)
                    .compose(ignored -> getDeliveryLogById(logId));
        });
    }

    private Future<NotificationDeliveryLog> findByIdempotencyKey(
            String tenantId, String channel, String idempotencyKey) {
        return first(pool, """
                        SELECT id, tenant_id, event_type, channel, recipient_realm, recipient_id,
                               recipient_target, biz_no, idempotency_key, title, content, payload_json,
                               status, provider, latency_ms, error_code, error_message,
                               retry_count, max_retries, next_retry_at, sent_at, created_at, updated_at
                        FROM mall_notification_delivery_log
                        WHERE tenant_id = ? AND channel = ? AND idempotency_key = ?
                        LIMIT 1
                        """, tenantId, channel, idempotencyKey)
                .map(row -> {
                    if (row == null) {
                        throw new MallException(
                                MallErrorCode.NOTIFICATION_NOT_FOUND, "deliveryLog", "Failed to load delivery log");
                    }
                    return mapDeliveryLog(row);
                });
    }

    private Future<NotificationDeliveryLog> getDeliveryLogById(long logId) {
        return first(pool, """
                        SELECT id, tenant_id, event_type, channel, recipient_realm, recipient_id,
                               recipient_target, biz_no, idempotency_key, title, content, payload_json,
                               status, provider, latency_ms, error_code, error_message,
                               retry_count, max_retries, next_retry_at, sent_at, created_at, updated_at
                        FROM mall_notification_delivery_log
                        WHERE id = ?
                        LIMIT 1
                        """, logId)
                .map(row -> {
                    if (row == null) {
                        throw new MallException(
                                MallErrorCode.NOTIFICATION_NOT_FOUND, "logId", "Notification delivery log not found: " + logId);
                    }
                    return mapDeliveryLog(row);
                });
    }

    private static String requireTenant(String tenantId) {
        return requireNonBlank(tenantId, "tenantId", 64);
    }

    private static String requireChannel(String channel) {
        String norm = requireNonBlank(channel, "channel", 16).toUpperCase(Locale.ROOT);
        require(VALID_CHANNELS.contains(norm), "channel", "Unsupported notification channel: " + norm);
        return norm;
    }

    private static String normalizeOptionalChannel(String channel) {
        if (channel == null || channel.isBlank()) {
            return null;
        }
        return requireChannel(channel);
    }

    private static String normalizeOptionalStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String norm = status.trim().toUpperCase(Locale.ROOT);
        require(VALID_STATUSES.contains(norm), "status", "Unsupported delivery status: " + norm);
        return norm;
    }

    private static String requireRealm(String realm) {
        String norm = requireNonBlank(realm, "recipientRealm", 16);
        require(VALID_REALMS.contains(norm), "recipientRealm", "Unsupported recipientRealm: " + norm);
        return norm;
    }

    private static String normalizeOptional(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        require(trimmed.length() <= maxLength, field, field + " exceeds max length " + maxLength);
        return trimmed;
    }

    private static String truncateOptional(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }

    private static String truncateRequired(String value, String field, int maxLength) {
        String trimmed = requireNonBlank(value, field, Math.max(maxLength, value == null ? 0 : value.trim().length()));
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }

    private static NotificationTemplate mapTemplate(Row row) {
        return new NotificationTemplate(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("event_type"),
                row.getString("channel"),
                row.getBoolean("enabled"),
                row.getString("title_template"),
                row.getString("content_template"),
                row.getString("sms_template_code"),
                row.getString("sign_name"),
                row.getString("webhook_target"),
                row.getString("remark"),
                toInstant(row.getLocalDateTime("created_at")),
                toInstant(row.getLocalDateTime("updated_at")));
    }

    private static NotificationDeliveryLog mapDeliveryLog(Row row) {
        Object rawPayload = row.getValue("payload_json");
        JsonObject payload = null;
        if (rawPayload instanceof JsonObject jo) {
            payload = jo;
        } else if (rawPayload instanceof String s && !s.isBlank()) {
            payload = new JsonObject(s);
        }
        return new NotificationDeliveryLog(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("event_type"),
                row.getString("channel"),
                row.getString("recipient_realm"),
                row.getLong("recipient_id"),
                row.getString("recipient_target"),
                row.getString("biz_no"),
                row.getString("idempotency_key"),
                row.getString("title"),
                row.getString("content"),
                payload,
                row.getString("status"),
                row.getString("provider"),
                row.getInteger("latency_ms"),
                row.getString("error_code"),
                row.getString("error_message"),
                row.getInteger("retry_count"),
                row.getInteger("max_retries"),
                toInstant(row.getLocalDateTime("next_retry_at")),
                toInstant(row.getLocalDateTime("sent_at")),
                toInstant(row.getLocalDateTime("created_at")),
                toInstant(row.getLocalDateTime("updated_at")));
    }

    private static Instant toInstant(LocalDateTime ldt) {
        return ldt == null ? null : ldt.toInstant(ZoneOffset.UTC);
    }
}
