package io.ledgermall.core.internal;

import io.ledgermall.core.command.ListAfterSalesQuery;
import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.AfterSaleActorType;
import io.ledgermall.core.model.AfterSaleItem;
import io.ledgermall.core.model.AfterSaleLog;
import io.ledgermall.core.model.AfterSaleStatus;
import io.ledgermall.core.model.AfterSaleType;
import io.ledgermall.core.model.PageResult;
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

final class AfterSaleRepository {
    private static final String AFTER_SALE_COLUMNS = """
            id, tenant_id, after_sale_no, idempotency_key, refund_no, refund_channel, order_id, order_no,
            pay_order_no, member_id, merchant_id, after_sale_type, status, reason_code, description,
            evidence_urls_json, order_settled_snapshot, refund_goods_cents, refund_shipping_cents, refund_buyer_cents,
            refund_platform_promo_cents, refund_merchant_promo_cents, refund_commission_cents,
            payable_deduct_cents, receivable_advance_cents, receivable_advance_flag,
            restock_on_refund, return_carrier_code, return_tracking_no, return_shipped_at,
            merchant_reviewed_by, merchant_reviewed_at, merchant_review_remark, merchant_deadline_at,
            arbitrated_by, arbitrated_at, arbitration_remark, gateway_refund_no,
            refund_status_detail, refund_failed_reason, last_refund_queried_at,
            refund_ledger_tx_id, refunded_at, version, created_at, updated_at
            """;

    private static final String ITEM_COLUMNS = """
            id, tenant_id, after_sale_id, after_sale_no, order_id, order_item_id, sku_id,
            quantity, refund_buyer_cents, refund_platform_promo_cents, refund_merchant_promo_cents,
            created_at
            """;

    private static final String LOG_COLUMNS = """
            id, tenant_id, after_sale_id, after_sale_no, from_status, to_status,
            action, actor_type, actor_id, remark, created_at
            """;

    Future<Map<Long, Integer>> findInFlightRefundOnlyQtyByOrderItem(SqlClient client, String tenantId, long orderId) {
        return query(client, """
                SELECT ai.order_item_id, COALESCE(SUM(ai.quantity), 0) AS qty
                FROM mall_after_sale_item ai
                JOIN mall_after_sale a ON a.id = ai.after_sale_id AND a.tenant_id = ai.tenant_id
                WHERE ai.tenant_id = ? AND ai.order_id = ?
                  AND a.after_sale_type = 'REFUND_ONLY'
                  AND a.status NOT IN ('CANCELLED', 'CLOSED_REJECTED', 'REFUNDED')
                GROUP BY ai.order_item_id
                """, tenantId, orderId).map(rs -> {
            var map = new LinkedHashMap<Long, Integer>();
            for (Row row : rs) {
                map.put(row.getLong("order_item_id"), row.getInteger("qty"));
            }
            return map;
        });
    }

    Future<Long> countInFlightByOrderId(SqlClient client, String tenantId, long orderId) {
        return first(client, """
                SELECT COUNT(*) AS cnt
                FROM mall_after_sale
                WHERE tenant_id = ? AND order_id = ?
                  AND status NOT IN ('CANCELLED', 'CLOSED_REJECTED', 'REFUNDED')
                """, tenantId, orderId).map(row -> row == null ? 0L : row.getLong("cnt"));
    }

    Future<List<AfterSale>> findNonRejectedByOrderId(SqlClient client, String tenantId, long orderId) {
        return query(client, "SELECT " + AFTER_SALE_COLUMNS
                        + " FROM mall_after_sale WHERE tenant_id = ? AND order_id = ? "
                        + "AND status NOT IN ('CANCELLED', 'CLOSED_REJECTED') ORDER BY id ASC",
                tenantId, orderId).map(rs -> rows(rs, AfterSaleRepository::mapAfterSale));
    }

    Future<List<AfterSaleItem>> findItemsByAfterSaleIds(SqlClient client, String tenantId, List<Long> afterSaleIds) {
        if (afterSaleIds.isEmpty()) {
            return Future.succeededFuture(List.of());
        }
        String marks = String.join(",", Collections.nCopies(afterSaleIds.size(), "?"));
        var params = new ArrayList<Object>(afterSaleIds.size() + 1);
        params.add(tenantId);
        params.addAll(afterSaleIds);
        return client.preparedQuery("SELECT " + ITEM_COLUMNS
                        + " FROM mall_after_sale_item WHERE tenant_id = ? AND after_sale_id IN (" + marks
                        + ") ORDER BY id ASC")
                .execute(Tuple.from(params)).map(rs -> rows(rs, AfterSaleRepository::mapAfterSaleItem));
    }

    Future<Long> sumPreSettlementRefundBuyer(SqlClient client, String tenantId, long orderId) {
        return first(client, """
                SELECT COALESCE(SUM(refund_buyer_cents), 0) AS total
                FROM mall_after_sale
                WHERE tenant_id = ? AND order_id = ? AND status = 'REFUNDED' AND order_settled_snapshot = 0
                """, tenantId, orderId).map(row -> row == null ? 0L : row.getLong("total"));
    }

    Future<AfterSale> insertAfterSale(SqlConnection conn, String tenantId, String afterSaleNo,
                                      String idempotencyKey, long orderId, String orderNo, String payOrderNo,
                                      long memberId, long merchantId, AfterSaleType afterSaleType,
                                      AfterSaleStatus status, String reasonCode, String description,
                                      List<String> evidenceUrls,
                                      boolean orderSettledSnapshot, long refundGoodsCents,
                                      long refundShippingCents, long refundBuyerCents,
                                      long refundPlatformPromoCents, long refundMerchantPromoCents,
                                      boolean restockOnRefund, Instant merchantDeadlineAt) {
        var now = now();
        String evidenceJson = evidenceUrls == null || evidenceUrls.isEmpty()
                ? null : encodeJsonArray(evidenceUrls);
        return query(conn, """
                INSERT INTO mall_after_sale
                    (tenant_id, after_sale_no, idempotency_key, order_id, order_no, pay_order_no,
                     member_id, merchant_id, after_sale_type, status, reason_code, description,
                     evidence_urls_json, order_settled_snapshot, refund_goods_cents, refund_shipping_cents,
                     refund_buyer_cents, refund_platform_promo_cents, refund_merchant_promo_cents,
                     refund_commission_cents, restock_on_refund, merchant_deadline_at, version,
                     created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, 1, ?, ?)
                """, tenantId, afterSaleNo, idempotencyKey, orderId, orderNo, payOrderNo,
                memberId, merchantId, afterSaleType.name(), status.name(), reasonCode, description,
                evidenceJson, orderSettledSnapshot ? 1 : 0, refundGoodsCents, refundShippingCents,
                refundBuyerCents, refundPlatformPromoCents, refundMerchantPromoCents, restockOnRefund ? 1 : 0,
                utc(merchantDeadlineAt), now, now)
                .compose(res -> findById(conn, tenantId, insertedId(res)));
    }

    Future<Void> updateRefundNo(SqlConnection conn, String tenantId, long afterSaleId, String refundNo) {
        return query(conn, """
                UPDATE mall_after_sale
                SET refund_no = COALESCE(?, refund_no),
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, refundNo, tenantId, afterSaleId).mapEmpty();
    }

    Future<AfterSaleItem> insertAfterSaleItem(SqlConnection conn, String tenantId, long afterSaleId,
                                              String afterSaleNo, long orderId, long orderItemId, long skuId,
                                              int quantity, long refundBuyerCents,
                                              long refundPlatformPromoCents, long refundMerchantPromoCents) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_after_sale_item
                    (tenant_id, after_sale_id, after_sale_no, order_id, order_item_id, sku_id,
                     quantity, refund_buyer_cents, refund_platform_promo_cents, refund_merchant_promo_cents,
                     created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, tenantId, afterSaleId, afterSaleNo, orderId, orderItemId, skuId,
                quantity, refundBuyerCents, refundPlatformPromoCents, refundMerchantPromoCents, now)
                .compose(res -> first(conn, "SELECT " + ITEM_COLUMNS
                                + " FROM mall_after_sale_item WHERE tenant_id = ? AND id = ?",
                        tenantId, insertedId(res)).map(AfterSaleRepository::mapAfterSaleItem));
    }

    Future<Void> insertLog(SqlConnection conn, String tenantId, long afterSaleId, String afterSaleNo,
                           AfterSaleStatus fromStatus, AfterSaleStatus toStatus, String action,
                           AfterSaleActorType actorType, Long actorId, String remark) {
        return query(conn, """
                INSERT INTO mall_after_sale_log
                    (tenant_id, after_sale_id, after_sale_no, from_status, to_status,
                     action, actor_type, actor_id, remark, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, tenantId, afterSaleId, afterSaleNo,
                fromStatus == null ? null : fromStatus.name(), toStatus.name(),
                action, actorType.name(), actorId, remark, now()).mapEmpty();
    }

    Future<AfterSale> findById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT " + AFTER_SALE_COLUMNS + " FROM mall_after_sale WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapAfterSale(row));
    }

    Future<AfterSale> findByNo(SqlClient client, String tenantId, String afterSaleNo) {
        return first(client, "SELECT " + AFTER_SALE_COLUMNS
                        + " FROM mall_after_sale WHERE tenant_id = ? AND after_sale_no = ?",
                tenantId, afterSaleNo).map(row -> row == null ? null : mapAfterSale(row));
    }

    Future<AfterSale> findByRefundNoOrAfterSaleNo(SqlClient client, String tenantId,
                                                  String refundNo, String afterSaleNo) {
        if (refundNo != null && !refundNo.isBlank()) {
            return first(client, "SELECT " + AFTER_SALE_COLUMNS
                            + " FROM mall_after_sale WHERE tenant_id = ? AND (refund_no = ? OR after_sale_no = ?) LIMIT 1",
                    tenantId, refundNo, afterSaleNo == null ? refundNo : afterSaleNo)
                    .map(row -> row == null ? null : mapAfterSale(row));
        }
        return findByNo(client, tenantId, afterSaleNo);
    }

    Future<List<AfterSale>> listPendingRefundAfterSales(SqlClient client, String tenantId, int limit) {
        return query(client, "SELECT " + AFTER_SALE_COLUMNS + """
                FROM mall_after_sale
                WHERE tenant_id = ? AND status = 'REFUNDING'
                ORDER BY updated_at ASC, id ASC
                LIMIT ?
                """, tenantId, limit).map(rs -> rows(rs, AfterSaleRepository::mapAfterSale));
    }

    Future<Void> updateRefundProgress(SqlClient client, String tenantId, long afterSaleId,
                                      String refundChannel, String gatewayRefundNo,
                                      String statusDetail, String failedReason) {
        String truncatedReason = failedReason == null ? null
                : (failedReason.length() <= 500 ? failedReason : failedReason.substring(0, 500));
        return query(client, """
                UPDATE mall_after_sale
                SET refund_channel = COALESCE(?, refund_channel),
                    gateway_refund_no = COALESCE(?, gateway_refund_no),
                    refund_status_detail = ?,
                    refund_failed_reason = ?,
                    last_refund_queried_at = UTC_TIMESTAMP(3),
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, refundChannel, gatewayRefundNo, statusDetail, truncatedReason,
                tenantId, afterSaleId).mapEmpty();
    }

    Future<AfterSale> lockByNo(SqlConnection conn, String tenantId, String afterSaleNo) {
        return first(conn, "SELECT " + AFTER_SALE_COLUMNS
                        + " FROM mall_after_sale WHERE tenant_id = ? AND after_sale_no = ? FOR UPDATE",
                tenantId, afterSaleNo).map(row -> row == null ? null : mapAfterSale(row));
    }

    Future<AfterSale> findByIdempotencyKey(SqlClient client, String tenantId, long memberId, String idempotencyKey) {
        return first(client, "SELECT " + AFTER_SALE_COLUMNS
                        + " FROM mall_after_sale WHERE tenant_id = ? AND member_id = ? AND idempotency_key = ?",
                tenantId, memberId, idempotencyKey).map(row -> row == null ? null : mapAfterSale(row));
    }

    Future<List<AfterSaleItem>> findItemsByAfterSaleId(SqlClient client, String tenantId, long afterSaleId) {
        return query(client, "SELECT " + ITEM_COLUMNS
                        + " FROM mall_after_sale_item WHERE tenant_id = ? AND after_sale_id = ? ORDER BY order_item_id ASC",
                tenantId, afterSaleId).map(rs -> rows(rs, AfterSaleRepository::mapAfterSaleItem));
    }

    Future<List<AfterSaleLog>> findLogsByAfterSaleId(SqlClient client, String tenantId, long afterSaleId) {
        return query(client, "SELECT " + LOG_COLUMNS
                        + " FROM mall_after_sale_log WHERE tenant_id = ? AND after_sale_id = ? ORDER BY id ASC",
                tenantId, afterSaleId).map(rs -> rows(rs, AfterSaleRepository::mapAfterSaleLog));
    }

    Future<Void> updateStatus(SqlConnection conn, String tenantId, long afterSaleId, AfterSaleStatus status) {
        return query(conn, """
                UPDATE mall_after_sale
                SET status = ?, version = version + 1, updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, status.name(), tenantId, afterSaleId).mapEmpty();
    }

    Future<Void> updateMerchantReview(SqlConnection conn, String tenantId, long afterSaleId,
                                      AfterSaleStatus status, String refundNo,
                                      Long reviewedBy, String remark) {
        return query(conn, """
                UPDATE mall_after_sale
                SET status = ?,
                    refund_no = COALESCE(?, refund_no),
                    merchant_reviewed_by = ?,
                    merchant_reviewed_at = UTC_TIMESTAMP(3),
                    merchant_review_remark = ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, status.name(), refundNo, reviewedBy, remark, tenantId, afterSaleId).mapEmpty();
    }

    Future<Void> updateReturnShipment(SqlConnection conn, String tenantId, long afterSaleId,
                                      String carrierCode, String trackingNo) {
        return query(conn, """
                UPDATE mall_after_sale
                SET status = 'BUYER_RETURNED',
                    return_carrier_code = ?,
                    return_tracking_no = ?,
                    return_shipped_at = UTC_TIMESTAMP(3),
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, carrierCode, trackingNo, tenantId, afterSaleId).mapEmpty();
    }

    Future<Void> markRefundingOnReceipt(SqlConnection conn, String tenantId, long afterSaleId,
                                        String refundNo, boolean restockOnRefund) {
        return query(conn, """
                UPDATE mall_after_sale
                SET status = 'REFUNDING',
                    refund_no = COALESCE(?, refund_no),
                    restock_on_refund = ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, refundNo, restockOnRefund ? 1 : 0, tenantId, afterSaleId).mapEmpty();
    }

    Future<Void> updateArbitration(SqlConnection conn, String tenantId, long afterSaleId,
                                   AfterSaleStatus status, String refundNo,
                                   Long arbitratedBy, String remark,
                                   long payableDeductCents, long receivableAdvanceCents,
                                   boolean receivableAdvanceFlag) {
        return query(conn, """
                UPDATE mall_after_sale
                SET status = ?,
                    refund_no = COALESCE(?, refund_no),
                    arbitrated_by = ?,
                    arbitrated_at = UTC_TIMESTAMP(3),
                    arbitration_remark = ?,
                    payable_deduct_cents = ?,
                    receivable_advance_cents = ?,
                    receivable_advance_flag = ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, status.name(), refundNo, arbitratedBy, remark,
                payableDeductCents, receivableAdvanceCents, receivableAdvanceFlag ? 1 : 0,
                tenantId, afterSaleId).mapEmpty();
    }

    Future<Void> markRefunded(SqlConnection conn, String tenantId, long afterSaleId,
                              boolean orderSettledSnapshot, long refundCommissionCents,
                              String gatewayRefundNo, Long refundLedgerTxId) {
        return query(conn, """
                UPDATE mall_after_sale
                SET status = 'REFUNDED',
                    order_settled_snapshot = ?,
                    refund_commission_cents = ?,
                    gateway_refund_no = COALESCE(?, gateway_refund_no),
                    refund_status_detail = 'SUCCEEDED',
                    refund_failed_reason = NULL,
                    refund_ledger_tx_id = ?,
                    refunded_at = UTC_TIMESTAMP(3),
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, orderSettledSnapshot ? 1 : 0, refundCommissionCents,
                gatewayRefundNo, refundLedgerTxId, tenantId, afterSaleId).mapEmpty();
    }

    Future<PageResult<AfterSale>> listMemberAfterSales(SqlClient client, String tenantId, long memberId,
                                                       ListAfterSalesQuery query) {
        var where = new StringBuilder(" WHERE tenant_id = ? AND member_id = ?");
        var params = new ArrayList<Object>();
        params.add(tenantId);
        params.add(memberId);
        appendFilters(where, params, query);
        return executePage(client, where.toString(), params, query);
    }

    Future<PageResult<AfterSale>> listAdminAfterSales(SqlClient client, String tenantId, SqlFilterClause scopeFilter,
                                                      ListAfterSalesQuery query) {
        var where = new StringBuilder(" WHERE tenant_id = ?").append(scopeFilter.sqlFragment());
        var params = new ArrayList<Object>();
        params.add(tenantId);
        params.addAll(scopeFilter.params());
        if (query.merchantId() != null) {
            where.append(" AND merchant_id = ?");
            params.add(query.merchantId());
        }
        appendFilters(where, params, query);
        return executePage(client, where.toString(), params, query);
    }

    private static void appendFilters(StringBuilder where, List<Object> params, ListAfterSalesQuery query) {
        if (query.status() != null) {
            where.append(" AND status = ?");
            params.add(query.status().name());
        }
        if (query.orderNo() != null && !query.orderNo().isBlank()) {
            where.append(" AND order_no = ?");
            params.add(query.orderNo().strip());
        }
        if (query.afterSaleNo() != null && !query.afterSaleNo().isBlank()) {
            where.append(" AND after_sale_no = ?");
            params.add(query.afterSaleNo().strip());
        }
    }

    private static Future<PageResult<AfterSale>> executePage(SqlClient client, String where, List<Object> params,
                                                             ListAfterSalesQuery query) {
        String countSql = "SELECT COUNT(*) FROM mall_after_sale" + where;
        int offset = (query.page() - 1) * query.pageSize();
        var dataParams = new ArrayList<Object>(params);
        dataParams.add(query.pageSize());
        dataParams.add(offset);
        String dataSql = "SELECT " + AFTER_SALE_COLUMNS + " FROM mall_after_sale" + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?";
        return client.preparedQuery(countSql).execute(Tuple.from(params)).compose(countRs -> {
            long total = countRs.iterator().next().getLong(0);
            if (total == 0) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, query.page(), query.pageSize()));
            }
            return client.preparedQuery(dataSql).execute(Tuple.from(dataParams))
                    .map(rs -> new PageResult<>(rows(rs, AfterSaleRepository::mapAfterSale),
                            total, query.page(), query.pageSize()));
        });
    }

    private static AfterSale mapAfterSale(Row row) {
        return new AfterSale(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("after_sale_no"),
                row.getString("idempotency_key"),
                row.getString("refund_no"),
                row.getString("refund_channel"),
                row.getLong("order_id"),
                row.getString("order_no"),
                row.getString("pay_order_no"),
                row.getLong("member_id"),
                row.getLong("merchant_id"),
                AfterSaleType.valueOf(row.getString("after_sale_type")),
                AfterSaleStatus.valueOf(row.getString("status")),
                row.getString("reason_code"),
                row.getString("description"),
                jsonStringList(row, "evidence_urls_json") == null ? List.of() : jsonStringList(row, "evidence_urls_json"),
                row.getInteger("order_settled_snapshot") != 0,
                row.getLong("refund_goods_cents"),
                row.getLong("refund_shipping_cents"),
                row.getLong("refund_buyer_cents"),
                row.getLong("refund_platform_promo_cents"),
                row.getLong("refund_merchant_promo_cents"),
                row.getLong("refund_commission_cents"),
                row.getLong("payable_deduct_cents"),
                row.getLong("receivable_advance_cents"),
                row.getInteger("receivable_advance_flag") != 0,
                row.getInteger("restock_on_refund") != 0,
                row.getString("return_carrier_code"),
                row.getString("return_tracking_no"),
                instant(row, "return_shipped_at"),
                row.getLong("merchant_reviewed_by"),
                instant(row, "merchant_reviewed_at"),
                row.getString("merchant_review_remark"),
                instant(row, "merchant_deadline_at"),
                row.getLong("arbitrated_by"),
                instant(row, "arbitrated_at"),
                row.getString("arbitration_remark"),
                row.getString("gateway_refund_no"),
                row.getString("refund_status_detail"),
                row.getString("refund_failed_reason"),
                instant(row, "last_refund_queried_at"),
                row.getLong("refund_ledger_tx_id"),
                instant(row, "refunded_at"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static AfterSaleItem mapAfterSaleItem(Row row) {
        return new AfterSaleItem(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("after_sale_id"),
                row.getString("after_sale_no"),
                row.getLong("order_id"),
                row.getLong("order_item_id"),
                row.getLong("sku_id"),
                row.getInteger("quantity"),
                row.getLong("refund_buyer_cents"),
                row.getLong("refund_platform_promo_cents"),
                row.getLong("refund_merchant_promo_cents"),
                instant(row, "created_at"));
    }

    private static AfterSaleLog mapAfterSaleLog(Row row) {
        String fromRaw = row.getString("from_status");
        return new AfterSaleLog(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("after_sale_id"),
                row.getString("after_sale_no"),
                fromRaw == null ? null : AfterSaleStatus.valueOf(fromRaw),
                AfterSaleStatus.valueOf(row.getString("to_status")),
                row.getString("action"),
                AfterSaleActorType.valueOf(row.getString("actor_type")),
                row.getLong("actor_id"),
                row.getString("remark"),
                instant(row, "created_at"));
    }
}
