package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.UserCoupon;
import io.ledgermall.core.service.CouponService;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import io.vertx.mysqlclient.MySQLClient;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Admin targeted member coupon grants: preview deduped targets, freeze snapshot,
 * async batched issuance via DefaultCouponService, retry failed items and audit tracking.
 */
final class MallMemberCouponGrantHandlers {
    private static final Set<String> TARGET_TYPES = Set.of("MEMBERS", "TAG", "GROUP", "ALL");
    private final Pool pool;
    private final Vertx vertx;
    private final CouponService couponService;
    private final Set<Long> runningBatches = ConcurrentHashMap.newKeySet();

    MallMemberCouponGrantHandlers(Pool pool, Vertx vertx, CouponService couponService) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.vertx = Objects.requireNonNull(vertx, "vertx");
        this.couponService = Objects.requireNonNull(couponService, "couponService");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.of(
                "mallAdminPreviewMemberCouponGrant", this::preview,
                "mallAdminListMemberCouponGrants", this::list,
                "mallAdminCreateMemberCouponGrant", this::create,
                "mallAdminGetMemberCouponGrant", this::get,
                "mallAdminRetryMemberCouponGrant", this::retry);
    }

    private record Target(String templateId, String targetType, List<Long> targetIds) {}

    private Target parseTarget(JsonObject body) {
        if (body == null) throw ApiException.invalid("body", "request body is required");
        String templateId = body.getString("templateId");
        long parsedTemplate = MallHttpSupport.parsePositiveIdFromField(templateId, "templateId");
        String targetType = body.getString("targetType");
        if (targetType == null || !TARGET_TYPES.contains(targetType)) {
            throw ApiException.invalid("targetType", "targetType must be one of MEMBERS, TAG, GROUP, ALL");
        }
        List<Long> ids = parseIds(body.getJsonArray("targetIds"));
        if (("MEMBERS".equals(targetType) || "TAG".equals(targetType) || "GROUP".equals(targetType))
                && ids.isEmpty()) {
            throw ApiException.invalid("targetIds", "targetIds is required for " + targetType);
        }
        return new Target(Long.toString(parsedTemplate), targetType, ids);
    }

    private static List<Long> parseIds(JsonArray array) {
        if (array == null) return List.of();
        if (array.size() > 200) throw ApiException.invalid("targetIds", "targetIds allows at most 200 items");
        var out = new ArrayList<Long>(array.size());
        for (int i = 0; i < array.size(); i++) {
            Object val = array.getValue(i);
            long id = val instanceof Number n ? n.longValue()
                    : MallHttpSupport.parsePositiveIdFromField(String.valueOf(val), "targetIds");
            if (id <= 0) throw ApiException.invalid("targetIds", "targetIds must be positive");
            out.add(id);
        }
        return out;
    }

    private record TemplateRow(long id, String name, String status, LocalDateTime validFrom, LocalDateTime validTo) {}

    private Future<TemplateRow> findTemplate(SqlClient client, String tenantId, long templateId) {
        return client.preparedQuery(
                        "SELECT id, name, status, valid_from, valid_to FROM mall_coupon_template WHERE tenant_id = ? AND id = ?")
                .execute(Tuple.of(tenantId, templateId))
                .compose(rows -> {
                    if (!rows.iterator().hasNext()) {
                        return Future.failedFuture(new ApiException(404, "MALL_COUPON_TEMPLATE_NOT_FOUND",
                                "Coupon template not found: " + templateId));
                    }
                    Row row = rows.iterator().next();
                    return Future.succeededFuture(new TemplateRow(
                            row.getLong("id"), row.getString("name"), row.getString("status"),
                            row.getLocalDateTime("valid_from"), row.getLocalDateTime("valid_to")));
                });
    }

    private static void validateIssuable(TemplateRow tpl) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (!"ACTIVE".equals(tpl.status())) {
            throw new ApiException(409, "MALL_COUPON_TEMPLATE_UNAVAILABLE",
                    "Coupon template is not active: " + tpl.status());
        }
        if (tpl.validFrom() != null && now.isBefore(tpl.validFrom())) {
            throw new ApiException(409, "MALL_COUPON_TEMPLATE_UNAVAILABLE", "Coupon template is not yet valid");
        }
        if (tpl.validTo() != null && now.isAfter(tpl.validTo())) {
            throw new ApiException(409, "MALL_COUPON_TEMPLATE_UNAVAILABLE", "Coupon template has expired");
        }
    }

    private record Resolved(int requestedCount, List<Long> memberIds) {}

    private Future<Resolved> resolveMembers(SqlClient client, String tenantId, Target target) {
        return switch (target.targetType()) {
            case "MEMBERS" -> resolveMembersByIds(client, tenantId, target.targetIds());
            case "TAG" -> resolveByBindings(client, tenantId, "mall_member_tag", "mall_member_tag_binding",
                    "tag_id", target.targetIds());
            case "GROUP" -> resolveByBindings(client, tenantId, "mall_member_group", "mall_member_group_binding",
                    "group_id", target.targetIds());
            case "ALL" -> client.preparedQuery(
                            "SELECT id FROM mall_member WHERE tenant_id = ? ORDER BY id ASC")
                    .execute(Tuple.of(tenantId))
                    .map(rows -> {
                        var ids = new ArrayList<Long>();
                        for (Row row : rows) ids.add(row.getLong("id"));
                        return new Resolved(ids.size(), List.copyOf(ids));
                    });
            default -> Future.failedFuture(ApiException.invalid("targetType", "Unsupported targetType"));
        };
    }

    private Future<Resolved> resolveMembersByIds(SqlClient client, String tenantId, List<Long> rawIds) {
        var ordered = new LinkedHashSet<>(rawIds);
        List<Long> deduped = List.copyOf(ordered);
        String marks = String.join(",", Collections.nCopies(deduped.size(), "?"));
        var args = new ArrayList<Object>();
        args.add(tenantId);
        args.addAll(deduped);
        return client.preparedQuery(
                        "SELECT COUNT(*) AS cnt FROM mall_member WHERE tenant_id = ? AND id IN (" + marks + ")")
                .execute(Tuple.from(args))
                .compose(rows -> {
                    long count = rows.iterator().hasNext() ? rows.iterator().next().getLong("cnt") : 0L;
                    if (count != deduped.size()) {
                        return Future.failedFuture(new ApiException(404, "MALL_MEMBER_NOT_FOUND",
                                "One or more members do not exist in current tenant"));
                    }
                    return Future.succeededFuture(new Resolved(rawIds.size(), deduped));
                });
    }

    private Future<Resolved> resolveByBindings(SqlClient client, String tenantId, String targetTable,
                                               String bindingTable, String idColumn, List<Long> targetIds) {
        List<Long> uniqueTargets = List.copyOf(new LinkedHashSet<>(targetIds));
        String marks = String.join(",", Collections.nCopies(uniqueTargets.size(), "?"));
        var targetArgs = new ArrayList<Object>();
        targetArgs.add(tenantId);
        targetArgs.addAll(uniqueTargets);
        return client.preparedQuery(
                        "SELECT COUNT(*) AS cnt FROM " + targetTable + " WHERE tenant_id = ? AND id IN (" + marks + ")")
                .execute(Tuple.from(targetArgs))
                .compose(rows -> {
                    long found = rows.iterator().hasNext() ? rows.iterator().next().getLong("cnt") : 0L;
                    if (found != uniqueTargets.size()) {
                        return Future.failedFuture(new ApiException(404,
                                targetTable.contains("tag") ? "MALL_MEMBER_TAG_NOT_FOUND" : "MALL_MEMBER_GROUP_NOT_FOUND",
                                "Member target not found in current tenant"));
                    }
                    var bindArgs = new ArrayList<Object>();
                    bindArgs.add(tenantId);
                    bindArgs.addAll(uniqueTargets);
                    String sql = "SELECT b.member_id FROM " + bindingTable + " b"
                            + " JOIN mall_member m ON m.tenant_id = b.tenant_id AND m.id = b.member_id"
                            + " WHERE b.tenant_id = ? AND b." + idColumn + " IN (" + marks + ") ORDER BY b.member_id ASC";
                    return client.preparedQuery(sql).execute(Tuple.from(bindArgs)).map(rs -> {
                        int requested = 0;
                        var distinct = new LinkedHashSet<Long>();
                        for (Row row : rs) {
                            requested++;
                            distinct.add(row.getLong("member_id"));
                        }
                        return new Resolved(requested, List.copyOf(distinct));
                    });
                });
    }

    private Future<JsonObject> preview(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        Target target = parseTarget(MallHttpSupport.body(ctx));
        return findTemplate(pool, tenantId, Long.parseLong(target.templateId()))
                .compose(tpl -> resolveMembers(pool, tenantId, target).map(resolved -> new JsonObject()
                        .put("templateId", Long.toUnsignedString(tpl.id()))
                        .put("templateName", tpl.name())
                        .put("templateStatus", tpl.status())
                        .put("targetType", target.targetType())
                        .put("requestedMemberCount", resolved.requestedCount())
                        .put("dedupedMemberCount", resolved.memberIds().size())
                        .put("memberIds", new JsonArray(resolved.memberIds().stream().map(String::valueOf).toList()))));
    }

    private Future<JsonObject> create(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        JsonObject body = MallHttpSupport.body(ctx);
        if (body == null) throw ApiException.invalid("body", "request body is required");
        String idempotencyKey = body.getString("idempotencyKey");
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw ApiException.invalid("idempotencyKey", "idempotencyKey is required");
        }
        idempotencyKey = idempotencyKey.strip();
        if (idempotencyKey.length() > 128) {
            throw ApiException.invalid("idempotencyKey", "idempotencyKey exceeds 128 characters");
        }
        String remark = body.getString("remark");
        if (remark != null && remark.length() > 255) {
            throw ApiException.invalid("remark", "remark exceeds 255 characters");
        }
        Target target = parseTarget(body);
        final String idem = idempotencyKey;
        return findExistingBatch(pool, tenantId, idem).compose(existing -> {
            if (existing != null) {
                return batchDetail(pool, tenantId, existing.getString("batch_no"), true);
            }
            long templateId = Long.parseLong(target.templateId());
            return findTemplate(pool, tenantId, templateId).compose(tpl -> {
                validateIssuable(tpl);
                return resolveMembers(pool, tenantId, target).compose(resolved -> {
                    if (resolved.memberIds().isEmpty()) {
                        return Future.failedFuture(new ApiException(409, "MALL_MEMBER_COUPON_GRANT_EMPTY",
                                "Target resolves to zero members"));
                    }
                    String batchNo = "MCG" + Instant.now().toEpochMilli()
                            + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
                    return pool.withTransaction(conn -> insertBatch(conn, tenantId, principal.id(), idem,
                                    batchNo, tpl, target.targetType(), remark, resolved.memberIds())
                            .compose(batchId -> insertAudit(conn, tenantId, principal.id(), "COUPON_GRANT_CONFIRM",
                                    batchId, tpl.name(), resolved.memberIds(), "目标 " + target.targetType())
                                    .compose(auditId -> conn.preparedQuery(
                                                    "UPDATE mall_member_coupon_grant_batch SET audit_id = ? WHERE tenant_id = ? AND id = ?")
                                            .execute(Tuple.of(auditId, tenantId, batchId))
                                            .compose(ignored -> batchDetail(conn, tenantId, batchNo, false)))))
                            .map(detail -> {
                                schedule(batchIdOf(detail));
                                return detail;
                            });
                });
            });
        });
    }

    private static long batchIdOf(JsonObject detail) {
        return Long.parseLong(detail.getJsonObject("batch").getString("id"));
    }

    private Future<Long> insertBatch(SqlConnection conn, String tenantId, long actorId, String idempotencyKey,
                                     String batchNo, TemplateRow tpl, String targetType, String remark,
                                     List<Long> memberIds) {
        return conn.preparedQuery("""
                        INSERT INTO mall_member_coupon_grant_batch
                            (tenant_id, batch_no, idempotency_key, template_id, template_name, target_type,
                             remark, total_count, pending_count, status, created_by, version, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                        """).execute(Tuple.of(tenantId, batchNo, idempotencyKey, tpl.id(), tpl.name(), targetType,
                                remark, memberIds.size(), memberIds.size(), actorId))
                .compose(rows -> {
                    long batchId = rows.property(MySQLClient.LAST_INSERTED_ID);
                    Future<Void> itemChain = Future.succeededFuture();
                    for (Long memberId : memberIds) {
                        itemChain = itemChain.compose(ignored -> conn.preparedQuery("""
                                        INSERT INTO mall_member_coupon_grant_item
                                            (tenant_id, batch_id, batch_no, member_id, status, attempts, created_at, updated_at)
                                        VALUES (?, ?, ?, ?, 'PENDING', 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                                        """).execute(Tuple.of(tenantId, batchId, batchNo, memberId)).mapEmpty());
                    }
                    return itemChain.map(batchId);
                });
    }

    private Future<Long> insertAudit(SqlConnection conn, String tenantId, long actorId, String action,
                                     long targetId, String targetName, List<Long> memberIds, String remark) {
        String json = new JsonArray(memberIds.stream().map(String::valueOf).toList()).encode();
        return conn.preparedQuery("""
                        INSERT INTO mall_member_audit_log
                            (tenant_id, actor_id, action, target_type, target_id, target_name,
                             member_ids_json, added_count, removed_count, skipped_count, remark, created_at)
                        VALUES (?, ?, ?, 'COUPON_GRANT', ?, ?, ?, 0, 0, 0, ?, UTC_TIMESTAMP(3))
                        """).execute(Tuple.of(tenantId, actorId, action, targetId, targetName, json, remark))
                .map(rows -> rows.property(MySQLClient.LAST_INSERTED_ID));
    }

    private Future<JsonObject> findExistingBatch(SqlClient client, String tenantId, String idempotencyKey) {
        return client.preparedQuery("SELECT * FROM mall_member_coupon_grant_batch WHERE tenant_id = ? AND idempotency_key = ?")
                .execute(Tuple.of(tenantId, idempotencyKey))
                .map(rows -> rows.iterator().hasNext() ? rowMap(rows.iterator().next()) : null);
    }

    private Future<JsonObject> list(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = Math.max(1, ((Number) params.getOrDefault("page", 1)).intValue());
        int pageSize = Math.max(1, Math.min(100, ((Number) params.getOrDefault("pageSize", 20)).intValue()));
        return pool.preparedQuery("SELECT COUNT(*) AS total FROM mall_member_coupon_grant_batch WHERE tenant_id = ?")
                .execute(Tuple.of(tenantId))
                .compose(countRows -> {
                    long total = countRows.iterator().hasNext() ? countRows.iterator().next().getLong("total") : 0L;
                    return pool.preparedQuery("""
                                    SELECT * FROM mall_member_coupon_grant_batch
                                    WHERE tenant_id = ? ORDER BY id DESC LIMIT ? OFFSET ?
                                    """).execute(Tuple.of(tenantId, pageSize, (page - 1) * pageSize))
                            .map(rows -> {
                                var items = new JsonArray();
                                for (Row row : rows) items.add(batchJson(row));
                                return new JsonObject().put("items", items).put("total", total)
                                        .put("page", page).put("pageSize", pageSize);
                            });
                });
    }

    private Future<JsonObject> get(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        String batchNo = ctx.pathParam("batchNo");
        return batchDetail(pool, tenantId, batchNo, false);
    }

    private Future<JsonObject> retry(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        String batchNo = ctx.pathParam("batchNo");
        return pool.withTransaction(conn -> conn.preparedQuery(
                                "SELECT * FROM mall_member_coupon_grant_batch WHERE tenant_id = ? AND batch_no = ? FOR UPDATE")
                        .execute(Tuple.of(tenantId, batchNo))
                        .compose(rows -> {
                            if (!rows.iterator().hasNext()) {
                                return Future.failedFuture(batchNotFound());
                            }
                            Row batchRow = rows.iterator().next();
                            long batchId = batchRow.getLong("id");
                            return conn.preparedQuery(
                                            "SELECT id, member_id FROM mall_member_coupon_grant_item"
                                                    + " WHERE tenant_id = ? AND batch_id = ? AND status = 'FAILED' ORDER BY id ASC")
                                    .execute(Tuple.of(tenantId, batchId))
                                    .compose(failedRows -> {
                                        var failedIds = new ArrayList<Long>();
                                        var failedMemberIds = new ArrayList<Long>();
                                        for (Row fr : failedRows) {
                                            failedIds.add(fr.getLong("id"));
                                            failedMemberIds.add(fr.getLong("member_id"));
                                        }
                                        if (failedIds.isEmpty()) {
                                            return batchDetail(conn, tenantId, batchNo, false);
                                        }
                                        Future<Void> chain = Future.succeededFuture();
                                        for (Long itemId : failedIds) {
                                            chain = chain.compose(ignored -> conn.preparedQuery("""
                                                            UPDATE mall_member_coupon_grant_item
                                                            SET status = 'PENDING', reason_code = NULL, reason_message = NULL,
                                                                updated_at = UTC_TIMESTAMP(3)
                                                            WHERE tenant_id = ? AND id = ?
                                                            """).execute(Tuple.of(tenantId, itemId)).mapEmpty());
                                        }
                                        return chain
                                                .compose(ignored -> conn.preparedQuery("""
                                                                UPDATE mall_member_coupon_grant_batch
                                                                SET failed_count = 0,
                                                                    pending_count = pending_count + ?,
                                                                    status = 'PENDING', version = version + 1,
                                                                    updated_at = UTC_TIMESTAMP(3)
                                                                WHERE tenant_id = ? AND id = ?
                                                                """).execute(Tuple.of(failedIds.size(), tenantId, batchId)))
                                                .compose(ignored -> insertAudit(conn, tenantId, principal.id(),
                                                        "COUPON_GRANT_RETRY", batchId, batchRow.getString("template_name"),
                                                        failedMemberIds, "仅重试失败项 " + failedIds.size()))
                                                .compose(auditId -> conn.preparedQuery(
                                                                "UPDATE mall_member_coupon_grant_batch SET audit_id = ? WHERE tenant_id = ? AND id = ?")
                                                        .execute(Tuple.of(auditId, tenantId, batchId)))
                                                .compose(ignored -> batchDetail(conn, tenantId, batchNo, false));
                                    });
                        }))
                .map(detail -> {
                    Long batchId = batchIdOf(detail);
                    if (detail.getJsonObject("batch").getInteger("pendingCount") > 0) {
                        schedule(batchId);
                    }
                    return detail;
                });
    }

    private Future<JsonObject> batchDetail(SqlClient client, String tenantId, String batchNo,
                                           boolean idempotentReplay) {
        return client.preparedQuery(
                        "SELECT * FROM mall_member_coupon_grant_batch WHERE tenant_id = ? AND batch_no = ?")
                .execute(Tuple.of(tenantId, batchNo))
                .compose(rows -> {
                    if (!rows.iterator().hasNext()) return Future.failedFuture(batchNotFound());
                    Row batchRow = rows.iterator().next();
                    JsonObject batch = batchJson(batchRow);
                    if (idempotentReplay) batch.put("idempotentReplay", true);
                    long batchId = batchRow.getLong("id");
                    return client.preparedQuery(
                                    "SELECT * FROM mall_member_coupon_grant_item WHERE tenant_id = ? AND batch_id = ? ORDER BY id ASC")
                            .execute(Tuple.of(tenantId, batchId))
                            .map(itemRows -> {
                                var items = new JsonArray();
                                for (Row row : itemRows) items.add(itemJson(row));
                                return new JsonObject().put("batch", batch).put("items", items);
                            });
                });
    }

    private static ApiException batchNotFound() {
        return new ApiException(404, "MALL_MEMBER_COUPON_GRANT_NOT_FOUND", "Coupon grant batch not found");
    }

    private void schedule(long batchId) {
        if (!runningBatches.add(batchId)) return;
        vertx.runOnContext(v -> processNext(batchId).onComplete(ar -> {
            if (ar.failed()) ar.cause().printStackTrace();
            finalizeBatch(batchId);
        }));
    }

    private Future<Void> processNext(long batchId) {
        return pool.preparedQuery("""
                        SELECT i.id, i.tenant_id, i.batch_no, i.member_id, b.template_id, i.batch_id, b.created_by
                        FROM mall_member_coupon_grant_item i
                        JOIN mall_member_coupon_grant_batch b ON b.id = i.batch_id AND b.tenant_id = i.tenant_id
                        WHERE i.batch_id = ? AND i.status = 'PENDING'
                        ORDER BY i.id ASC LIMIT 1
                        """).execute(Tuple.of(batchId))
                .compose(rows -> {
                    if (!rows.iterator().hasNext()) return Future.succeededFuture();
                    Row task = rows.iterator().next();
                    long itemId = task.getLong("id");
                    long tenantLong = 0L;
                    String tenantId = task.getString("tenant_id");
                    long memberId = task.getLong("member_id");
                    long templateId = task.getLong("template_id");
                    long actorId = task.getLong("created_by");
                    return pool.preparedQuery("""
                                    UPDATE mall_member_coupon_grant_item
                                    SET status = 'PROCESSING', attempts = attempts + 1, updated_at = UTC_TIMESTAMP(3)
                                    WHERE tenant_id = ? AND id = ? AND status = 'PENDING'
                                    """).execute(Tuple.of(tenantId, itemId))
                            .compose(updated -> {
                                if (updated.rowCount() == 0) return processNext(batchId);
                                return couponService.claimCoupon(MallScope.adminPlatform(tenantId, actorId), memberId, templateId)
                                        .compose(uc -> markSuccess(tenantId, batchId, itemId, uc))
                                        .recover(err -> markFailure(tenantId, batchId, itemId, err))
                                        .compose(ignored -> processNext(batchId));
                            });
                });
    }

    private Future<Void> markSuccess(String tenantId, long batchId, long itemId, UserCoupon coupon) {
        return pool.withTransaction(conn -> conn.preparedQuery("""
                        UPDATE mall_member_coupon_grant_item
                        SET status = 'SUCCESS', coupon_no = ?, reason_code = NULL, reason_message = NULL,
                            updated_at = UTC_TIMESTAMP(3)
                        WHERE tenant_id = ? AND id = ?
                        """).execute(Tuple.of(coupon.couponNo(), tenantId, itemId))
                .compose(ignored -> conn.preparedQuery("""
                                UPDATE mall_member_coupon_grant_batch
                                SET success_count = success_count + 1,
                                    pending_count = GREATEST(pending_count - 1, 0),
                                    status = 'PROCESSING', version = version + 1, updated_at = UTC_TIMESTAMP(3)
                                WHERE tenant_id = ? AND id = ?
                                """).execute(Tuple.of(tenantId, batchId)))
                .mapEmpty());
    }

    private Future<Void> markFailure(String tenantId, long batchId, long itemId, Throwable err) {
        String code = err instanceof MallException mall ? "MALL_" + mall.code().name()
                : err instanceof ApiException api ? (api.code() == null ? "FAILED" : api.code())
                : "INTERNAL_ERROR";
        String message = err.getMessage() == null ? "grant failed" : err.getMessage();
        if (message.length() > 500) message = message.substring(0, 500);
        boolean skipped = err instanceof MallException mall && mall.code() == MallErrorCode.COUPON_CLAIM_LIMIT_EXCEEDED;
        String status = skipped ? "SKIPPED" : "FAILED";
        String counter = skipped ? "skipped_count" : "failed_count";
        final String finalMessage = message;
        return pool.withTransaction(conn -> conn.preparedQuery("""
                        UPDATE mall_member_coupon_grant_item
                        SET status = ?, reason_code = ?, reason_message = ?, updated_at = UTC_TIMESTAMP(3)
                        WHERE tenant_id = ? AND id = ?
                        """).execute(Tuple.of(status, code, finalMessage, tenantId, itemId))
                .compose(ignored -> conn.preparedQuery(
                                "UPDATE mall_member_coupon_grant_batch SET " + counter + " = " + counter + " + 1,"
                                        + " pending_count = GREATEST(pending_count - 1, 0),"
                                        + " status = 'PROCESSING', version = version + 1, updated_at = UTC_TIMESTAMP(3)"
                                        + " WHERE tenant_id = ? AND id = ?")
                        .execute(Tuple.of(tenantId, batchId)))
                .mapEmpty());
    }

    private void finalizeBatch(long batchId) {
        pool.preparedQuery("""
                        SELECT tenant_id,
                               COALESCE(SUM(status = 'PENDING'), 0) AS pending_cnt,
                               COALESCE(SUM(status = 'PROCESSING'), 0) AS processing_cnt,
                               COALESCE(SUM(status = 'SUCCESS'), 0) AS success_cnt,
                               COALESCE(SUM(status = 'SKIPPED'), 0) AS skipped_cnt,
                               COALESCE(SUM(status = 'FAILED'), 0) AS failed_cnt
                        FROM mall_member_coupon_grant_item WHERE batch_id = ?
                        GROUP BY tenant_id
                        """).execute(Tuple.of(batchId))
                .onSuccess(rows -> {
                    if (!rows.iterator().hasNext()) {
                        runningBatches.remove(batchId);
                        return;
                    }
                    Row row = rows.iterator().next();
                    long pending = row.getLong("pending_cnt");
                    long processing = row.getLong("processing_cnt");
                    long success = row.getLong("success_cnt");
                    long skipped = row.getLong("skipped_cnt");
                    long failed = row.getLong("failed_cnt");
                    String tenantId = row.getString("tenant_id");
                    String status;
                    if (pending > 0 || processing > 0) status = "PROCESSING";
                    else if (failed == 0) status = "COMPLETED";
                    else if (success > 0 || skipped > 0) status = "PARTIAL_FAILED";
                    else status = "FAILED";
                    pool.preparedQuery("""
                                    UPDATE mall_member_coupon_grant_batch
                                    SET pending_count = ?, success_count = ?, skipped_count = ?, failed_count = ?,
                                        status = ?, version = version + 1, updated_at = UTC_TIMESTAMP(3)
                                    WHERE tenant_id = ? AND id = ?
                                    """).execute(Tuple.of(pending + processing, success, skipped, failed, status,
                                    tenantId, batchId))
                            .onComplete(ar -> {
                                runningBatches.remove(batchId);
                                if (pending + processing > 0) {
                                    schedule(batchId);
                                }
                            });
                })
                .onFailure(err -> runningBatches.remove(batchId));
    }

    private static JsonObject rowMap(Row row) {
        String batchNo = row.getString("batch_no");
        JsonObject json = new JsonObject().put("batch_no", batchNo);
        return json;
    }

    private static JsonObject batchJson(Row row) {
        String auditId = row.getLong("audit_id") == null ? null : Long.toUnsignedString(row.getLong("audit_id"));
        return new JsonObject()
                .put("id", Long.toUnsignedString(row.getLong("id")))
                .put("batchNo", row.getString("batch_no"))
                .put("tenantId", row.getString("tenant_id"))
                .put("templateId", Long.toUnsignedString(row.getLong("template_id")))
                .put("templateName", row.getString("template_name"))
                .put("targetType", row.getString("target_type"))
                .put("totalCount", row.getInteger("total_count"))
                .put("successCount", row.getInteger("success_count"))
                .put("skippedCount", row.getInteger("skipped_count"))
                .put("failedCount", row.getInteger("failed_count"))
                .put("pendingCount", row.getInteger("pending_count"))
                .put("status", row.getString("status"))
                .put("remark", row.getString("remark"))
                .put("createdBy", Long.toUnsignedString(row.getLong("created_by")))
                .put("auditId", auditId)
                .put("version", row.getLong("version"))
                .put("createdAt", formatUtc(row.getLocalDateTime("created_at")))
                .put("updatedAt", formatUtc(row.getLocalDateTime("updated_at")));
    }

    private static JsonObject itemJson(Row row) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(row.getLong("id")))
                .put("memberId", Long.toUnsignedString(row.getLong("member_id")))
                .put("status", row.getString("status"))
                .put("couponNo", row.getString("coupon_no"))
                .put("reasonCode", row.getString("reason_code"))
                .put("reasonMessage", row.getString("reason_message"))
                .put("attempts", row.getInteger("attempts"))
                .put("createdAt", formatUtc(row.getLocalDateTime("created_at")))
                .put("updatedAt", formatUtc(row.getLocalDateTime("updated_at")));
    }

    private static String formatUtc(LocalDateTime value) {
        return value == null ? null : MallJson.utc(value.toInstant(ZoneOffset.UTC));
    }
}
