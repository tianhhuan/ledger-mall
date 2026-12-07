package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlConnection;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * Admin operations service for inspecting {@code sys_outbox_event} abnormal/dead-letter records
 * and idempotently resetting them for delivery retry with {@code sys_audit_log} persistence.
 */
public final class MallOutboxOpsService {
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);
    private static final String SELECT_COLS =
            "id, topic, biz_key, payload, status, retry_count, max_retries, "
            + "available_at, locked_until, lock_owner, last_error, trace_id, created_at, updated_at";

    private final Pool pool;

    public MallOutboxOpsService(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    public Future<JsonObject> listEvents(int page, int pageSize, String statusFilter, String topic, String bizKey) {
        int safePage = Math.max(1, page);
        int safePageSize = Math.max(1, Math.min(100, pageSize));
        int offset = (safePage - 1) * safePageSize;

        var where = new ArrayList<String>();
        var args = new ArrayList<Object>();

        String normalizedStatus = (statusFilter == null || statusFilter.isBlank())
                ? "ABNORMAL"
                : statusFilter.strip().toUpperCase();
        switch (normalizedStatus) {
            case "ABNORMAL" -> where.add("(status = 'DEAD' OR (status = 'PENDING' AND (retry_count > 0 OR last_error IS NOT NULL)))");
            case "FAILED" -> where.add("(status = 'PENDING' AND (retry_count > 0 OR last_error IS NOT NULL))");
            case "DEAD", "PENDING", "DONE" -> {
                where.add("status = ?");
                args.add(normalizedStatus);
            }
            default -> throw ApiException.invalid("status", "Unsupported outbox status filter: " + statusFilter);
        }

        if (topic != null && !topic.isBlank()) {
            where.add("topic = ?");
            args.add(topic.strip());
        }
        if (bizKey != null && !bizKey.isBlank()) {
            where.add("biz_key LIKE ? ESCAPE '\\\\'");
            args.add("%" + escapeLike(bizKey.strip()) + "%");
        }

        String whereSql = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
        String countSql = "SELECT COUNT(*) AS cnt FROM sys_outbox_event" + whereSql;
        String listSql = "SELECT " + SELECT_COLS + " FROM sys_outbox_event" + whereSql
                + " ORDER BY CASE WHEN status = 'DEAD' THEN 0 ELSE 1 END ASC, updated_at DESC, id DESC LIMIT ? OFFSET ?";

        var listArgs = new ArrayList<Object>(args.size() + 2);
        listArgs.addAll(args);
        listArgs.add(safePageSize);
        listArgs.add(offset);

        Future<Long> countFuture = pool.preparedQuery(countSql).execute(Tuple.from(args))
                .map(rows -> rows.size() == 0 ? 0L : rows.iterator().next().getLong("cnt"));
        Future<List<JsonObject>> itemsFuture = pool.preparedQuery(listSql).execute(Tuple.from(listArgs))
                .map(rows -> {
                    var items = new ArrayList<JsonObject>(rows.size());
                    for (Row row : rows) {
                        items.add(mapRow(row));
                    }
                    return items;
                });

        return Future.all(countFuture, itemsFuture).map(all -> {
            long total = all.resultAt(0);
            List<JsonObject> items = all.resultAt(1);
            return new JsonObject()
                    .put("items", new JsonArray(items))
                    .put("total", total)
                    .put("page", safePage)
                    .put("pageSize", safePageSize);
        });
    }

    public Future<JsonObject> retryEvent(long id, AuthPrincipal actor, String requestId, String ip, String userAgent) {
        if (id <= 0L) {
            return Future.failedFuture(ApiException.missing());
        }
        long startedNanos = System.nanoTime();
        return pool.withTransaction(conn -> conn.preparedQuery(
                        "SELECT " + SELECT_COLS + " FROM sys_outbox_event WHERE id = ? FOR UPDATE")
                .execute(Tuple.of(id))
                .compose(rows -> {
                    if (rows.size() == 0) {
                        return Future.failedFuture(ApiException.missing());
                    }
                    Row existing = rows.iterator().next();
                    String currentStatus = existing.getString("status");
                    if ("DONE".equals(currentStatus)) {
                        return Future.failedFuture(new ApiException(
                                409, "MALL_OUTBOX_ALREADY_DONE",
                                "Outbox event " + id + " is already DONE and cannot be retried"));
                    }
                    String topic = existing.getString("topic");
                    String bizKey = existing.getString("biz_key");
                    int prevRetryCount = existing.getInteger("retry_count");
                    return conn.preparedQuery("""
                            UPDATE sys_outbox_event
                            SET status = 'PENDING',
                                retry_count = 0,
                                available_at = UTC_TIMESTAMP(3),
                                locked_until = NULL,
                                lock_owner = NULL,
                                last_error = NULL,
                                updated_at = UTC_TIMESTAMP(3)
                            WHERE id = ? AND status IN ('DEAD', 'PENDING')
                            """).execute(Tuple.of(id))
                            .compose(ignored -> {
                                int durationMs = (int) Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
                                JsonObject detail = new JsonObject()
                                        .put("previousStatus", currentStatus)
                                        .put("previousRetryCount", prevRetryCount)
                                        .put("topic", topic)
                                        .put("bizKey", bizKey);
                                return appendAuditLog(conn, actor, "OUTBOX_RETRY", String.valueOf(id),
                                        "Reset outbox event " + id + " (" + topic + "/" + bizKey + ") for retry",
                                        requestId, ip, userAgent, durationMs, detail);
                            })
                            .compose(ignored -> conn.preparedQuery(
                                    "SELECT " + SELECT_COLS + " FROM sys_outbox_event WHERE id = ?")
                                    .execute(Tuple.of(id)))
                            .map(updatedRows -> mapRow(updatedRows.iterator().next()));
                }));
    }

    public Future<JsonObject> batchRetryEvents(List<Long> rawIds, AuthPrincipal actor,
                                               String requestId, String ip, String userAgent) {
        if (rawIds == null || rawIds.isEmpty()) {
            return Future.failedFuture(ApiException.invalid("ids", "ids must not be empty"));
        }
        var uniqueIds = new LinkedHashSet<Long>();
        for (Long id : rawIds) {
            if (id == null || id <= 0L) {
                return Future.failedFuture(ApiException.invalid("ids", "All ids must be positive integers"));
            }
            uniqueIds.add(id);
        }
        if (uniqueIds.size() > 100) {
            return Future.failedFuture(ApiException.invalid("ids", "At most 100 ids can be retried in one batch"));
        }
        List<Long> idList = List.copyOf(uniqueIds);
        long startedNanos = System.nanoTime();

        return pool.withTransaction(conn -> {
            String marks = String.join(",", idList.stream().map(ignored -> "?").toList());
            return conn.preparedQuery(
                    "SELECT id, status FROM sys_outbox_event WHERE id IN (" + marks + ") FOR UPDATE")
                    .execute(Tuple.from(idList))
                    .compose(rows -> {
                        var retryableIds = new ArrayList<Long>();
                        var retriedIdStrings = new ArrayList<String>();
                        for (Row row : rows) {
                            long rowId = row.getLong("id");
                            String status = row.getString("status");
                            if (!"DONE".equals(status)) {
                                retryableIds.add(rowId);
                                retriedIdStrings.add(String.valueOf(rowId));
                            }
                        }
                        Future<Void> updateFuture;
                        if (retryableIds.isEmpty()) {
                            updateFuture = Future.succeededFuture();
                        } else {
                            String updateMarks = String.join(",",
                                    retryableIds.stream().map(ignored -> "?").toList());
                            updateFuture = conn.preparedQuery("""
                                    UPDATE sys_outbox_event
                                    SET status = 'PENDING',
                                        retry_count = 0,
                                        available_at = UTC_TIMESTAMP(3),
                                        locked_until = NULL,
                                        lock_owner = NULL,
                                        last_error = NULL,
                                        updated_at = UTC_TIMESTAMP(3)
                                    WHERE id IN (%s) AND status IN ('DEAD', 'PENDING')
                                    """.formatted(updateMarks))
                                    .execute(Tuple.from(retryableIds))
                                    .mapEmpty();
                        }
                        int requestedCount = idList.size();
                        int retriedCount = retryableIds.size();
                        int skippedCount = requestedCount - retriedCount;
                        return updateFuture.compose(ignored -> {
                            int durationMs = (int) Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
                            JsonObject detail = new JsonObject()
                                    .put("requestedCount", requestedCount)
                                    .put("retriedCount", retriedCount)
                                    .put("skippedCount", skippedCount)
                                    .put("retriedIds", new JsonArray(retriedIdStrings));
                            String targetId = retriedIdStrings.isEmpty()
                                    ? "NONE"
                                    : String.join(",", retriedIdStrings);
                            if (targetId.length() > 128) {
                                targetId = targetId.substring(0, 125) + "...";
                            }
                            return appendAuditLog(conn, actor, "OUTBOX_BATCH_RETRY", targetId,
                                    "Batch reset " + retriedCount + " outbox events for retry",
                                    requestId, ip, userAgent, durationMs, detail);
                        }).map(ignored -> new JsonObject()
                                .put("requestedCount", requestedCount)
                                .put("retriedCount", retriedCount)
                                .put("skippedCount", skippedCount)
                                .put("retriedIds", new JsonArray(retriedIdStrings)));
                    });
        });
    }

    private Future<Void> appendAuditLog(SqlConnection conn, AuthPrincipal actor, String action,
                                        String targetId, String summary, String requestId,
                                        String ip, String userAgent, int durationMs, JsonObject detail) {
        Long actorUserId = actor == null ? null : actor.id();
        String actorUsername = actor == null ? null : truncate(actor.subjectName(), 64);
        String effRequestId = (requestId == null || requestId.isBlank()) ? "mall-ops" : truncate(requestId, 128);
        String effIp = truncate(ip, 45);
        String effUserAgent = truncate(userAgent, 512);
        return conn.preparedQuery("""
                INSERT INTO sys_audit_log
                    (actor_user_id, actor_username, module, action, target_type, target_id, summary,
                     request_id, ip, user_agent, status, duration_ms, detail_json, created_at)
                VALUES (?, ?, 'mall-ops', ?, 'sys_outbox_event', ?, ?, ?, ?, ?, 'SUCCESS', ?, ?, UTC_TIMESTAMP(3))
                """).execute(Tuple.of(
                        actorUserId,
                        actorUsername,
                        action,
                        truncate(targetId, 128),
                        truncate(summary, 500),
                        effRequestId,
                        effIp,
                        effUserAgent,
                        durationMs,
                        detail == null ? null : detail.encode()))
                .mapEmpty();
    }

    private static JsonObject mapRow(Row row) {
        Object rawPayload = row.getValue("payload");
        JsonObject payloadJson = null;
        if (rawPayload instanceof JsonObject jo) {
            payloadJson = jo;
        } else if (rawPayload instanceof String s && !s.isBlank()) {
            try {
                payloadJson = new JsonObject(s);
            } catch (Exception ignored) {
                payloadJson = new JsonObject().put("raw", s);
            }
        }
        return new JsonObject()
                .put("id", String.valueOf(row.getLong("id")))
                .put("topic", row.getString("topic"))
                .put("bizKey", row.getString("biz_key"))
                .put("payload", payloadJson)
                .put("status", row.getString("status"))
                .put("retryCount", row.getInteger("retry_count"))
                .put("maxRetries", row.getInteger("max_retries"))
                .put("availableAt", formatUtc(row.getLocalDateTime("available_at")))
                .put("lockedUntil", formatUtc(row.getLocalDateTime("locked_until")))
                .put("lockOwner", row.getString("lock_owner"))
                .put("lastError", row.getString("last_error"))
                .put("traceId", row.getString("trace_id"))
                .put("createdAt", formatUtc(row.getLocalDateTime("created_at")))
                .put("updatedAt", formatUtc(row.getLocalDateTime("updated_at")));
    }

    private static String formatUtc(LocalDateTime ldt) {
        if (ldt == null) {
            return null;
        }
        return UTC_MILLIS.format(ldt.toInstant(ZoneOffset.UTC));
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }
}
