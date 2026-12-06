package io.ledgermall.core.internal;

import io.ledgermall.core.model.Shipment;
import io.ledgermall.core.model.ShipmentDetail;
import io.ledgermall.core.model.ShipmentItem;
import io.ledgermall.core.model.ShipmentStatus;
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

final class ShipmentRepository {
    private static final String SHIPMENT_COLUMNS = """
            id, tenant_id, shipment_no, order_id, order_no, merchant_id,
            carrier_code, carrier_name, tracking_no, status, remark,
            shipped_by, shipped_at, delivered_at, last_tracked_at, created_at
            """;

    private static final String SHIPMENT_ITEM_COLUMNS = """
            id, tenant_id, shipment_id, shipment_no, order_id, order_item_id, sku_id, quantity, created_at
            """;

    Future<Shipment> insertShipment(SqlConnection conn, String tenantId, String shipmentNo, long orderId,
                                    String orderNo, long merchantId, String carrierCode, String carrierName,
                                    String trackingNo, String remark, Long shippedBy) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_shipment
                    (tenant_id, shipment_no, order_id, order_no, merchant_id,
                     carrier_code, carrier_name, tracking_no, status, remark,
                     shipped_by, shipped_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'SHIPPED', ?, ?, ?, ?)
                """, tenantId, shipmentNo, orderId, orderNo, merchantId,
                carrierCode, carrierName, trackingNo, remark, shippedBy, now, now)
                .compose(res -> findById(conn, tenantId, insertedId(res)));
    }

    Future<ShipmentItem> insertShipmentItem(SqlConnection conn, String tenantId, long shipmentId, String shipmentNo,
                                            long orderId, long orderItemId, long skuId, int quantity) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_shipment_item
                    (tenant_id, shipment_id, shipment_no, order_id, order_item_id, sku_id, quantity, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, tenantId, shipmentId, shipmentNo, orderId, orderItemId, skuId, quantity, now)
                .compose(res -> first(conn, "SELECT " + SHIPMENT_ITEM_COLUMNS
                                + " FROM mall_shipment_item WHERE tenant_id = ? AND id = ?",
                        tenantId, insertedId(res))
                        .map(ShipmentRepository::mapShipmentItem));
    }

    Future<Shipment> findById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT " + SHIPMENT_COLUMNS + " FROM mall_shipment WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapShipment(row));
    }

    Future<Shipment> findByShipmentNo(SqlClient client, String tenantId, String shipmentNo) {
        return first(client, "SELECT " + SHIPMENT_COLUMNS + " FROM mall_shipment WHERE tenant_id = ? AND shipment_no = ?",
                tenantId, shipmentNo).map(row -> row == null ? null : mapShipment(row));
    }

    Future<Shipment> markDeliveredIdempotent(SqlClient client, String tenantId, long shipmentId, Instant trackedAt) {
        var utcTime = utc(trackedAt);
        return query(client, """
                UPDATE mall_shipment
                SET status = 'DELIVERED',
                    delivered_at = COALESCE(delivered_at, ?),
                    last_tracked_at = ?
                WHERE tenant_id = ? AND id = ?
                """, utcTime, utcTime, tenantId, shipmentId)
                .compose(ignored -> findById(client, tenantId, shipmentId));
    }

    Future<Void> touchLastTracked(SqlClient client, String tenantId, long shipmentId, Instant trackedAt) {
        return query(client, """
                UPDATE mall_shipment
                SET last_tracked_at = ?
                WHERE tenant_id = ? AND id = ?
                """, utc(trackedAt), tenantId, shipmentId).mapEmpty();
    }

    Future<List<ShipmentDetail>> listByOrderNo(SqlClient client, String tenantId, String orderNo) {
        return query(client, "SELECT " + SHIPMENT_COLUMNS
                        + " FROM mall_shipment WHERE tenant_id = ? AND order_no = ? ORDER BY id ASC",
                tenantId, orderNo).compose(rs -> {
            List<Shipment> shipments = rows(rs, ShipmentRepository::mapShipment);
            if (shipments.isEmpty()) {
                return Future.succeededFuture(List.of());
            }
            List<Long> shipmentIds = shipments.stream().map(Shipment::id).toList();
            return findItemsByShipmentIds(client, tenantId, shipmentIds).map(itemsByShp -> {
                var result = new ArrayList<ShipmentDetail>(shipments.size());
                for (Shipment s : shipments) {
                    result.add(new ShipmentDetail(s, itemsByShp.getOrDefault(s.id(), List.of())));
                }
                return result;
            });
        });
    }

    Future<Map<Long, List<ShipmentItem>>> findItemsByShipmentIds(SqlClient client, String tenantId,
                                                                 List<Long> shipmentIds) {
        if (shipmentIds.isEmpty()) {
            return Future.succeededFuture(Map.of());
        }
        String marks = String.join(",", Collections.nCopies(shipmentIds.size(), "?"));
        var params = new ArrayList<Object>(shipmentIds.size() + 1);
        params.add(tenantId);
        params.addAll(shipmentIds);
        return client.preparedQuery("SELECT " + SHIPMENT_ITEM_COLUMNS
                        + " FROM mall_shipment_item WHERE tenant_id = ? AND shipment_id IN (" + marks
                        + ") ORDER BY id ASC")
                .execute(Tuple.from(params)).map(rs -> {
                    var grouped = new LinkedHashMap<Long, List<ShipmentItem>>();
                    for (Row row : rs) {
                        ShipmentItem item = mapShipmentItem(row);
                        grouped.computeIfAbsent(item.shipmentId(), ignored -> new ArrayList<>()).add(item);
                    }
                    return grouped;
                });
    }

    private static Shipment mapShipment(Row row) {
        return new Shipment(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("shipment_no"),
                row.getLong("order_id"),
                row.getString("order_no"),
                row.getLong("merchant_id"),
                row.getString("carrier_code"),
                row.getString("carrier_name"),
                row.getString("tracking_no"),
                ShipmentStatus.valueOf(row.getString("status")),
                row.getString("remark"),
                row.getLong("shipped_by"),
                instant(row, "shipped_at"),
                instant(row, "delivered_at"),
                instant(row, "last_tracked_at"),
                instant(row, "created_at"));
    }

    private static ShipmentItem mapShipmentItem(Row row) {
        return new ShipmentItem(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("shipment_id"),
                row.getString("shipment_no"),
                row.getLong("order_id"),
                row.getLong("order_item_id"),
                row.getLong("sku_id"),
                row.getInteger("quantity"),
                instant(row, "created_at"));
    }
}
