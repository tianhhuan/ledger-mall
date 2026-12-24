package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import io.vertx.mysqlclient.MySQLClient;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlConnection;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Admin member segmentation (tags/groups), batch bindings with audit log,
 * and member detail / consumption summary queries. All SQL is tenant-scoped.
 */
final class MallMemberSegmentHandlers {
    private final Pool pool;

    MallMemberSegmentHandlers(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallListMembers", this::listMembers),
                Map.entry("mallAdminListMemberTags", this::listTags),
                Map.entry("mallAdminCreateMemberTag", this::createTag),
                Map.entry("mallAdminUpdateMemberTag", this::updateTag),
                Map.entry("mallAdminDeleteMemberTag", this::deleteTag),
                Map.entry("mallAdminListMemberGroups", this::listGroups),
                Map.entry("mallAdminCreateMemberGroup", this::createGroup),
                Map.entry("mallAdminUpdateMemberGroup", this::updateGroup),
                Map.entry("mallAdminDeleteMemberGroup", this::deleteGroup),
                Map.entry("mallAdminBatchBindMemberTag", this::batchBindTag),
                Map.entry("mallAdminBatchBindMemberGroup", this::batchBindGroup),
                Map.entry("mallAdminListMemberAuditLogs", this::listAuditLogs),
                Map.entry("mallAdminGetMemberDetail", this::memberDetail),
                Map.entry("mallAdminListMemberOrders", this::memberOrders),
                Map.entry("mallAdminListMemberAfterSales", this::memberAfterSales),
                Map.entry("mallAdminListMemberCoupons", this::memberCoupons));
    }

    private Future<JsonObject> listMembers(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = page(params);
        int pageSize = pageSize(params);
        String status = (String) params.get("status");
        String mobile = (String) params.get("mobile");
        Long tagId = MallHttpSupport.parseOptionalId((String) params.get("tagId"), "tagId");
        Long groupId = MallHttpSupport.parseOptionalId((String) params.get("groupId"), "groupId");
        var where = new StringBuilder(" WHERE m.tenant_id = ?");
        var args = new ArrayList<Object>();
        args.add(tenantId);
        if (status != null && !status.isBlank()) {
            where.append(" AND m.status = ?");
            args.add(status.strip());
        }
        if (mobile != null && !mobile.isBlank()) {
            where.append(" AND m.mobile = ?");
            args.add(mobile.strip());
        }
        if (tagId != null) {
            where.append(" AND EXISTS (SELECT 1 FROM mall_member_tag_binding tb WHERE tb.tenant_id = m.tenant_id"
                    + " AND tb.member_id = m.id AND tb.tag_id = ?)");
            args.add(tagId);
        }
        if (groupId != null) {
            where.append(" AND EXISTS (SELECT 1 FROM mall_member_group_binding gb WHERE gb.tenant_id = m.tenant_id"
                    + " AND gb.member_id = m.id AND gb.group_id = ?)");
            args.add(groupId);
        }
        String countSql = "SELECT COUNT(*) AS total FROM mall_member m" + where;
        var dataArgs = new ArrayList<Object>(args);
        dataArgs.add(pageSize);
        dataArgs.add((page - 1) * pageSize);
        String listSql = "SELECT m.* FROM mall_member m" + where + " ORDER BY m.id DESC LIMIT ? OFFSET ?";
        return pool.preparedQuery(countSql).execute(Tuple.from(args)).compose(countRows -> {
            long total = countRows.iterator().hasNext() ? countRows.iterator().next().getLong("total") : 0L;
            return pool.preparedQuery(listSql).execute(Tuple.from(dataArgs)).map(rows -> {
                var items = new JsonArray();
                for (Row row : rows) items.add(memberJson(row, true));
                return new JsonObject().put("items", items).put("total", total)
                        .put("page", page).put("pageSize", pageSize);
            });
        });
    }

    // ---------------- Tags ----------------
    private Future<JsonObject> listTags(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        return pool.preparedQuery(tagSelect("") + " WHERE t.tenant_id = ? ORDER BY t.id DESC")
                .execute(Tuple.of(tenantId))
                .map(rows -> {
                    var items = new JsonArray();
                    for (Row row : rows) items.add(tagJson(row));
                    return new JsonObject().put("items", items);
                });
    }

    private Future<JsonObject> createTag(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        JsonObject body = MallHttpSupport.body(ctx);
        String name = requireName(body.getString("name"));
        String color = optional(body.getString("color"), 16, "color");
        String description = optional(body.getString("description"), 255, "description");
        return pool.withTransaction(conn -> conn.preparedQuery("""
                        INSERT INTO mall_member_tag (tenant_id, name, color, description, version, created_at, updated_at)
                        VALUES (?, ?, ?, ?, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                        """).execute(Tuple.of(tenantId, name, color, description))
                .compose(rows -> {
                    long id = rows.property(MySQLClient.LAST_INSERTED_ID);
                    return insertAudit(conn, tenantId, principal.id(), "CREATE", "TAG", id, name,
                            List.of(), 0, 0, 0, null)
                            .compose(ignored -> tagById(conn, tenantId, id));
                }))
                .recover(err -> Future.failedFuture(mapDuplicate(err, "MALL_MEMBER_TAG_NAME_EXISTS", "Member tag name already exists")));
    }

    private Future<JsonObject> updateTag(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        long id = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        String name = requireName(body.getString("name"));
        String color = optional(body.getString("color"), 16, "color");
        String description = optional(body.getString("description"), 255, "description");
        return pool.withTransaction(conn -> conn.preparedQuery("""
                        UPDATE mall_member_tag SET name = ?, color = ?, description = ?,
                            version = version + 1, updated_at = UTC_TIMESTAMP(3)
                        WHERE tenant_id = ? AND id = ?
                        """).execute(Tuple.of(name, color, description, tenantId, id))
                .compose(rows -> {
                    if (rows.rowCount() == 0) return Future.failedFuture(notFound("tag"));
                    return insertAudit(conn, tenantId, principal.id(), "UPDATE", "TAG", id, name,
                            List.of(), 0, 0, 0, null)
                            .compose(ignored -> tagById(conn, tenantId, id));
                }))
                .recover(err -> Future.failedFuture(mapDuplicate(err, "MALL_MEMBER_TAG_NAME_EXISTS", "Member tag name already exists")));
    }

    private Future<JsonObject> deleteTag(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        long id = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return pool.withTransaction(conn -> lockTarget(conn, "mall_member_tag", tenantId, id, "tag")
                .compose(target -> conn.preparedQuery(
                                "SELECT COUNT(*) AS cnt FROM mall_member_tag_binding WHERE tenant_id = ? AND tag_id = ?")
                        .execute(Tuple.of(tenantId, id))
                        .compose(rows -> {
                            long count = rows.iterator().next().getLong("cnt");
                            if (count > 0) {
                                return Future.failedFuture(new ApiException(409, "MALL_MEMBER_TAG_IN_USE",
                                        "Member tag is referenced by " + count + " binding(s)"));
                            }
                            return conn.preparedQuery("DELETE FROM mall_member_tag WHERE tenant_id = ? AND id = ?")
                                    .execute(Tuple.of(tenantId, id))
                                    .compose(ignored -> insertAudit(conn, tenantId, principal.id(), "DELETE", "TAG",
                                            id, target.getString("name"), List.of(), 0, 0, 0, null))
                                    .map(ignored -> new JsonObject().put("deleted", true).put("id", Long.toString(id)));
                        })));
    }

    // ---------------- Groups ----------------
    private Future<JsonObject> listGroups(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        return pool.preparedQuery(groupSelect("") + " WHERE g.tenant_id = ? ORDER BY g.id DESC")
                .execute(Tuple.of(tenantId))
                .map(rows -> {
                    var items = new JsonArray();
                    for (Row row : rows) items.add(groupJson(row));
                    return new JsonObject().put("items", items);
                });
    }

    private Future<JsonObject> createGroup(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        JsonObject body = MallHttpSupport.body(ctx);
        String name = requireName(body.getString("name"));
        String description = optional(body.getString("description"), 255, "description");
        return pool.withTransaction(conn -> conn.preparedQuery("""
                        INSERT INTO mall_member_group (tenant_id, name, description, version, created_at, updated_at)
                        VALUES (?, ?, ?, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                        """).execute(Tuple.of(tenantId, name, description))
                .compose(rows -> {
                    long id = rows.property(MySQLClient.LAST_INSERTED_ID);
                    return insertAudit(conn, tenantId, principal.id(), "CREATE", "GROUP", id, name,
                            List.of(), 0, 0, 0, null)
                            .compose(ignored -> groupById(conn, tenantId, id));
                }))
                .recover(err -> Future.failedFuture(mapDuplicate(err, "MALL_MEMBER_GROUP_NAME_EXISTS", "Member group name already exists")));
    }

    private Future<JsonObject> updateGroup(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        long id = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        String name = requireName(body.getString("name"));
        String description = optional(body.getString("description"), 255, "description");
        return pool.withTransaction(conn -> conn.preparedQuery("""
                        UPDATE mall_member_group SET name = ?, description = ?,
                            version = version + 1, updated_at = UTC_TIMESTAMP(3)
                        WHERE tenant_id = ? AND id = ?
                        """).execute(Tuple.of(name, description, tenantId, id))
                .compose(rows -> {
                    if (rows.rowCount() == 0) return Future.failedFuture(notFound("group"));
                    return insertAudit(conn, tenantId, principal.id(), "UPDATE", "GROUP", id, name,
                            List.of(), 0, 0, 0, null)
                            .compose(ignored -> groupById(conn, tenantId, id));
                }))
                .recover(err -> Future.failedFuture(mapDuplicate(err, "MALL_MEMBER_GROUP_NAME_EXISTS", "Member group name already exists")));
    }

    private Future<JsonObject> deleteGroup(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        long id = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return pool.withTransaction(conn -> lockTarget(conn, "mall_member_group", tenantId, id, "group")
                .compose(target -> conn.preparedQuery(
                                "SELECT COUNT(*) AS cnt FROM mall_member_group_binding WHERE tenant_id = ? AND group_id = ?")
                        .execute(Tuple.of(tenantId, id))
                        .compose(rows -> {
                            long count = rows.iterator().next().getLong("cnt");
                            if (count > 0) {
                                return Future.failedFuture(new ApiException(409, "MALL_MEMBER_GROUP_IN_USE",
                                        "Member group is referenced by " + count + " binding(s)"));
                            }
                            return conn.preparedQuery("DELETE FROM mall_member_group WHERE tenant_id = ? AND id = ?")
                                    .execute(Tuple.of(tenantId, id))
                                    .compose(ignored -> insertAudit(conn, tenantId, principal.id(), "DELETE", "GROUP",
                                            id, target.getString("name"), List.of(), 0, 0, 0, null))
                                    .map(ignored -> new JsonObject().put("deleted", true).put("id", Long.toString(id)));
                        })));
    }

    // ---------------- Batch bindings ----------------
    private Future<JsonObject> batchBindTag(RoutingContext ctx) {
        return batchBind(ctx, true);
    }

    private Future<JsonObject> batchBindGroup(RoutingContext ctx) {
        return batchBind(ctx, false);
    }

    private Future<JsonObject> batchBind(RoutingContext ctx, boolean tag) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        long targetId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        String action = body.getString("action");
        if (!"ADD".equals(action) && !"REMOVE".equals(action)) {
            throw ApiException.invalid("action", "action must be ADD or REMOVE");
        }
        List<Long> memberIds = parseMemberIds(body.getJsonArray("memberIds"));
        String targetTable = tag ? "mall_member_tag" : "mall_member_group";
        String bindingTable = tag ? "mall_member_tag_binding" : "mall_member_group_binding";
        String idColumn = tag ? "tag_id" : "group_id";
        String targetType = tag ? "TAG" : "GROUP";
        return pool.withTransaction(conn -> lockTarget(conn, targetTable, tenantId, targetId, targetType.toLowerCase())
                .compose(target -> verifyMembersExist(conn, tenantId, memberIds)
                        .compose(ignored -> applyBindings(conn, bindingTable, idColumn, tenantId, targetId,
                                principal.id(), action, memberIds))
                        .compose(result -> insertAudit(conn, tenantId, principal.id(),
                                        action.equals("ADD") ? targetType + "_ADD" : targetType + "_REMOVE",
                                        targetType, targetId, target.getString("name"), memberIds,
                                        result.added(), result.removed(), result.skipped(), null)
                                .map(auditId -> new JsonObject()
                                        .put("requestedCount", memberIds.size())
                                        .put("addedCount", result.added())
                                        .put("removedCount", result.removed())
                                        .put("skippedCount", result.skipped())
                                        .put("memberIds", new JsonArray(memberIds.stream().map(String::valueOf).toList()))
                                        .put("auditId", Long.toUnsignedString(auditId))))));
    }

    private Future<Void> verifyMembersExist(SqlConnection conn, String tenantId, List<Long> memberIds) {
        String marks = String.join(",", java.util.Collections.nCopies(memberIds.size(), "?"));
        var args = new ArrayList<Object>();
        args.add(tenantId);
        args.addAll(memberIds);
        return conn.preparedQuery("SELECT COUNT(*) AS cnt FROM mall_member WHERE tenant_id = ? AND id IN (" + marks + ")")
                .execute(Tuple.from(args))
                .compose(rows -> {
                    long count = rows.iterator().next().getLong("cnt");
                    if (count != memberIds.size()) {
                        return Future.failedFuture(new ApiException(404, "MALL_MEMBER_NOT_FOUND",
                                "One or more members do not exist in current tenant"));
                    }
                    return Future.succeededFuture();
                });
    }

    private Future<BindingResult> applyBindings(SqlConnection conn, String bindingTable, String idColumn,
                                                String tenantId, long targetId, long actorId, String action,
                                                List<Long> memberIds) {
        Future<BindingResult> chain = Future.succeededFuture(new BindingResult(0, 0, 0));
        for (Long memberId : memberIds) {
            chain = chain.compose(prev -> {
                if ("ADD".equals(action)) {
                    return conn.preparedQuery("INSERT IGNORE INTO " + bindingTable
                                    + " (tenant_id, " + idColumn + ", member_id, created_by, created_at) VALUES (?, ?, ?, ?, UTC_TIMESTAMP(3))")
                            .execute(Tuple.of(tenantId, targetId, memberId, actorId))
                            .map(rows -> {
                                int added = rows.rowCount() > 0 ? 1 : 0;
                                return new BindingResult(prev.added() + added, prev.removed(), prev.skipped() + (added == 0 ? 1 : 0));
                            });
                }
                return conn.preparedQuery("DELETE FROM " + bindingTable
                                + " WHERE tenant_id = ? AND " + idColumn + " = ? AND member_id = ?")
                        .execute(Tuple.of(tenantId, targetId, memberId))
                        .map(rows -> {
                            int removed = rows.rowCount() > 0 ? 1 : 0;
                            return new BindingResult(prev.added(), prev.removed() + removed, prev.skipped() + (removed == 0 ? 1 : 0));
                        });
            });
        }
        return chain;
    }

    private record BindingResult(int added, int removed, int skipped) {}

    private Future<Long> insertAudit(SqlConnection conn, String tenantId, long actorId, String action,
                                     String targetType, long targetId, String targetName,
                                     List<Long> memberIds, int added, int removed, int skipped, String remark) {
        String json = new JsonArray(memberIds.stream().map(String::valueOf).toList()).encode();
        return conn.preparedQuery("""
                        INSERT INTO mall_member_audit_log
                            (tenant_id, actor_id, action, target_type, target_id, target_name,
                             member_ids_json, added_count, removed_count, skipped_count, remark, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3))
                        """).execute(Tuple.of(tenantId, actorId, action, targetType, targetId, targetName,
                                json, added, removed, skipped, remark))
                .map(rows -> rows.property(MySQLClient.LAST_INSERTED_ID));
    }

    private Future<JsonObject> listAuditLogs(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = page(params);
        int pageSize = pageSize(params);
        String targetType = (String) params.get("targetType");
        Long targetId = MallHttpSupport.parseOptionalId((String) params.get("targetId"), "targetId");
        var where = new StringBuilder(" WHERE tenant_id = ?");
        var args = new ArrayList<Object>();
        args.add(tenantId);
        if (targetType != null && !targetType.isBlank()) {
            where.append(" AND target_type = ?");
            args.add(targetType.strip().toUpperCase());
        }
        if (targetId != null) {
            where.append(" AND target_id = ?");
            args.add(targetId);
        }
        var pageArgs = new ArrayList<Object>(args);
        pageArgs.add(pageSize);
        pageArgs.add((page - 1) * pageSize);
        return pool.preparedQuery("SELECT COUNT(*) AS total FROM mall_member_audit_log" + where)
                .execute(Tuple.from(args))
                .compose(countRows -> {
                    long total = countRows.iterator().hasNext() ? countRows.iterator().next().getLong("total") : 0L;
                    return pool.preparedQuery("SELECT * FROM mall_member_audit_log" + where
                                    + " ORDER BY id DESC LIMIT ? OFFSET ?")
                            .execute(Tuple.from(pageArgs))
                            .map(rows -> {
                                var items = new JsonArray();
                                for (Row row : rows) {
                                    List<String> ids = parseStringList(row.getValue("member_ids_json"));
                                    items.add(new JsonObject()
                                            .put("id", Long.toUnsignedString(row.getLong("id")))
                                            .put("tenantId", row.getString("tenant_id"))
                                            .put("actorId", Long.toUnsignedString(row.getLong("actor_id")))
                                            .put("action", row.getString("action"))
                                            .put("targetType", row.getString("target_type"))
                                            .put("targetId", Long.toUnsignedString(row.getLong("target_id")))
                                            .put("targetName", row.getString("target_name"))
                                            .put("memberIds", new JsonArray(ids))
                                            .put("addedCount", row.getInteger("added_count"))
                                            .put("removedCount", row.getInteger("removed_count"))
                                            .put("skippedCount", row.getInteger("skipped_count"))
                                            .put("remark", row.getString("remark"))
                                            .put("createdAt", formatUtc(row.getLocalDateTime("created_at"))));
                                }
                                return new JsonObject().put("items", items).put("total", total)
                                        .put("page", page).put("pageSize", pageSize);
                            });
                });
    }

    // ---------------- Member detail ----------------
    private Future<JsonObject> memberDetail(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        long memberId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return requireMemberRow(tenantId, memberId).compose(memberRow ->
                Future.all(
                        listMemberTags(tenantId, memberId),
                        listMemberGroups(tenantId, memberId),
                        consumptionSummary(tenantId, memberId))
                        .map(all -> new JsonObject()
                                .put("member", memberJson(memberRow, true))
                                .put("tags", all.resultAt(0))
                                .put("groups", all.resultAt(1))
                                .put("summary", all.resultAt(2))));
    }

    private Future<JsonObject> memberOrders(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        long memberId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = page(params);
        int pageSize = pageSize(params);
        return requireMemberRow(tenantId, memberId).compose(member -> {
            String countSql = "SELECT COUNT(*) AS total FROM mall_order WHERE tenant_id = ? AND member_id = ?";
            String listSql = """
                    SELECT order_no, status, goods_amount_cents, shipping_amount_cents, payable_amount_cents,
                           refunded_amount_cents, paid_at, created_at
                    FROM mall_order WHERE tenant_id = ? AND member_id = ?
                    ORDER BY id DESC LIMIT ? OFFSET ?
                    """;
            return pool.preparedQuery(countSql).execute(Tuple.of(tenantId, memberId)).compose(countRows -> {
                long total = countRows.iterator().next().getLong("total");
                return pool.preparedQuery(listSql)
                        .execute(Tuple.of(tenantId, memberId, pageSize, (page - 1) * pageSize))
                        .map(rows -> {
                            var items = new JsonArray();
                            for (Row row : rows) {
                                long payable = row.getLong("payable_amount_cents");
                                long refunded = row.getLong("refunded_amount_cents");
                                items.add(new JsonObject()
                                        .put("orderNo", row.getString("order_no"))
                                        .put("status", row.getString("status"))
                                        .put("goodsAmountCents", row.getLong("goods_amount_cents"))
                                        .put("shippingAmountCents", row.getLong("shipping_amount_cents"))
                                        .put("payableAmountCents", payable)
                                        .put("refundedAmountCents", refunded)
                                        .put("netPaidAmountCents", Math.max(0L, payable - refunded))
                                        .put("paidAt", formatUtc(row.getLocalDateTime("paid_at")))
                                        .put("createdAt", formatUtc(row.getLocalDateTime("created_at"))));
                            }
                            return new JsonObject().put("items", items).put("total", total)
                                    .put("page", page).put("pageSize", pageSize);
                        });
            });
        });
    }

    private Future<JsonObject> memberAfterSales(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        long memberId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = page(params);
        int pageSize = pageSize(params);
        return requireMemberRow(tenantId, memberId).compose(member -> {
            String countSql = "SELECT COUNT(*) AS total FROM mall_after_sale WHERE tenant_id = ? AND member_id = ?";
            String listSql = """
                    SELECT after_sale_no, order_no, after_sale_type, status, refund_buyer_cents, created_at
                    FROM mall_after_sale WHERE tenant_id = ? AND member_id = ?
                    ORDER BY id DESC LIMIT ? OFFSET ?
                    """;
            return pool.preparedQuery(countSql).execute(Tuple.of(tenantId, memberId)).compose(countRows -> {
                long total = countRows.iterator().next().getLong("total");
                return pool.preparedQuery(listSql)
                        .execute(Tuple.of(tenantId, memberId, pageSize, (page - 1) * pageSize))
                        .map(rows -> {
                            var items = new JsonArray();
                            for (Row row : rows) {
                                items.add(new JsonObject()
                                        .put("afterSaleNo", row.getString("after_sale_no"))
                                        .put("orderNo", row.getString("order_no"))
                                        .put("afterSaleType", row.getString("after_sale_type"))
                                        .put("status", row.getString("status"))
                                        .put("refundBuyerCents", row.getLong("refund_buyer_cents"))
                                        .put("createdAt", formatUtc(row.getLocalDateTime("created_at"))));
                            }
                            return new JsonObject().put("items", items).put("total", total)
                                    .put("page", page).put("pageSize", pageSize);
                        });
            });
        });
    }

    private Future<JsonObject> memberCoupons(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.adminScope(ctx, principal).tenantId();
        long memberId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return requireMemberRow(tenantId, memberId).compose(member -> pool.preparedQuery("""
                        SELECT u.coupon_no, t.name AS template_name, t.discount_type, t.threshold_cents,
                               t.discount_value, u.status, u.valid_from, u.valid_to, u.created_at
                        FROM mall_user_coupon u
                        JOIN mall_coupon_template t ON t.tenant_id = u.tenant_id AND t.id = u.template_id
                        WHERE u.tenant_id = ? AND u.member_id = ?
                        ORDER BY u.id DESC LIMIT 200
                        """).execute(Tuple.of(tenantId, memberId))
                .map(rows -> {
                    var items = new JsonArray();
                    for (Row row : rows) {
                        items.add(new JsonObject()
                                .put("couponNo", row.getString("coupon_no"))
                                .put("templateName", row.getString("template_name"))
                                .put("discountType", row.getString("discount_type"))
                                .put("thresholdCents", row.getLong("threshold_cents"))
                                .put("discountValue", row.getLong("discount_value"))
                                .put("status", row.getString("status"))
                                .put("validFrom", formatUtc(row.getLocalDateTime("valid_from")))
                                .put("validTo", formatUtc(row.getLocalDateTime("valid_to")))
                                .put("createdAt", formatUtc(row.getLocalDateTime("created_at"))));
                    }
                    return new JsonObject().put("items", items);
                }));
    }

    private Future<JsonArray> listMemberTags(String tenantId, long memberId) {
        return pool.preparedQuery(tagSelect("") + """
                 JOIN mall_member_tag_binding b ON b.tenant_id = t.tenant_id AND b.tag_id = t.id AND b.member_id = ?
                 WHERE t.tenant_id = ? ORDER BY t.id DESC
                """).execute(Tuple.of(memberId, tenantId))
                .map(rows -> {
                    var items = new JsonArray();
                    for (Row row : rows) items.add(tagJson(row));
                    return items;
                });
    }

    private Future<JsonArray> listMemberGroups(String tenantId, long memberId) {
        return pool.preparedQuery(groupSelect("") + """
                 JOIN mall_member_group_binding b ON b.tenant_id = g.tenant_id AND b.group_id = g.id AND b.member_id = ?
                 WHERE g.tenant_id = ? ORDER BY g.id DESC
                """).execute(Tuple.of(memberId, tenantId))
                .map(rows -> {
                    var items = new JsonArray();
                    for (Row row : rows) items.add(groupJson(row));
                    return items;
                });
    }

    private Future<JsonObject> consumptionSummary(String tenantId, long memberId) {
        Future<JsonObject> orderAgg = pool.preparedQuery("""
                        SELECT COUNT(*) AS order_count,
                               COALESCE(SUM(CASE WHEN paid_at IS NOT NULL THEN 1 ELSE 0 END), 0) AS paid_order_count,
                               COALESCE(SUM(CASE WHEN paid_at IS NOT NULL THEN payable_amount_cents ELSE 0 END), 0) AS paid_amount_cents,
                               COALESCE(SUM(CASE WHEN paid_at IS NOT NULL THEN refunded_amount_cents ELSE 0 END), 0) AS refunded_amount_cents
                        FROM mall_order WHERE tenant_id = ? AND member_id = ?
                        """).execute(Tuple.of(tenantId, memberId))
                .map(rows -> {
                    Row row = rows.iterator().next();
                    long paid = row.getLong("paid_amount_cents");
                    long refunded = row.getLong("refunded_amount_cents");
                    return new JsonObject()
                            .put("orderCount", row.getLong("order_count"))
                            .put("paidOrderCount", row.getLong("paid_order_count"))
                            .put("paidAmountCents", paid)
                            .put("refundedAmountCents", refunded)
                            .put("netPaidAmountCents", Math.max(0L, paid - refunded));
                });
        Future<Long> afterSaleCount = pool.preparedQuery(
                        "SELECT COUNT(*) AS cnt FROM mall_after_sale WHERE tenant_id = ? AND member_id = ?")
                .execute(Tuple.of(tenantId, memberId))
                .map(rows -> rows.iterator().next().getLong("cnt"));
        Future<Row> couponCount = pool.preparedQuery("""
                        SELECT COUNT(*) AS total,
                               COALESCE(SUM(CASE WHEN status = 'AVAILABLE' THEN 1 ELSE 0 END), 0) AS available
                        FROM mall_user_coupon WHERE tenant_id = ? AND member_id = ?
                        """).execute(Tuple.of(tenantId, memberId)).map(rows -> rows.iterator().next());
        return Future.all(orderAgg, afterSaleCount, couponCount).map(all -> {
            JsonObject result = all.resultAt(0);
            Row c = all.resultAt(2);
            return result.put("afterSaleCount", all.resultAt(1))
                    .put("couponCount", c.getLong("total"))
                    .put("availableCouponCount", c.getLong("available"));
        });
    }

    // ---------------- helpers ----------------
    private Future<Row> requireMemberRow(String tenantId, long memberId) {
        return pool.preparedQuery("SELECT * FROM mall_member WHERE tenant_id = ? AND id = ?")
                .execute(Tuple.of(tenantId, memberId))
                .compose(rows -> {
                    if (!rows.iterator().hasNext()) {
                        return Future.failedFuture(new ApiException(404, "MALL_MEMBER_NOT_FOUND",
                                "Member does not exist: " + memberId));
                    }
                    return Future.succeededFuture(rows.iterator().next());
                });
    }

    private Future<Row> targetById(SqlConnection conn, String table, String tenantId, long id) {
        return conn.preparedQuery("SELECT id, name FROM " + table + " WHERE tenant_id = ? AND id = ?")
                .execute(Tuple.of(tenantId, id))
                .compose(rows -> {
                    if (!rows.iterator().hasNext()) {
                        return Future.failedFuture(notFound(table.contains("tag") ? "tag" : "group"));
                    }
                    return Future.succeededFuture(rows.iterator().next());
                });
    }

    private Future<JsonObject> lockTarget(SqlConnection conn, String table, String tenantId, long id, String kind) {
        return conn.preparedQuery("SELECT * FROM " + table + " WHERE tenant_id = ? AND id = ? FOR UPDATE")
                .execute(Tuple.of(tenantId, id))
                .compose(rows -> {
                    if (!rows.iterator().hasNext()) {
                        return Future.failedFuture(notFound(kind));
                    }
                    Row row = rows.iterator().next();
                    return Future.succeededFuture(new JsonObject()
                            .put("id", Long.toUnsignedString(row.getLong("id")))
                            .put("name", row.getString("name")));
                });
    }

    private Future<JsonObject> tagById(SqlConnection conn, String tenantId, long id) {
        return conn.preparedQuery("SELECT t.*, (SELECT COUNT(*) FROM mall_member_tag_binding b"
                        + " WHERE b.tenant_id = t.tenant_id AND b.tag_id = t.id) AS member_count"
                        + " FROM mall_member_tag t WHERE t.tenant_id = ? AND t.id = ?")
                .execute(Tuple.of(tenantId, id))
                .map(rows -> tagJson(rows.iterator().next()));
    }

    private Future<JsonObject> groupById(SqlConnection conn, String tenantId, long id) {
        return conn.preparedQuery("SELECT g.*, (SELECT COUNT(*) FROM mall_member_group_binding b"
                        + " WHERE b.tenant_id = g.tenant_id AND b.group_id = g.id) AS member_count"
                        + " FROM mall_member_group g WHERE g.tenant_id = ? AND g.id = ?")
                .execute(Tuple.of(tenantId, id))
                .map(rows -> groupJson(rows.iterator().next()));
    }

    private static String tagSelect(String suffix) {
        return "SELECT t.*, (SELECT COUNT(*) FROM mall_member_tag_binding b"
                + " WHERE b.tenant_id = t.tenant_id AND b.tag_id = t.id) AS member_count FROM mall_member_tag t" + suffix;
    }

    private static String groupSelect(String suffix) {
        return "SELECT g.*, (SELECT COUNT(*) FROM mall_member_group_binding b"
                + " WHERE b.tenant_id = g.tenant_id AND b.group_id = g.id) AS member_count FROM mall_member_group g" + suffix;
    }

    private static JsonObject tagJson(Row row) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(row.getLong("id")))
                .put("tenantId", row.getString("tenant_id"))
                .put("name", row.getString("name"))
                .put("color", row.getString("color"))
                .put("description", row.getString("description"))
                .put("memberCount", row.getLong("member_count"))
                .put("version", row.getLong("version"))
                .put("createdAt", formatUtc(row.getLocalDateTime("created_at")))
                .put("updatedAt", formatUtc(row.getLocalDateTime("updated_at")));
    }

    private static JsonObject groupJson(Row row) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(row.getLong("id")))
                .put("tenantId", row.getString("tenant_id"))
                .put("name", row.getString("name"))
                .put("description", row.getString("description"))
                .put("memberCount", row.getLong("member_count"))
                .put("version", row.getLong("version"))
                .put("createdAt", formatUtc(row.getLocalDateTime("created_at")))
                .put("updatedAt", formatUtc(row.getLocalDateTime("updated_at")));
    }

    private static JsonObject memberJson(Row row, boolean maskMobile) {
        String mobile = row.getString("mobile");
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(row.getLong("id")))
                .put("tenantId", row.getString("tenant_id"))
                .put("memberNo", row.getString("member_no"))
                .put("mobile", maskMobile ? maskMobile(mobile) : mobile)
                .put("nickname", row.getString("nickname"))
                .put("status", row.getString("status"))
                .put("registerChannel", row.getString("register_channel"))
                .put("tokenVersion", row.getLong("token_version"))
                .put("version", row.getLong("version"))
                .put("createdAt", formatUtc(row.getLocalDateTime("created_at")))
                .put("updatedAt", formatUtc(row.getLocalDateTime("updated_at")));
        if (row.getString("avatar_url") != null) json.put("avatarUrl", row.getString("avatar_url"));
        if (row.getString("ledger_account_no") != null) json.put("ledgerAccountNo", row.getString("ledger_account_no"));
        if (row.getLocalDateTime("last_login_at") != null) {
            json.put("lastLoginAt", formatUtc(row.getLocalDateTime("last_login_at")));
        }
        return json;
    }

    static String maskMobile(String mobile) {
        if (mobile == null || mobile.length() < 7) return "****";
        return mobile.substring(0, 3) + "****" + mobile.substring(mobile.length() - 4);
    }

    private static String requireName(String raw) {
        if (raw == null || raw.isBlank()) throw ApiException.invalid("name", "name is required");
        String trimmed = raw.strip();
        if (trimmed.codePointCount(0, trimmed.length()) > 64) {
            throw ApiException.invalid("name", "name exceeds 64 characters");
        }
        return trimmed;
    }

    private static String optional(String raw, int maxLength, String field) {
        if (raw == null) return null;
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) return null;
        if (trimmed.length() > maxLength) {
            throw ApiException.invalid(field, field + " exceeds " + maxLength + " characters");
        }
        return trimmed;
    }

    private static List<Long> parseMemberIds(JsonArray array) {
        if (array == null || array.isEmpty()) throw ApiException.invalid("memberIds", "memberIds is required");
        if (array.size() > 200) throw ApiException.invalid("memberIds", "memberIds allows at most 200 items");
        var ordered = new LinkedHashSet<Long>();
        for (int i = 0; i < array.size(); i++) {
            Object val = array.getValue(i);
            long id;
            if (val instanceof Number n) {
                id = n.longValue();
            } else {
                id = MallHttpSupport.parsePositiveIdFromField(String.valueOf(val), "memberIds");
            }
            if (id <= 0) throw ApiException.invalid("memberIds", "memberIds must be positive");
            ordered.add(id);
        }
        if (ordered.isEmpty()) throw ApiException.invalid("memberIds", "memberIds is required");
        return List.copyOf(ordered);
    }

    private static Throwable mapDuplicate(Throwable err, String code, String message) {
        Throwable cause = err;
        while (cause != null) {
            String msg = cause.getMessage() == null ? "" : cause.getMessage();
            if (msg.contains("Duplicate") || msg.contains("uk_mall_member_")) {
                return new ApiException(409, code, message);
            }
            cause = cause.getCause();
        }
        return err;
    }

    private static ApiException notFound(String kind) {
        return new ApiException(404, kind.equals("tag") ? "MALL_MEMBER_TAG_NOT_FOUND" : "MALL_MEMBER_GROUP_NOT_FOUND",
                "Member " + kind + " not found");
    }

    private static List<String> parseStringList(Object val) {
        if (val == null) return List.of();
        JsonArray arr;
        if (val instanceof JsonArray ja) arr = ja;
        else if (val instanceof String str) arr = str.isBlank() ? new JsonArray() : new JsonArray(str);
        else if (val instanceof List<?> list) arr = new JsonArray(new ArrayList<>(list));
        else return List.of();
        var out = new ArrayList<String>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            String s = arr.getString(i);
            if (s != null) out.add(s);
        }
        return out;
    }

    private static String formatUtc(LocalDateTime value) {
        return value == null ? null : MallJson.utc(value.toInstant(ZoneOffset.UTC));
    }

    private static int page(Map<String, Object> params) {
        return Math.max(1, ((Number) params.getOrDefault("page", 1)).intValue());
    }

    private static int pageSize(Map<String, Object> params) {
        return Math.max(1, Math.min(100, ((Number) params.getOrDefault("pageSize", 20)).intValue()));
    }
}
