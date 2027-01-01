package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.SeckillActivity;
import io.ledgermall.core.model.SeckillActivityStatus;
import io.ledgermall.core.model.SeckillItem;
import io.ledgermall.core.model.SeckillItemStatus;
import io.ledgermall.core.service.SqlMerchantGuard.SqlFilterClause;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.ledgermall.core.internal.MallSql.*;

final class SeckillRepository {
    private static final String ACT_COLUMNS = """
            id, tenant_id, merchant_id, title, start_at, end_at, status, version, created_at, updated_at
            """;

    private static final String ITEM_COLUMNS = """
            si.id, si.tenant_id, si.activity_id, si.merchant_id, si.spu_id, si.sku_id,
            p.title AS spu_title, k.sku_name, k.sale_price_cents,
            si.seckill_price_cents, si.total_stock, si.remaining_stock,
            si.once_limit, si.user_total_limit, si.sort_order, si.status,
            si.version, si.created_at, si.updated_at
            """;

    record SeckillOrderRec(long id, String tenantId, String payOrderNo, long activityId,
                           long seckillItemId, long memberId, long skuId, int quantity,
                           long seckillPriceCents, String status) {}

    record SkuInfo(long skuId, long spuId, long merchantId, String skuStatus, String saleStatus, String auditStatus) {}

    Future<SkuInfo> findSkuInfo(SqlClient client, String tenantId, long skuId) {
        return first(client, """
                        SELECT k.id AS sku_id, k.spu_id, k.merchant_id,
                               k.status AS sku_status, p.sale_status, p.audit_status
                        FROM mall_sku k
                        JOIN mall_spu p ON p.id = k.spu_id AND p.tenant_id = k.tenant_id
                        WHERE k.tenant_id = ? AND k.id = ?
                        """, tenantId, skuId)
                .map(row -> row == null ? null : new SkuInfo(
                        row.getLong("sku_id"),
                        row.getLong("spu_id"),
                        row.getLong("merchant_id"),
                        row.getString("sku_status"),
                        row.getString("sale_status"),
                        row.getString("audit_status")));
    }

    Future<SeckillActivity> insertActivity(SqlConnection conn, String tenantId, long merchantId, String title,
                                           Instant startAt, Instant endAt, SeckillActivityStatus status) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_seckill_activity
                    (tenant_id, merchant_id, title, start_at, end_at, status, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?)
                """, tenantId, merchantId, title, utc(startAt), utc(endAt), status.name(), now, now)
                .compose(res -> findActivityById(conn, tenantId, insertedId(res)));
    }

    Future<Integer> updateActivity(SqlConnection conn, String tenantId, long activityId, String title,
                                   Instant startAt, Instant endAt, SeckillActivityStatus status, long expectedVersion) {
        return query(conn, """
                UPDATE mall_seckill_activity
                SET title = ?,
                    start_at = ?,
                    end_at = ?,
                    status = ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ? AND version = ?
                """, title, utc(startAt), utc(endAt), status.name(), tenantId, activityId, expectedVersion)
                .map(res -> res.rowCount());
    }

    Future<SeckillActivity> findActivityById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT " + ACT_COLUMNS + " FROM mall_seckill_activity WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapActivity(row));
    }

    Future<SeckillActivity> lockActivityById(SqlConnection conn, String tenantId, long id) {
        return first(conn, "SELECT " + ACT_COLUMNS
                        + " FROM mall_seckill_activity WHERE tenant_id = ? AND id = ? FOR UPDATE",
                tenantId, id).map(row -> row == null ? null : mapActivity(row));
    }

    Future<PageResult<SeckillActivity>> listActivities(SqlClient client, String tenantId,
                                                       SqlFilterClause scopeFilter,
                                                       Long merchantId, SeckillActivityStatus status,
                                                       int page, int pageSize) {
        var where = new StringBuilder(" WHERE tenant_id = ?").append(scopeFilter.sqlFragment());
        var params = new ArrayList<Object>();
        params.add(tenantId);
        params.addAll(scopeFilter.params());
        if (merchantId != null) {
            where.append(" AND merchant_id = ?");
            params.add(merchantId);
        }
        if (status != null) {
            where.append(" AND status = ?");
            params.add(status.name());
        }
        String countSql = "SELECT COUNT(*) FROM mall_seckill_activity" + where;
        int offset = (page - 1) * pageSize;
        var dataParams = new ArrayList<Object>(params);
        dataParams.add(pageSize);
        dataParams.add(offset);
        String dataSql = "SELECT " + ACT_COLUMNS + " FROM mall_seckill_activity" + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?";
        return client.preparedQuery(countSql).execute(Tuple.from(params)).compose(countRs -> {
            long total = countRs.iterator().next().getLong(0);
            if (total == 0L) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
            }
            return client.preparedQuery(dataSql).execute(Tuple.from(dataParams))
                    .map(rs -> new PageResult<>(rows(rs, SeckillRepository::mapActivity), total, page, pageSize));
        });
    }

    Future<List<SeckillActivity>> listStoreActiveActivities(SqlClient client, String tenantId) {
        return query(client, "SELECT " + ACT_COLUMNS + """
                FROM mall_seckill_activity
                WHERE tenant_id = ? AND status = 'ACTIVE' AND end_at > UTC_TIMESTAMP(3)
                ORDER BY start_at ASC, id DESC
                LIMIT 50
                """, tenantId).map(rs -> rows(rs, SeckillRepository::mapActivity));
    }

    Future<SeckillItem> upsertItem(SqlConnection conn, String tenantId, long activityId, long merchantId,
                                   long spuId, long skuId, long seckillPriceCents, int totalStock,
                                   int onceLimit, int userTotalLimit, int sortOrder, SeckillItemStatus status) {
        var now = now();
        return first(conn, """
                        SELECT id, total_stock, remaining_stock FROM mall_seckill_item
                        WHERE tenant_id = ? AND activity_id = ? AND sku_id = ?
                        FOR UPDATE
                        """, tenantId, activityId, skuId)
                .compose(existing -> {
                    if (existing == null) {
                        return query(conn, """
                                        INSERT INTO mall_seckill_item
                                            (tenant_id, activity_id, merchant_id, spu_id, sku_id,
                                             seckill_price_cents, total_stock, remaining_stock,
                                             once_limit, user_total_limit, sort_order, status,
                                             version, created_at, updated_at)
                                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                                        """, tenantId, activityId, merchantId, spuId, skuId,
                                        seckillPriceCents, totalStock, totalStock,
                                        onceLimit, userTotalLimit, sortOrder, status.name(), now, now)
                                .compose(res -> findItemById(conn, tenantId, insertedId(res)));
                    }
                    long itemId = existing.getLong("id");
                    int oldTotal = existing.getInteger("total_stock");
                    int oldRemaining = existing.getInteger("remaining_stock");
                    int used = Math.max(0, oldTotal - oldRemaining);
                    if (totalStock < used) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.INVALID_ARGUMENT, "totalStock",
                                "totalStock cannot be lower than consumed/reserved stock " + used));
                    }
                    int nextRemaining = totalStock - used;
                    return query(conn, """
                                    UPDATE mall_seckill_item
                                    SET seckill_price_cents = ?,
                                        total_stock = ?,
                                        remaining_stock = ?,
                                        once_limit = ?,
                                        user_total_limit = ?,
                                        sort_order = ?,
                                        status = ?,
                                        version = version + 1,
                                        updated_at = UTC_TIMESTAMP(3)
                                    WHERE tenant_id = ? AND id = ?
                                    """, seckillPriceCents, totalStock, nextRemaining,
                                    onceLimit, userTotalLimit, sortOrder, status.name(), tenantId, itemId)
                            .compose(ignored -> findItemById(conn, tenantId, itemId));
                });
    }

    Future<SeckillItem> findItemById(SqlClient client, String tenantId, long itemId) {
        return first(client, """
                SELECT %s
                FROM mall_seckill_item si
                JOIN mall_spu p ON p.id = si.spu_id AND p.tenant_id = si.tenant_id
                JOIN mall_sku k ON k.id = si.sku_id AND k.tenant_id = si.tenant_id
                WHERE si.tenant_id = ? AND si.id = ?
                """.formatted(ITEM_COLUMNS), tenantId, itemId)
                .map(row -> row == null ? null : mapItem(row));
    }

    Future<SeckillItem> findItemByActivityAndSku(SqlClient client, String tenantId, long activityId, long skuId) {
        return first(client, """
                SELECT %s
                FROM mall_seckill_item si
                JOIN mall_spu p ON p.id = si.spu_id AND p.tenant_id = si.tenant_id
                JOIN mall_sku k ON k.id = si.sku_id AND k.tenant_id = si.tenant_id
                WHERE si.tenant_id = ? AND si.activity_id = ? AND si.sku_id = ?
                """.formatted(ITEM_COLUMNS), tenantId, activityId, skuId)
                .map(row -> row == null ? null : mapItem(row));
    }

    Future<List<SeckillItem>> findItemsByActivityId(SqlClient client, String tenantId, long activityId,
                                                    boolean activeOnly) {
        String activeClause = activeOnly ? " AND si.status = 'ACTIVE'" : "";
        return query(client, """
                SELECT %s
                FROM mall_seckill_item si
                JOIN mall_spu p ON p.id = si.spu_id AND p.tenant_id = si.tenant_id
                JOIN mall_sku k ON k.id = si.sku_id AND k.tenant_id = si.tenant_id
                WHERE si.tenant_id = ? AND si.activity_id = ?%s
                ORDER BY si.sort_order ASC, si.id ASC
                """.formatted(ITEM_COLUMNS, activeClause), tenantId, activityId)
                .map(rs -> rows(rs, SeckillRepository::mapItem));
    }

    Future<Map<Long, List<SeckillItem>>> findItemsByActivityIds(SqlClient client, String tenantId,
                                                                List<Long> activityIds, boolean activeOnly) {
        if (activityIds == null || activityIds.isEmpty()) {
            return Future.succeededFuture(Map.of());
        }
        String marks = String.join(",", Collections.nCopies(activityIds.size(), "?"));
        String activeClause = activeOnly ? " AND si.status = 'ACTIVE'" : "";
        var params = new ArrayList<Object>(activityIds.size() + 1);
        params.add(tenantId);
        params.addAll(activityIds);
        return client.preparedQuery("""
                SELECT %s
                FROM mall_seckill_item si
                JOIN mall_spu p ON p.id = si.spu_id AND p.tenant_id = si.tenant_id
                JOIN mall_sku k ON k.id = si.sku_id AND k.tenant_id = si.tenant_id
                WHERE si.tenant_id = ? AND si.activity_id IN (%s)%s
                ORDER BY si.sort_order ASC, si.id ASC
                """.formatted(ITEM_COLUMNS, marks, activeClause)).execute(Tuple.from(params))
                .map(rs -> {
                    var grouped = new LinkedHashMap<Long, List<SeckillItem>>();
                    for (Row row : rs) {
                        SeckillItem item = mapItem(row);
                        grouped.computeIfAbsent(item.activityId(), ignored -> new ArrayList<>()).add(item);
                    }
                    return grouped;
                });
    }

    Future<Integer> decrementRemainingStock(SqlConnection conn, String tenantId, long seckillItemId, int quantity) {
        return query(conn, """
                UPDATE mall_seckill_item
                SET remaining_stock = remaining_stock - ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ? AND remaining_stock >= ?
                """, quantity, tenantId, seckillItemId, quantity).map(res -> res.rowCount());
    }

    Future<Void> insertSeckillOrder(SqlConnection conn, String tenantId, String payOrderNo,
                                    long activityId, long seckillItemId, long memberId,
                                    long skuId, int quantity, long seckillPriceCents) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_seckill_order
                    (tenant_id, pay_order_no, activity_id, seckill_item_id, member_id, sku_id,
                     quantity, seckill_price_cents, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'RESERVED', ?, ?)
                """, tenantId, payOrderNo, activityId, seckillItemId, memberId, skuId,
                quantity, seckillPriceCents, now, now).mapEmpty();
    }

    Future<Void> confirmSeckillOrders(SqlConnection conn, String tenantId, String payOrderNo) {
        return query(conn, """
                UPDATE mall_seckill_order
                SET status = 'CONFIRMED', updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND pay_order_no = ? AND status = 'RESERVED'
                """, tenantId, payOrderNo).mapEmpty();
    }

    Future<List<SeckillOrderRec>> releaseSeckillOrders(SqlConnection conn, String tenantId, String payOrderNo) {
        return query(conn, """
                SELECT id, tenant_id, pay_order_no, activity_id, seckill_item_id, member_id,
                       sku_id, quantity, seckill_price_cents, status
                FROM mall_seckill_order
                WHERE tenant_id = ? AND pay_order_no = ? AND status = 'RESERVED'
                ORDER BY id ASC
                FOR UPDATE
                """, tenantId, payOrderNo)
                .compose(rs -> {
                    List<SeckillOrderRec> reserved = rows(rs, SeckillRepository::mapOrderRec);
                    if (reserved.isEmpty()) {
                        return Future.succeededFuture(List.of());
                    }
                    Future<Void> chain = query(conn, """
                            UPDATE mall_seckill_order
                            SET status = 'RELEASED', updated_at = UTC_TIMESTAMP(3)
                            WHERE tenant_id = ? AND pay_order_no = ? AND status = 'RESERVED'
                            """, tenantId, payOrderNo).mapEmpty();
                    for (SeckillOrderRec rec : reserved) {
                        chain = chain.compose(v -> query(conn, """
                                UPDATE mall_seckill_item
                                SET remaining_stock = LEAST(total_stock, remaining_stock + ?),
                                    version = version + 1,
                                    updated_at = UTC_TIMESTAMP(3)
                                WHERE tenant_id = ? AND id = ?
                                """, rec.quantity(), tenantId, rec.seckillItemId()).mapEmpty());
                    }
                    return chain.map(reserved);
                });
    }

    private static SeckillActivity mapActivity(Row row) {
        return new SeckillActivity(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getString("title"),
                instant(row, "start_at"),
                instant(row, "end_at"),
                SeckillActivityStatus.valueOf(row.getString("status")),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static SeckillItem mapItem(Row row) {
        return new SeckillItem(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("activity_id"),
                row.getLong("merchant_id"),
                row.getLong("spu_id"),
                row.getLong("sku_id"),
                row.getString("spu_title"),
                row.getString("sku_name"),
                row.getLong("sale_price_cents"),
                row.getLong("seckill_price_cents"),
                row.getInteger("total_stock"),
                row.getInteger("remaining_stock"),
                row.getInteger("once_limit"),
                row.getInteger("user_total_limit"),
                row.getInteger("sort_order"),
                SeckillItemStatus.valueOf(row.getString("status")),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static SeckillOrderRec mapOrderRec(Row row) {
        return new SeckillOrderRec(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("pay_order_no"),
                row.getLong("activity_id"),
                row.getLong("seckill_item_id"),
                row.getLong("member_id"),
                row.getLong("sku_id"),
                row.getInteger("quantity"),
                row.getLong("seckill_price_cents"),
                row.getString("status"));
    }
}
