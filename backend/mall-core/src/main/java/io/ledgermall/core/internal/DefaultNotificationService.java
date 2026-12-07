package io.ledgermall.core.internal;

import static io.ledgermall.core.internal.MallSql.checked;
import static io.ledgermall.core.internal.MallSql.first;
import static io.ledgermall.core.internal.MallSql.query;
import static io.ledgermall.core.internal.MallSql.require;
import static io.ledgermall.core.internal.MallSql.requireNonBlank;
import static io.ledgermall.core.internal.MallSql.rows;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.NotificationMessage;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.service.NotificationService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Default {@link NotificationService} enforcing strict tenant + realm + recipientId isolation.
 */
public final class DefaultNotificationService implements NotificationService {

    private static final Set<String> VALID_REALMS = Set.of(REALM_MALL, REALM_MERCHANT, REALM_ADMIN);

    private final Pool pool;

    public DefaultNotificationService(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    @Override
    public Future<Long> countUnread(String tenantId, String recipientRealm, long recipientId) {
        return checked(() -> {
            String normTenant = requireTenant(tenantId);
            String normRealm = requireRealm(recipientRealm);
            require(recipientId > 0L, "recipientId", "recipientId must be positive");
            return first(pool, """
                            SELECT COUNT(*) AS cnt
                            FROM mall_notification_message
                            WHERE tenant_id = ? AND recipient_realm = ? AND recipient_id = ? AND read_at IS NULL
                            """, normTenant, normRealm, recipientId)
                    .map(row -> row == null ? 0L : row.getLong("cnt"));
        });
    }

    @Override
    public Future<PageResult<NotificationMessage>> listMessages(
            String tenantId,
            String recipientRealm,
            long recipientId,
            Boolean unreadOnly,
            String eventType,
            int page,
            int pageSize) {
        return checked(() -> {
            String normTenant = requireTenant(tenantId);
            String normRealm = requireRealm(recipientRealm);
            require(recipientId > 0L, "recipientId", "recipientId must be positive");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            String normEventType = normalizeOptional(eventType, "eventType", 64);

            StringBuilder where = new StringBuilder(
                    "WHERE tenant_id = ? AND recipient_realm = ? AND recipient_id = ?");
            List<Object> args = new ArrayList<>();
            args.add(normTenant);
            args.add(normRealm);
            args.add(recipientId);

            if (Boolean.TRUE.equals(unreadOnly)) {
                where.append(" AND read_at IS NULL");
            } else if (Boolean.FALSE.equals(unreadOnly)) {
                where.append(" AND read_at IS NOT NULL");
            }
            if (normEventType != null) {
                where.append(" AND event_type = ?");
                args.add(normEventType);
            }

            Object[] countArgs = args.toArray();
            return first(pool, "SELECT COUNT(*) AS cnt FROM mall_notification_message " + where, countArgs)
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
                                        SELECT id, tenant_id, recipient_realm, recipient_id, event_type, biz_no,
                                               title, content, payload_json, read_at, created_at
                                        FROM mall_notification_message
                                        """ + where + " ORDER BY id DESC LIMIT ? OFFSET ?", listArgs.toArray())
                                .map(rs -> new PageResult<>(rows(rs, DefaultNotificationService::mapRow),
                                        total, page, pageSize));
                    });
        });
    }

    @Override
    public Future<NotificationMessage> markRead(
            String tenantId,
            String recipientRealm,
            long recipientId,
            long notificationId) {
        return checked(() -> {
            String normTenant = requireTenant(tenantId);
            String normRealm = requireRealm(recipientRealm);
            require(recipientId > 0L, "recipientId", "recipientId must be positive");
            require(notificationId > 0L, "notificationId", "notificationId must be positive");

            return pool.withTransaction(conn -> first(conn, """
                            SELECT id, tenant_id, recipient_realm, recipient_id, event_type, biz_no,
                                   title, content, payload_json, read_at, created_at
                            FROM mall_notification_message
                            WHERE id = ? AND tenant_id = ? AND recipient_realm = ? AND recipient_id = ?
                            FOR UPDATE
                            """, notificationId, normTenant, normRealm, recipientId)
                    .compose(row -> {
                        if (row == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.NOTIFICATION_NOT_FOUND, "notificationId",
                                    "Notification not found: " + notificationId));
                        }
                        if (row.getLocalDateTime("read_at") != null) {
                            return Future.succeededFuture(mapRow(row));
                        }
                        return query(conn, """
                                        UPDATE mall_notification_message
                                        SET read_at = UTC_TIMESTAMP(3)
                                        WHERE id = ? AND tenant_id = ? AND recipient_realm = ? AND recipient_id = ?
                                          AND read_at IS NULL
                                        """, notificationId, normTenant, normRealm, recipientId)
                                .compose(ignored -> first(conn, """
                                                SELECT id, tenant_id, recipient_realm, recipient_id, event_type, biz_no,
                                                       title, content, payload_json, read_at, created_at
                                                FROM mall_notification_message
                                                WHERE id = ? AND tenant_id = ? AND recipient_realm = ? AND recipient_id = ?
                                                """, notificationId, normTenant, normRealm, recipientId))
                                .map(DefaultNotificationService::mapRow);
                    }));
        });
    }

    @Override
    public Future<Long> markAllRead(
            String tenantId,
            String recipientRealm,
            long recipientId,
            String eventType) {
        return checked(() -> {
            String normTenant = requireTenant(tenantId);
            String normRealm = requireRealm(recipientRealm);
            require(recipientId > 0L, "recipientId", "recipientId must be positive");
            String normEventType = normalizeOptional(eventType, "eventType", 64);

            if (normEventType == null) {
                return query(pool, """
                                UPDATE mall_notification_message
                                SET read_at = UTC_TIMESTAMP(3)
                                WHERE tenant_id = ? AND recipient_realm = ? AND recipient_id = ? AND read_at IS NULL
                                """, normTenant, normRealm, recipientId)
                        .map(rs -> (long) rs.rowCount());
            }
            return query(pool, """
                            UPDATE mall_notification_message
                            SET read_at = UTC_TIMESTAMP(3)
                            WHERE tenant_id = ? AND recipient_realm = ? AND recipient_id = ?
                              AND event_type = ? AND read_at IS NULL
                            """, normTenant, normRealm, recipientId, normEventType)
                    .map(rs -> (long) rs.rowCount());
        });
    }

    private static String normalizeOptional(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        require(trimmed.length() <= maxLength, field, field + " exceeds max length " + maxLength);
        return trimmed;
    }

    private static String requireTenant(String tenantId) {
        return requireNonBlank(tenantId, "tenantId", 64);
    }

    private static String requireRealm(String recipientRealm) {
        String norm = requireNonBlank(recipientRealm, "recipientRealm", 16);
        require(VALID_REALMS.contains(norm), "recipientRealm", "Unsupported recipientRealm: " + norm);
        return norm;
    }

    private static NotificationMessage mapRow(Row row) {
        LocalDateTime readAt = row.getLocalDateTime("read_at");
        LocalDateTime createdAt = row.getLocalDateTime("created_at");
        Object rawPayload = row.getValue("payload_json");
        JsonObject payload = null;
        if (rawPayload instanceof JsonObject jo) {
            payload = jo;
        } else if (rawPayload instanceof String s && !s.isBlank()) {
            payload = new JsonObject(s);
        }
        return new NotificationMessage(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("recipient_realm"),
                row.getLong("recipient_id"),
                row.getString("event_type"),
                row.getString("biz_no"),
                row.getString("title"),
                row.getString("content"),
                payload,
                readAt != null,
                toInstant(readAt),
                toInstant(createdAt));
    }

    private static Instant toInstant(LocalDateTime ldt) {
        return ldt == null ? null : ldt.toInstant(ZoneOffset.UTC);
    }
}
