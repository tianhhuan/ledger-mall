package io.ledgermall.core.internal;

import io.ledgermall.core.model.CartItem;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import java.util.List;

import static io.ledgermall.core.internal.MallSql.*;

final class CartRepository {
    record SkuAvailability(long skuId, long spuId, long merchantId, String skuStatus,
                           String saleStatus, String auditStatus) {}

    Future<SkuAvailability> findSkuAvailability(SqlClient client, String tenantId, long skuId) {
        return first(client, """
                SELECT k.id AS sku_id, k.spu_id, k.merchant_id, k.status AS sku_status,
                       p.sale_status, p.audit_status
                FROM mall_sku k
                JOIN mall_spu p ON p.id = k.spu_id AND p.tenant_id = k.tenant_id
                WHERE k.tenant_id = ? AND k.id = ?
                """, tenantId, skuId)
                .map(row -> row == null ? null : new SkuAvailability(
                        row.getLong("sku_id"),
                        row.getLong("spu_id"),
                        row.getLong("merchant_id"),
                        row.getString("sku_status"),
                        row.getString("sale_status"),
                        row.getString("audit_status")));
    }

    Future<Void> upsertItem(SqlClient client, String tenantId, long memberId, long merchantId, long spuId,
                            long skuId, int quantity, boolean selected) {
        var now = now();
        return query(client, """
                INSERT INTO mall_cart_item
                    (tenant_id, member_id, merchant_id, spu_id, sku_id, quantity, selected, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                ON DUPLICATE KEY UPDATE
                    merchant_id = VALUES(merchant_id),
                    spu_id = VALUES(spu_id),
                    quantity = VALUES(quantity),
                    selected = VALUES(selected),
                    version = version + 1,
                    updated_at = VALUES(updated_at)
                """, tenantId, memberId, merchantId, spuId, skuId, quantity, selected ? 1 : 0, now, now)
                .mapEmpty();
    }

    Future<Void> deleteItem(SqlClient client, String tenantId, long memberId, long skuId) {
        return query(client, "DELETE FROM mall_cart_item WHERE tenant_id = ? AND member_id = ? AND sku_id = ?",
                tenantId, memberId, skuId).mapEmpty();
    }

    Future<List<CartItem>> listItems(SqlClient client, String tenantId, long memberId) {
        return query(client, """
                SELECT c.id, c.tenant_id, c.member_id, c.merchant_id, c.spu_id, c.sku_id,
                       p.title AS spu_title, k.sku_name, k.spec_json, k.sale_price_cents,
                       k.status AS sku_status, p.sale_status, p.audit_status,
                       c.quantity, c.selected, COALESCE(i.available_qty, 0) AS available_qty,
                       c.version, c.created_at, c.updated_at
                FROM mall_cart_item c
                JOIN mall_sku k ON k.id = c.sku_id AND k.tenant_id = c.tenant_id
                JOIN mall_spu p ON p.id = k.spu_id AND p.tenant_id = k.tenant_id
                LEFT JOIN mall_inventory i ON i.sku_id = k.id AND i.tenant_id = k.tenant_id
                WHERE c.tenant_id = ? AND c.member_id = ?
                ORDER BY c.id ASC
                """, tenantId, memberId).map(rs -> rows(rs, CartRepository::mapItem));
    }

    private static CartItem mapItem(Row row) {
        int qty = row.getInteger("quantity");
        long availableQty = row.getLong("available_qty");
        boolean available = "ACTIVE".equals(row.getString("sku_status"))
                && "ON_SALE".equals(row.getString("sale_status"))
                && "APPROVED".equals(row.getString("audit_status"))
                && availableQty >= qty;
        Object selRaw = row.getValue("selected");
        boolean selected = selRaw instanceof Boolean b ? b : ((Number) selRaw).intValue() != 0;
        return new CartItem(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("member_id"),
                row.getLong("merchant_id"),
                row.getLong("spu_id"),
                row.getLong("sku_id"),
                row.getString("spu_title"),
                row.getString("sku_name"),
                jsonMap(row, "spec_json"),
                row.getLong("sale_price_cents"),
                qty,
                selected,
                availableQty,
                available,
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }
}
