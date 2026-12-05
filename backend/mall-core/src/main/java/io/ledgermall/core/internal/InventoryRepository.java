package io.ledgermall.core.internal;

import io.ledgermall.core.model.Inventory;
import io.ledgermall.core.model.InventoryChangeType;
import io.ledgermall.core.model.InventoryLog;
import io.ledgermall.core.model.InventoryReservation;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ReservationStatus;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.ledgermall.core.internal.MallSql.*;

final class InventoryRepository {
    private static final String INVENTORY_COLUMNS = """
            sku_id, tenant_id, merchant_id, warehouse_code, available_qty, reserved_qty, sold_qty,
            version, updated_at
            """;

    private static final String RESERVATION_COLUMNS = """
            id, tenant_id, merchant_id, reservation_no, biz_type, biz_no, sku_id, qty, status,
            expires_at, confirmed_at, released_at, release_reason, version, created_at, updated_at
            """;

    private static final String LOG_COLUMNS = """
            id, tenant_id, merchant_id, sku_id, change_type, biz_no, idempotency_key,
            delta_available, delta_reserved, operator_id, remark, created_at
            """;

    Future<Inventory> findBySkuId(SqlClient client, String tenantId, long skuId) {
        return first(client, "SELECT " + INVENTORY_COLUMNS + " FROM mall_inventory WHERE tenant_id = ? AND sku_id = ?",
                tenantId, skuId).map(row -> row == null ? null : mapInventory(row));
    }

    Future<Map<Long, Long>> findMerchantIdsBySkuIds(SqlClient client, String tenantId, List<Long> skuIds) {
        if (skuIds.isEmpty()) {
            return Future.succeededFuture(Map.of());
        }
        var placeholders = new StringBuilder();
        var args = new ArrayList<Object>(skuIds.size() + 1);
        args.add(tenantId);
        for (int i = 0; i < skuIds.size(); i++) {
            if (i > 0) {
                placeholders.append(',');
            }
            placeholders.append('?');
            args.add(skuIds.get(i));
        }
        String sql = "SELECT sku_id, merchant_id FROM mall_inventory WHERE tenant_id = ? AND sku_id IN ("
                + placeholders + ") ORDER BY sku_id ASC";
        return query(client, sql, args.toArray()).map(rs -> {
            var map = new LinkedHashMap<Long, Long>();
            rs.forEach(row -> map.put(row.getLong("sku_id"), row.getLong("merchant_id")));
            return map;
        });
    }

    Future<Void> insertReservation(SqlConnection conn, String tenantId, long merchantId, String reservationNo,
                                   String bizType, String bizNo, long skuId, long qty, Instant expiresAt) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_inventory_reservation
                    (tenant_id, merchant_id, reservation_no, biz_type, biz_no, sku_id, qty, status,
                     expires_at, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'RESERVED', ?, 1, ?, ?)
                """, tenantId, merchantId, reservationNo, bizType, bizNo, skuId, qty,
                utc(expiresAt), now, now).mapEmpty();
    }

    Future<List<InventoryReservation>> findReservations(SqlClient client, String tenantId, String reservationNo) {
        return query(client, "SELECT " + RESERVATION_COLUMNS
                        + " FROM mall_inventory_reservation WHERE tenant_id = ? AND reservation_no = ? "
                        + "ORDER BY sku_id ASC", tenantId, reservationNo)
                .map(rs -> rows(rs, InventoryRepository::mapReservation));
    }

    Future<List<InventoryReservation>> lockReservations(SqlConnection conn, String tenantId, String reservationNo) {
        return query(conn, "SELECT " + RESERVATION_COLUMNS
                        + " FROM mall_inventory_reservation WHERE tenant_id = ? AND reservation_no = ? "
                        + "ORDER BY sku_id ASC FOR UPDATE", tenantId, reservationNo)
                .map(rs -> rows(rs, InventoryRepository::mapReservation));
    }

    Future<Integer> markReservationConfirmed(SqlConnection conn, long reservationId) {
        var now = now();
        return query(conn, """
                UPDATE mall_inventory_reservation
                SET status = 'CONFIRMED', confirmed_at = ?, version = version + 1, updated_at = ?
                WHERE id = ? AND status = 'RESERVED'
                """, now, now, reservationId).map(io.vertx.sqlclient.RowSet::rowCount);
    }

    Future<Integer> markReservationReleased(SqlConnection conn, long reservationId, String releaseReason) {
        var now = now();
        return query(conn, """
                UPDATE mall_inventory_reservation
                SET status = 'RELEASED', released_at = ?, release_reason = ?, version = version + 1, updated_at = ?
                WHERE id = ? AND status = 'RESERVED'
                """, now, releaseReason, now, reservationId).map(io.vertx.sqlclient.RowSet::rowCount);
    }

    Future<Integer> reserveStock(SqlConnection conn, String tenantId, long skuId, long qty) {
        return query(conn, """
                UPDATE mall_inventory
                SET available_qty = available_qty - ?, reserved_qty = reserved_qty + ?,
                    version = version + 1, updated_at = ?
                WHERE sku_id = ? AND tenant_id = ? AND available_qty >= ?
                """, qty, qty, now(), skuId, tenantId, qty).map(io.vertx.sqlclient.RowSet::rowCount);
    }

    Future<Integer> confirmStock(SqlConnection conn, String tenantId, long skuId, long qty) {
        return query(conn, """
                UPDATE mall_inventory
                SET reserved_qty = reserved_qty - ?, sold_qty = sold_qty + ?,
                    version = version + 1, updated_at = ?
                WHERE sku_id = ? AND tenant_id = ? AND reserved_qty >= ?
                """, qty, qty, now(), skuId, tenantId, qty).map(io.vertx.sqlclient.RowSet::rowCount);
    }

    Future<Integer> releaseStock(SqlConnection conn, String tenantId, long skuId, long qty) {
        return query(conn, """
                UPDATE mall_inventory
                SET reserved_qty = reserved_qty - ?, available_qty = available_qty + ?,
                    version = version + 1, updated_at = ?
                WHERE sku_id = ? AND tenant_id = ? AND reserved_qty >= ?
                """, qty, qty, now(), skuId, tenantId, qty).map(io.vertx.sqlclient.RowSet::rowCount);
    }

    Future<Integer> adjustAvailableStock(SqlConnection conn, String tenantId, long merchantId,
                                         long skuId, long deltaQty) {
        return query(conn, """
                UPDATE mall_inventory
                SET available_qty = available_qty + ?, version = version + 1, updated_at = ?
                WHERE sku_id = ? AND tenant_id = ? AND merchant_id = ? AND available_qty + ? >= 0
                """, deltaQty, now(), skuId, tenantId, merchantId, deltaQty)
                .map(io.vertx.sqlclient.RowSet::rowCount);
    }

    Future<Integer> restockAvailableStock(SqlConnection conn, String tenantId, long skuId, long qty) {
        return query(conn, """
                UPDATE mall_inventory
                SET available_qty = available_qty + ?,
                    sold_qty = GREATEST(0, sold_qty - ?),
                    version = version + 1,
                    updated_at = ?
                WHERE sku_id = ? AND tenant_id = ?
                """, qty, qty, now(), skuId, tenantId)
                .map(io.vertx.sqlclient.RowSet::rowCount);
    }

    Future<Boolean> existsLogByIdempotencyKey(SqlClient client, String tenantId, String idempotencyKey) {
        return first(client, "SELECT id FROM mall_inventory_log WHERE tenant_id = ? AND idempotency_key = ?",
                tenantId, idempotencyKey).map(row -> row != null);
    }

    Future<Void> insertLog(SqlConnection conn, String tenantId, long merchantId, long skuId,
                           InventoryChangeType changeType, String bizNo, String idempotencyKey,
                           long deltaAvailable, long deltaReserved, Long operatorId, String remark) {
        return query(conn, """
                INSERT INTO mall_inventory_log
                    (tenant_id, merchant_id, sku_id, change_type, biz_no, idempotency_key,
                     delta_available, delta_reserved, operator_id, remark, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, tenantId, merchantId, skuId, changeType.name(), bizNo, idempotencyKey,
                deltaAvailable, deltaReserved, operatorId, remark, now()).mapEmpty();
    }

    Future<PageResult<InventoryLog>> listLogs(SqlClient client, String tenantId, long skuId, int page, int pageSize) {
        long offset = (page - 1L) * pageSize;
        return first(client, "SELECT COUNT(*) AS total FROM mall_inventory_log WHERE tenant_id = ? AND sku_id = ?",
                tenantId, skuId).compose(countRow -> {
            long total = countRow == null ? 0L : countRow.getLong("total");
            return query(client, "SELECT " + LOG_COLUMNS + " FROM mall_inventory_log "
                            + "WHERE tenant_id = ? AND sku_id = ? ORDER BY id DESC LIMIT ? OFFSET ?",
                    tenantId, skuId, pageSize, offset)
                    .map(rs -> new PageResult<>(rows(rs, InventoryRepository::mapLog), total, page, pageSize));
        });
    }

    private static Inventory mapInventory(Row row) {
        return new Inventory(
                row.getLong("sku_id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getString("warehouse_code"),
                row.getLong("available_qty"),
                row.getLong("reserved_qty"),
                row.getLong("sold_qty"),
                row.getLong("version"),
                instant(row, "updated_at"));
    }

    private static InventoryReservation mapReservation(Row row) {
        return new InventoryReservation(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getString("reservation_no"),
                row.getString("biz_type"),
                row.getString("biz_no"),
                row.getLong("sku_id"),
                row.getLong("qty"),
                ReservationStatus.valueOf(row.getString("status")),
                instant(row, "expires_at"),
                instant(row, "confirmed_at"),
                instant(row, "released_at"),
                row.getString("release_reason"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static InventoryLog mapLog(Row row) {
        return new InventoryLog(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getLong("sku_id"),
                InventoryChangeType.valueOf(row.getString("change_type")),
                row.getString("biz_no"),
                row.getString("idempotency_key"),
                row.getLong("delta_available"),
                row.getLong("delta_reserved"),
                row.getLong("operator_id"),
                row.getString("remark"),
                instant(row, "created_at"));
    }
}
