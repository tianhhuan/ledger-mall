package io.ledgermall.core.internal;

import io.ledgermall.core.command.ListOrdersQuery;
import io.ledgermall.core.command.OrderLineInput;
import io.ledgermall.core.model.FulfillmentType;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderPromoAllocation;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.model.PayOrderStatus;
import io.ledgermall.core.model.PickupModels;
import io.ledgermall.core.service.SqlMerchantGuard.SqlFilterClause;
import io.ledgermall.core.spi.PromoAllocationStrategy.FundingParty;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.ledgermall.core.internal.MallSql.*;

final class OrderRepository {
    private static final String PAY_ORDER_COLUMNS = """
            id, tenant_id, pay_order_no, idempotency_key, member_id, order_type, seckill_activity_id, currency,
            goods_amount_cents, shipping_amount_cents, total_discount_cents,
            platform_discount_cents, merchant_discount_cents, pay_amount_cents,
            pay_channel, trade_type, gateway_trade_no, gateway_order_no, pay_url, payment_params_json,
            ledger_hold_id, ledger_tx_id, coupon_no, coupon_nos_json, points_used, points_discount_cents,
            status, expires_at, paid_at, closed_at, close_reason, last_queried_at,
            version, created_at, updated_at
            """;

    private static final String ORDER_COLUMNS = """
            id, tenant_id, order_no, pay_order_id, pay_order_no, member_id, merchant_id,
            fulfillment_type, pickup_store_id, pickup_store_merchant_id, pickup_store_no, pickup_store_name,
            pickup_store_address, pickup_store_contact_name, pickup_store_contact_mobile,
            pickup_store_region_code, pickup_store_business_hours_json,
            goods_amount_cents, shipping_amount_cents, total_discount_cents,
            platform_discount_cents, merchant_discount_cents, payable_amount_cents,
            refunded_amount_cents, shipping_refunded_cents, settled_platform_promo_cents,
            settled_commission_cents, refunded_platform_promo_cents, refunded_commission_cents,
            status, receiver_name, receiver_mobile,
            receiver_address, receiver_address_id, receiver_province, receiver_city,
            receiver_district, receiver_region_code, buyer_remark, pay_ledger_tx_id, settlement_ledger_tx_id,
            paid_at, completed_at, closed_at, close_reason, version, created_at, updated_at
            """;

    private static final String ORDER_ITEM_COLUMNS = """
            id, tenant_id, order_id, order_no, pay_order_no, merchant_id, spu_id, sku_id,
            spu_title, sku_name, spec_snapshot_json, item_type, warehouse_code,
            unit_price_cents, quantity, line_subtotal_cents, total_discount_cents,
            platform_discount_cents, merchant_discount_cents, payable_amount_cents,
            shipped_qty, refunded_qty, refunded_amount_cents,
            refunded_platform_discount_cents, refunded_merchant_discount_cents, created_at
            """;

    private static final String PROMO_ALLOC_COLUMNS = """
            id, tenant_id, pay_order_no, order_no, order_item_id, merchant_id,
            promo_type, promo_id, coupon_no, funding_party, platform_share_bps,
            total_discount_cents, platform_bear_cents, merchant_bear_cents, created_at
            """;

    record SkuSnapshot(long skuId, long spuId, long merchantId, String spuTitle, String skuName,
                       Map<String, Object> spec, ItemType itemType, String warehouseCode,
                       long salePriceCents, int weightGrams, Long shippingTemplateId,
                       String skuStatus, String saleStatus, String auditStatus) {}

    Future<String> findMemberStatus(SqlClient client, String tenantId, long memberId) {
        return first(client, "SELECT status FROM mall_member WHERE tenant_id = ? AND id = ?", tenantId, memberId)
                .map(row -> row == null ? null : row.getString("status"));
    }

    Future<List<OrderLineInput>> findSelectedCartLines(SqlClient client, String tenantId, long memberId) {
        return query(client, """
                SELECT sku_id, quantity
                FROM mall_cart_item
                WHERE tenant_id = ? AND member_id = ? AND selected = 1
                ORDER BY sku_id ASC
                """, tenantId, memberId)
                .map(rs -> rows(rs, row -> new OrderLineInput(row.getLong("sku_id"), row.getInteger("quantity"))));
    }

    Future<Map<Long, SkuSnapshot>> findSkuSnapshots(SqlClient client, String tenantId, List<Long> skuIds) {
        if (skuIds.isEmpty()) {
            return Future.succeededFuture(Map.of());
        }
        String marks = String.join(",", Collections.nCopies(skuIds.size(), "?"));
        var params = new ArrayList<Object>(skuIds.size() + 1);
        params.add(tenantId);
        params.addAll(skuIds);
        return client.preparedQuery("""
                SELECT k.id AS sku_id, k.spu_id, k.merchant_id, p.title AS spu_title, k.sku_name,
                       k.spec_json, p.item_type, k.warehouse_code, k.sale_price_cents,
                       k.weight_grams, p.shipping_template_id,
                       k.status AS sku_status, p.sale_status, p.audit_status
                FROM mall_sku k
                JOIN mall_spu p ON p.id = k.spu_id AND p.tenant_id = k.tenant_id
                WHERE k.tenant_id = ? AND k.id IN (%s)
                """.formatted(marks)).execute(Tuple.from(params)).map(rs -> {
            var map = new LinkedHashMap<Long, SkuSnapshot>();
            for (Row row : rs) {
                var snap = new SkuSnapshot(
                        row.getLong("sku_id"),
                        row.getLong("spu_id"),
                        row.getLong("merchant_id"),
                        row.getString("spu_title"),
                        row.getString("sku_name"),
                        jsonMap(row, "spec_json"),
                        ItemType.valueOf(row.getString("item_type")),
                        row.getString("warehouse_code"),
                        row.getLong("sale_price_cents"),
                        row.getInteger("weight_grams"),
                        row.getLong("shipping_template_id"),
                        row.getString("sku_status"),
                        row.getString("sale_status"),
                        row.getString("audit_status"));
                map.put(snap.skuId(), snap);
            }
            return map;
        });
    }

    Future<PayOrder> insertPayOrder(SqlConnection conn, String tenantId, String payOrderNo, String idempotencyKey,
                                    long memberId, String currency, long goodsAmountCents,
                                    long shippingAmountCents, long totalDiscountCents,
                                    long platformDiscountCents, long merchantDiscountCents,
                                    long payAmountCents, String payChannel, String tradeType,
                                    String couponNo, Instant expiresAt) {
        return insertPayOrder(conn, tenantId, payOrderNo, idempotencyKey, memberId, "NORMAL", null,
                currency, goodsAmountCents, shippingAmountCents, totalDiscountCents,
                platformDiscountCents, merchantDiscountCents, payAmountCents,
                payChannel, tradeType, couponNo, couponNo == null ? List.of() : List.of(couponNo),
                0L, 0L, expiresAt);
    }

    Future<PayOrder> insertPayOrder(SqlConnection conn, String tenantId, String payOrderNo, String idempotencyKey,
                                    long memberId, String orderType, Long seckillActivityId,
                                    String currency, long goodsAmountCents,
                                    long shippingAmountCents, long totalDiscountCents,
                                    long platformDiscountCents, long merchantDiscountCents,
                                    long payAmountCents, String payChannel, String tradeType,
                                    String couponNo, List<String> couponNos,
                                    long pointsUsed, long pointsDiscountCents, Instant expiresAt) {
        var now = now();
        String couponNosJson = (couponNos == null || couponNos.isEmpty()) ? null : encodeJsonArray(couponNos);
        return query(conn, """
                INSERT INTO mall_pay_order
                    (tenant_id, pay_order_no, idempotency_key, member_id, order_type, seckill_activity_id, currency,
                     goods_amount_cents, shipping_amount_cents, total_discount_cents,
                     platform_discount_cents, merchant_discount_cents, pay_amount_cents,
                     pay_channel, trade_type, coupon_no, coupon_nos_json, points_used, points_discount_cents,
                     status, expires_at, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'UNPAID', ?, 1, ?, ?)
                """, tenantId, payOrderNo, idempotencyKey, memberId, orderType, seckillActivityId, currency,
                goodsAmountCents, shippingAmountCents, totalDiscountCents,
                platformDiscountCents, merchantDiscountCents, payAmountCents,
                payChannel, tradeType, couponNo, couponNosJson, pointsUsed, pointsDiscountCents,
                utc(expiresAt), now, now)
                .compose(res -> findPayOrderById(conn, tenantId, insertedId(res)));
    }

    Future<Boolean> isPaymentChannelEnabled(SqlClient client, String tenantId, String channelCode) {
        return first(client, """
                SELECT enabled FROM mall_payment_channel_config
                WHERE tenant_id = ? AND channel_code = ?
                """, tenantId, channelCode)
                .map(row -> row == null || row.getInteger("enabled") != 0);
    }

    Future<Void> updatePayOrderInitiation(SqlClient client, String tenantId, long payOrderId,
                                          String gatewayOrderNo, String payUrl,
                                          Map<String, Object> paymentParams) {
        String paramsJson = paymentParams == null || paymentParams.isEmpty() ? null : encodeJson(paymentParams);
        return query(client, """
                UPDATE mall_pay_order
                SET gateway_order_no = COALESCE(gateway_order_no, ?),
                    pay_url = COALESCE(pay_url, ?),
                    payment_params_json = COALESCE(payment_params_json, ?),
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, gatewayOrderNo, payUrl, paramsJson, tenantId, payOrderId).mapEmpty();
    }

    Future<List<PayOrder>> listExpiredUnpaidExternalPayOrders(SqlClient client, String tenantId, int limit) {
        return query(client, "SELECT " + PAY_ORDER_COLUMNS + """
                FROM mall_pay_order
                WHERE tenant_id = ? AND status = 'UNPAID'
                  AND pay_channel NOT IN ('LEDGER_BALANCE', 'MOCK_GATEWAY')
                  AND expires_at <= UTC_TIMESTAMP(3)
                ORDER BY expires_at ASC, id ASC
                LIMIT ?
                """, tenantId, limit).map(rs -> rows(rs, OrderRepository::mapPayOrder));
    }

    Future<Void> touchPayOrderLastQueried(SqlClient client, String tenantId, long payOrderId) {
        return query(client, """
                UPDATE mall_pay_order
                SET last_queried_at = UTC_TIMESTAMP(3), updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, tenantId, payOrderId).mapEmpty();
    }

    Future<PayOrder> findPayOrderById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT " + PAY_ORDER_COLUMNS + " FROM mall_pay_order WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapPayOrder(row));
    }

    Future<PayOrder> findPayOrderByNo(SqlClient client, String tenantId, String payOrderNo) {
        return first(client, "SELECT " + PAY_ORDER_COLUMNS
                        + " FROM mall_pay_order WHERE tenant_id = ? AND pay_order_no = ?",
                tenantId, payOrderNo).map(row -> row == null ? null : mapPayOrder(row));
    }

    Future<PayOrder> lockPayOrderByNo(SqlConnection conn, String tenantId, String payOrderNo) {
        return first(conn, "SELECT " + PAY_ORDER_COLUMNS
                        + " FROM mall_pay_order WHERE tenant_id = ? AND pay_order_no = ? FOR UPDATE",
                tenantId, payOrderNo).map(row -> row == null ? null : mapPayOrder(row));
    }

    Future<PayOrder> findPayOrderByIdempotencyKey(SqlClient client, String tenantId, long memberId,
                                                  String idempotencyKey) {
        return first(client, "SELECT " + PAY_ORDER_COLUMNS
                        + " FROM mall_pay_order WHERE tenant_id = ? AND member_id = ? AND idempotency_key = ?",
                tenantId, memberId, idempotencyKey).map(row -> row == null ? null : mapPayOrder(row));
    }

    Future<Integer> lockUserCoupon(SqlConnection conn, String tenantId, long memberId, long couponId,
                                   String payOrderNo) {
        return query(conn, """
                UPDATE mall_user_coupon
                SET status = 'LOCKED',
                    locked_pay_order_no = ?,
                    locked_at = UTC_TIMESTAMP(3),
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE id = ? AND tenant_id = ? AND member_id = ? AND status = 'AVAILABLE'
                  AND valid_from <= UTC_TIMESTAMP(3) AND valid_to >= UTC_TIMESTAMP(3)
                """, payOrderNo, couponId, tenantId, memberId).map(res -> res.rowCount());
    }

    Future<Void> markCouponUsed(SqlConnection conn, String tenantId, String payOrderNo) {
        return query(conn, """
                UPDATE mall_user_coupon
                SET status = 'USED',
                    used_pay_order_no = ?,
                    used_at = UTC_TIMESTAMP(3),
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND locked_pay_order_no = ? AND status = 'LOCKED'
                """, payOrderNo, tenantId, payOrderNo).mapEmpty();
    }

    Future<Void> releaseLockedCoupon(SqlConnection conn, String tenantId, String payOrderNo) {
        return query(conn, """
                SELECT id FROM mall_user_coupon
                WHERE tenant_id = ? AND locked_pay_order_no = ? AND status = 'LOCKED'
                ORDER BY id ASC
                FOR UPDATE
                """, tenantId, payOrderNo)
                .compose(ignored -> query(conn, """
                        UPDATE mall_user_coupon
                        SET status = CASE WHEN valid_to > UTC_TIMESTAMP(3) THEN 'AVAILABLE' ELSE 'EXPIRED' END,
                            locked_pay_order_no = NULL,
                            locked_at = NULL,
                            version = version + 1,
                            updated_at = UTC_TIMESTAMP(3)
                        WHERE tenant_id = ? AND locked_pay_order_no = ? AND status = 'LOCKED'
                        """, tenantId, payOrderNo))
                .mapEmpty();
    }

    Future<Long> sumUnrefundedQtyByPayOrderNo(SqlClient client, String tenantId, String payOrderNo) {
        return first(client, """
                SELECT COALESCE(SUM(quantity - refunded_qty), 0) AS unrefunded_qty
                FROM mall_order_item
                WHERE tenant_id = ? AND pay_order_no = ?
                """, tenantId, payOrderNo)
                .map(row -> row == null || row.getValue("unrefunded_qty") == null
                        ? 0L : ((Number) row.getValue("unrefunded_qty")).longValue());
    }

    Future<Void> refundUsedCouponsForPayOrder(SqlConnection conn, String tenantId, String payOrderNo) {
        return query(conn, """
                SELECT id FROM mall_user_coupon
                WHERE tenant_id = ? AND used_pay_order_no = ? AND status = 'USED'
                ORDER BY id ASC
                FOR UPDATE
                """, tenantId, payOrderNo)
                .compose(ignored -> query(conn, """
                        UPDATE mall_user_coupon
                        SET status = CASE WHEN valid_to > UTC_TIMESTAMP(3) THEN 'AVAILABLE' ELSE 'EXPIRED' END,
                            locked_pay_order_no = NULL,
                            locked_at = NULL,
                            used_pay_order_no = NULL,
                            used_at = NULL,
                            version = version + 1,
                            updated_at = UTC_TIMESTAMP(3)
                        WHERE tenant_id = ? AND used_pay_order_no = ? AND status = 'USED'
                        """, tenantId, payOrderNo))
                .mapEmpty();
    }

    Future<Void> updatePayOrderLedgerHold(SqlConnection conn, String tenantId, long payOrderId, String ledgerHoldId) {
        return query(conn, """
                UPDATE mall_pay_order
                SET ledger_hold_id = ?, version = version + 1, updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, ledgerHoldId, tenantId, payOrderId).mapEmpty();
    }

    Future<Void> markPayOrderPaid(SqlConnection conn, String tenantId, long payOrderId, String gatewayTradeNo) {
        return query(conn, """
                UPDATE mall_pay_order
                SET status = 'PAID',
                    gateway_trade_no = COALESCE(?, gateway_trade_no),
                    paid_at = UTC_TIMESTAMP(3),
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, gatewayTradeNo, tenantId, payOrderId).mapEmpty();
    }

    Future<Void> updatePayOrderLedgerTx(SqlConnection conn, String tenantId, long payOrderId, long ledgerTxId) {
        return query(conn, """
                UPDATE mall_pay_order
                SET ledger_tx_id = ?, updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, ledgerTxId, tenantId, payOrderId).mapEmpty();
    }

    Future<Void> markPayOrderClosed(SqlConnection conn, String tenantId, long payOrderId, String closeReason) {
        return query(conn, """
                UPDATE mall_pay_order
                SET status = 'CLOSED',
                    closed_at = UTC_TIMESTAMP(3),
                    close_reason = ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, closeReason, tenantId, payOrderId).mapEmpty();
    }

    Future<MallOrder> insertOrder(SqlConnection conn, String tenantId, String orderNo, long payOrderId,
                                  String payOrderNo, long memberId, long merchantId,
                                  long goodsAmountCents, long shippingAmountCents, long totalDiscountCents,
                                  long platformDiscountCents, long merchantDiscountCents,
                                  long payableAmountCents, String receiverName, String receiverMobile,
                                  String receiverAddress, Long receiverAddressId, String receiverProvince,
                                  String receiverCity, String receiverDistrict, String receiverRegionCode,
                                  String buyerRemark, FulfillmentType fulfillmentType,
                                  PickupModels.StoreSnapshot pickupStore) {
        var now = now();
        FulfillmentType fulfillment = fulfillmentType == null ? FulfillmentType.DELIVERY : fulfillmentType;
        Long pickupStoreId = pickupStore == null ? null : pickupStore.storeId();
        Long pickupMerchantId = pickupStore == null ? null : pickupStore.merchantId();
        String pickupStoreNo = pickupStore == null ? null : pickupStore.storeNo();
        String pickupStoreName = pickupStore == null ? null : pickupStore.name();
        String pickupStoreAddress = pickupStore == null ? null
                : String.join(" ", pickupStore.provinceName(), pickupStore.cityName(),
                        pickupStore.districtName(), pickupStore.detailAddress()).strip();
        String pickupContactName = pickupStore == null ? null : pickupStore.contactName();
        String pickupContactMobile = pickupStore == null ? null : pickupStore.contactMobile();
        String pickupRegionCode = pickupStore == null ? null : pickupStore.regionCode();
        String pickupHoursJson = pickupStore == null ? null : PickupRepository.encodeHours(pickupStore.businessHours());
        return query(conn, """
                INSERT INTO mall_order
                    (tenant_id, order_no, pay_order_id, pay_order_no, member_id, merchant_id,
                     fulfillment_type, pickup_store_id, pickup_store_merchant_id, pickup_store_no, pickup_store_name,
                     pickup_store_address, pickup_store_contact_name, pickup_store_contact_mobile,
                     pickup_store_region_code, pickup_store_business_hours_json,
                     goods_amount_cents, shipping_amount_cents, total_discount_cents,
                     platform_discount_cents, merchant_discount_cents, payable_amount_cents,
                     refunded_amount_cents, status, receiver_name, receiver_mobile,
                     receiver_address, receiver_address_id, receiver_province, receiver_city,
                     receiver_district, receiver_region_code, buyer_remark, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 'PENDING_PAYMENT',
                        ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                """, tenantId, orderNo, payOrderId, payOrderNo, memberId, merchantId,
                fulfillment.name(), pickupStoreId, pickupMerchantId == null ? 0L : pickupMerchantId, pickupStoreNo, pickupStoreName,
                pickupStoreAddress, pickupContactName, pickupContactMobile,
                pickupRegionCode, pickupHoursJson,
                goodsAmountCents, shippingAmountCents, totalDiscountCents,
                platformDiscountCents, merchantDiscountCents, payableAmountCents,
                receiverName, receiverMobile, receiverAddress, receiverAddressId,
                receiverProvince, receiverCity, receiverDistrict, receiverRegionCode,
                buyerRemark, now, now)
                .compose(res -> findOrderById(conn, tenantId, insertedId(res)));
    }

    Future<OrderItem> insertOrderItem(SqlConnection conn, String tenantId, long orderId, String orderNo,
                                      String payOrderNo, long merchantId, long spuId, long skuId,
                                      String spuTitle, String skuName, Map<String, Object> specSnapshot,
                                      ItemType itemType, String warehouseCode, long unitPriceCents,
                                      int quantity, long lineSubtotalCents, long totalDiscountCents,
                                      long platformDiscountCents, long merchantDiscountCents,
                                      long payableAmountCents) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_order_item
                    (tenant_id, order_id, order_no, pay_order_no, merchant_id, spu_id, sku_id,
                     spu_title, sku_name, spec_snapshot_json, item_type, warehouse_code,
                     unit_price_cents, quantity, line_subtotal_cents, total_discount_cents,
                     platform_discount_cents, merchant_discount_cents, payable_amount_cents,
                     refunded_qty, refunded_amount_cents, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?)
                """, tenantId, orderId, orderNo, payOrderNo, merchantId, spuId, skuId,
                spuTitle, skuName, encodeJson(specSnapshot == null ? Map.of() : specSnapshot),
                itemType.name(), warehouseCode, unitPriceCents, quantity, lineSubtotalCents,
                totalDiscountCents, platformDiscountCents, merchantDiscountCents, payableAmountCents, now)
                .compose(res -> findOrderItemById(conn, tenantId, insertedId(res)));
    }

    Future<OrderPromoAllocation> insertPromoAllocation(SqlConnection conn, String tenantId, String payOrderNo,
                                                       String orderNo, long orderItemId, long merchantId,
                                                       String promoType, long promoId, String couponNo,
                                                       FundingParty fundingParty, int platformShareBps,
                                                       long totalDiscountCents, long platformBearCents,
                                                       long merchantBearCents) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_order_promo_allocation
                    (tenant_id, pay_order_no, order_no, order_item_id, merchant_id, promo_type,
                     promo_id, coupon_no, funding_party, platform_share_bps,
                     total_discount_cents, platform_bear_cents, merchant_bear_cents, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, tenantId, payOrderNo, orderNo, orderItemId, merchantId, promoType,
                promoId, couponNo, fundingParty.name(), platformShareBps,
                totalDiscountCents, platformBearCents, merchantBearCents, now)
                .compose(res -> findPromoAllocationById(conn, tenantId, insertedId(res)));
    }

    Future<Void> deleteCartItems(SqlConnection conn, String tenantId, long memberId, List<Long> skuIds) {
        if (skuIds.isEmpty()) {
            return Future.succeededFuture();
        }
        String marks = String.join(",", Collections.nCopies(skuIds.size(), "?"));
        var params = new ArrayList<Object>(skuIds.size() + 2);
        params.add(tenantId);
        params.add(memberId);
        params.addAll(skuIds);
        return conn.preparedQuery("DELETE FROM mall_cart_item WHERE tenant_id = ? AND member_id = ? AND sku_id IN ("
                + marks + ")").execute(Tuple.from(params)).mapEmpty();
    }

    Future<MallOrder> findOrderById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT " + ORDER_COLUMNS + " FROM mall_order WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapOrder(row));
    }

    Future<MallOrder> findOrderByNo(SqlClient client, String tenantId, String orderNo) {
        return first(client, "SELECT " + ORDER_COLUMNS + " FROM mall_order WHERE tenant_id = ? AND order_no = ?",
                tenantId, orderNo).map(row -> row == null ? null : mapOrder(row));
    }

    Future<MallOrder> lockOrderByNo(SqlConnection conn, String tenantId, String orderNo) {
        return first(conn, "SELECT " + ORDER_COLUMNS + " FROM mall_order WHERE tenant_id = ? AND order_no = ? FOR UPDATE",
                tenantId, orderNo).map(row -> row == null ? null : mapOrder(row));
    }

    Future<List<MallOrder>> findOrdersByPayOrderNo(SqlClient client, String tenantId, String payOrderNo) {
        return query(client, "SELECT " + ORDER_COLUMNS
                        + " FROM mall_order WHERE tenant_id = ? AND pay_order_no = ? ORDER BY id ASC",
                tenantId, payOrderNo).map(rs -> rows(rs, OrderRepository::mapOrder));
    }

    Future<List<MallOrder>> lockOrdersByPayOrderNo(SqlConnection conn, String tenantId, String payOrderNo) {
        return query(conn, "SELECT " + ORDER_COLUMNS
                        + " FROM mall_order WHERE tenant_id = ? AND pay_order_no = ? ORDER BY id ASC FOR UPDATE",
                tenantId, payOrderNo).map(rs -> rows(rs, OrderRepository::mapOrder));
    }

    Future<Void> markOrdersPaid(SqlConnection conn, String tenantId, String payOrderNo) {
        return query(conn, """
                UPDATE mall_order
                SET status = CASE WHEN fulfillment_type = 'PICKUP'
                        THEN 'PICKUP_PENDING_VERIFY' ELSE 'PAID' END,
                    paid_at = UTC_TIMESTAMP(3),
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND pay_order_no = ? AND status = 'PENDING_PAYMENT'
                """, tenantId, payOrderNo).mapEmpty();
    }

    Future<Void> recordOrderPaidAnalyticsEvents(SqlConnection conn, String tenantId, String payOrderNo,
                                                long memberId, List<MallOrder> orders) {
        if (memberId <= 0L || orders == null || orders.isEmpty()) {
            return Future.succeededFuture();
        }
        Set<Long> merchants = new LinkedHashSet<>();
        for (MallOrder order : orders) {
            if (order.merchantId() > 0L) {
                merchants.add(order.merchantId());
            }
        }
        Future<Void> chain = Future.succeededFuture();
        for (Long merchantId : merchants) {
            chain = chain.compose(ignored -> query(conn, """
                    INSERT IGNORE INTO mall_analytics_event
                        (tenant_id, event_id, event_type, member_id, visitor_id, merchant_id,
                         spu_id, sku_id, occurred_at, received_at)
                    VALUES (?, ?, 'ORDER_PAID', ?, ?, ?, 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                    """, tenantId, "ORDER_PAID:" + payOrderNo + ":" + merchantId,
                    memberId, "member:" + memberId, merchantId).mapEmpty());
        }
        return chain;
    }

    Future<Void> updateOrderPayLedgerTx(SqlConnection conn, String tenantId, long orderId, long payLedgerTxId) {
        return query(conn, """
                UPDATE mall_order
                SET pay_ledger_tx_id = ?, updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, payLedgerTxId, tenantId, orderId).mapEmpty();
    }

    Future<Void> markOrdersClosed(SqlConnection conn, String tenantId, String payOrderNo, String closeReason) {
        return query(conn, """
                UPDATE mall_order
                SET status = 'CLOSED',
                    closed_at = UTC_TIMESTAMP(3),
                    close_reason = ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND pay_order_no = ? AND status = 'PENDING_PAYMENT'
                """, closeReason, tenantId, payOrderNo).mapEmpty();
    }

    Future<Void> markOrderCompleted(SqlConnection conn, String tenantId, long orderId, Long settlementLedgerTxId,
                                    long settledPlatformPromoCents, long settledCommissionCents) {
        return query(conn, """
                UPDATE mall_order
                SET status = 'COMPLETED',
                    settlement_ledger_tx_id = ?,
                    settled_platform_promo_cents = ?,
                    settled_commission_cents = ?,
                    completed_at = UTC_TIMESTAMP(3),
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, settlementLedgerTxId, settledPlatformPromoCents, settledCommissionCents,
                tenantId, orderId).mapEmpty();
    }

    Future<Void> updateOrderShipmentStatus(SqlConnection conn, String tenantId, long orderId, OrderStatus status) {
        return query(conn, """
                UPDATE mall_order
                SET status = ?, version = version + 1, updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, status.name(), tenantId, orderId).mapEmpty();
    }

    Future<Void> incrementOrderItemShippedQty(SqlConnection conn, String tenantId, long orderItemId, int addQty) {
        return query(conn, """
                UPDATE mall_order_item
                SET shipped_qty = shipped_qty + ?
                WHERE tenant_id = ? AND id = ?
                """, addQty, tenantId, orderItemId).mapEmpty();
    }

    Future<Void> applyOrderRefundTotals(SqlConnection conn, String tenantId, long orderId,
                                        long addRefundBuyerCents, long addRefundShippingCents,
                                        long addRefundPlatformPromoCents, long addRefundCommissionCents) {
        return query(conn, """
                UPDATE mall_order
                SET refunded_amount_cents = refunded_amount_cents + ?,
                    shipping_refunded_cents = shipping_refunded_cents + ?,
                    refunded_platform_promo_cents = refunded_platform_promo_cents + ?,
                    refunded_commission_cents = refunded_commission_cents + ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, addRefundBuyerCents, addRefundShippingCents, addRefundPlatformPromoCents,
                addRefundCommissionCents, tenantId, orderId).mapEmpty();
    }

    Future<Void> applyOrderItemRefundTotals(SqlConnection conn, String tenantId, long orderItemId,
                                            int addQty, long addRefundBuyerCents,
                                            long addRefundPlatformPromoCents, long addRefundMerchantPromoCents) {
        return query(conn, """
                UPDATE mall_order_item
                SET refunded_qty = refunded_qty + ?,
                    refunded_amount_cents = refunded_amount_cents + ?,
                    refunded_platform_discount_cents = refunded_platform_discount_cents + ?,
                    refunded_merchant_discount_cents = refunded_merchant_discount_cents + ?
                WHERE tenant_id = ? AND id = ?
                """, addQty, addRefundBuyerCents, addRefundPlatformPromoCents, addRefundMerchantPromoCents,
                tenantId, orderItemId).mapEmpty();
    }

    Future<OrderItem> findOrderItemById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT " + ORDER_ITEM_COLUMNS + " FROM mall_order_item WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapOrderItem(row));
    }

    Future<List<OrderItem>> findItemsByOrderId(SqlClient client, String tenantId, long orderId) {
        return query(client, "SELECT " + ORDER_ITEM_COLUMNS
                        + " FROM mall_order_item WHERE tenant_id = ? AND order_id = ? ORDER BY id ASC",
                tenantId, orderId).map(rs -> rows(rs, OrderRepository::mapOrderItem));
    }

    Future<List<OrderItem>> lockItemsByOrderId(SqlConnection conn, String tenantId, long orderId) {
        return query(conn, "SELECT " + ORDER_ITEM_COLUMNS
                        + " FROM mall_order_item WHERE tenant_id = ? AND order_id = ? ORDER BY id ASC FOR UPDATE",
                tenantId, orderId).map(rs -> rows(rs, OrderRepository::mapOrderItem));
    }

    Future<Map<Long, Long>> findSpuCategoryIds(SqlClient client, String tenantId, Collection<Long> spuIds) {
        if (spuIds == null || spuIds.isEmpty()) {
            return Future.succeededFuture(Map.of());
        }
        var uniqueIds = spuIds.stream().distinct().toList();
        String marks = String.join(",", Collections.nCopies(uniqueIds.size(), "?"));
        var params = new ArrayList<Object>(uniqueIds.size() + 1);
        params.add(tenantId);
        params.addAll(uniqueIds);
        return client.preparedQuery("SELECT id, category_id FROM mall_spu WHERE tenant_id = ? AND id IN (" + marks + ")")
                .execute(Tuple.from(params))
                .map(rs -> {
                    var map = new LinkedHashMap<Long, Long>();
                    for (Row row : rs) {
                        map.put(row.getLong("id"), row.getLong("category_id"));
                    }
                    return map;
                });
    }

    Future<Map<Long, List<OrderItem>>> findItemsByOrderIds(SqlClient client, String tenantId, List<Long> orderIds) {
        if (orderIds.isEmpty()) {
            return Future.succeededFuture(Map.of());
        }
        String marks = String.join(",", Collections.nCopies(orderIds.size(), "?"));
        var params = new ArrayList<Object>(orderIds.size() + 1);
        params.add(tenantId);
        params.addAll(orderIds);
        return client.preparedQuery("SELECT " + ORDER_ITEM_COLUMNS
                        + " FROM mall_order_item WHERE tenant_id = ? AND order_id IN (" + marks + ") ORDER BY id ASC")
                .execute(Tuple.from(params)).map(rs -> {
                    var grouped = new LinkedHashMap<Long, List<OrderItem>>();
                    for (Row row : rs) {
                        OrderItem item = mapOrderItem(row);
                        grouped.computeIfAbsent(item.orderId(), ignored -> new ArrayList<>()).add(item);
                    }
                    return grouped;
                });
    }

    Future<OrderPromoAllocation> findPromoAllocationById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT " + PROMO_ALLOC_COLUMNS
                        + " FROM mall_order_promo_allocation WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapPromoAllocation(row));
    }

    Future<List<OrderPromoAllocation>> findPromosByOrderNo(SqlClient client, String tenantId, String orderNo) {
        return query(client, "SELECT " + PROMO_ALLOC_COLUMNS
                        + " FROM mall_order_promo_allocation WHERE tenant_id = ? AND order_no = ? ORDER BY id ASC",
                tenantId, orderNo).map(rs -> rows(rs, OrderRepository::mapPromoAllocation));
    }

    Future<Map<String, List<OrderPromoAllocation>>> findPromosByPayOrderNo(SqlClient client, String tenantId,
                                                                            String payOrderNo) {
        return query(client, "SELECT " + PROMO_ALLOC_COLUMNS
                        + " FROM mall_order_promo_allocation WHERE tenant_id = ? AND pay_order_no = ? ORDER BY id ASC",
                tenantId, payOrderNo).map(rs -> {
            var grouped = new LinkedHashMap<String, List<OrderPromoAllocation>>();
            for (Row row : rs) {
                OrderPromoAllocation alloc = mapPromoAllocation(row);
                grouped.computeIfAbsent(alloc.orderNo(), ignored -> new ArrayList<>()).add(alloc);
            }
            return grouped;
        });
    }

    Future<PageResult<MallOrder>> listMemberOrders(SqlClient client, String tenantId, long memberId,
                                                   ListOrdersQuery query) {
        var where = new StringBuilder(" WHERE tenant_id = ? AND member_id = ?");
        var params = new ArrayList<Object>();
        params.add(tenantId);
        params.add(memberId);
        appendOrderFilters(where, params, query);
        return executeOrderPage(client, where.toString(), params, query);
    }

    Future<PageResult<MallOrder>> listAdminOrders(SqlClient client, String tenantId, SqlFilterClause scopeFilter,
                                                  ListOrdersQuery query) {
        var where = new StringBuilder(" WHERE tenant_id = ?").append(scopeFilter.sqlFragment());
        var params = new ArrayList<Object>();
        params.add(tenantId);
        params.addAll(scopeFilter.params());
        if (query.merchantId() != null) {
            where.append(" AND merchant_id = ?");
            params.add(query.merchantId());
        }
        appendOrderFilters(where, params, query);
        return executeOrderPage(client, where.toString(), params, query);
    }

    private static void appendOrderFilters(StringBuilder where, List<Object> params, ListOrdersQuery query) {
        if (query.status() != null) {
            where.append(" AND status = ?");
            params.add(query.status().name());
        }
        if (query.orderNo() != null && !query.orderNo().isBlank()) {
            where.append(" AND order_no = ?");
            params.add(query.orderNo().strip());
        }
        if (query.payOrderNo() != null && !query.payOrderNo().isBlank()) {
            where.append(" AND pay_order_no = ?");
            params.add(query.payOrderNo().strip());
        }
    }

    private static Future<PageResult<MallOrder>> executeOrderPage(SqlClient client, String where, List<Object> params,
                                                                  ListOrdersQuery query) {
        String countSql = "SELECT COUNT(*) FROM mall_order" + where;
        int offset = (query.page() - 1) * query.pageSize();
        var dataParams = new ArrayList<Object>(params);
        dataParams.add(query.pageSize());
        dataParams.add(offset);
        String dataSql = "SELECT " + ORDER_COLUMNS + " FROM mall_order" + where + " ORDER BY id DESC LIMIT ? OFFSET ?";
        return client.preparedQuery(countSql).execute(Tuple.from(params)).compose(countRs -> {
            long total = countRs.iterator().next().getLong(0);
            if (total == 0) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, query.page(), query.pageSize()));
            }
            return client.preparedQuery(dataSql).execute(Tuple.from(dataParams))
                    .map(rs -> new PageResult<>(rows(rs, OrderRepository::mapOrder),
                            total, query.page(), query.pageSize()));
        });
    }

    private static PayOrder mapPayOrder(Row row) {
        String couponNo = row.getString("coupon_no");
        List<String> couponNos = jsonStringList(row, "coupon_nos_json");
        if (couponNos == null) {
            couponNos = couponNo == null ? List.of() : List.of(couponNo);
        }
        return new PayOrder(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("pay_order_no"),
                row.getString("idempotency_key"),
                row.getLong("member_id"),
                row.getString("order_type"),
                row.getLong("seckill_activity_id"),
                row.getString("currency"),
                row.getLong("goods_amount_cents"),
                row.getLong("shipping_amount_cents"),
                row.getLong("total_discount_cents"),
                row.getLong("platform_discount_cents"),
                row.getLong("merchant_discount_cents"),
                row.getLong("pay_amount_cents"),
                row.getString("pay_channel"),
                row.getString("trade_type"),
                row.getString("gateway_trade_no"),
                row.getString("gateway_order_no"),
                row.getString("pay_url"),
                row.getValue("payment_params_json") == null ? null : jsonMap(row, "payment_params_json"),
                row.getString("ledger_hold_id"),
                row.getLong("ledger_tx_id"),
                couponNo,
                couponNos,
                row.getLong("points_used"),
                row.getLong("points_discount_cents"),
                PayOrderStatus.valueOf(row.getString("status")),
                instant(row, "expires_at"),
                instant(row, "paid_at"),
                instant(row, "closed_at"),
                row.getString("close_reason"),
                instant(row, "last_queried_at"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static MallOrder mapOrder(Row row) {
        return new MallOrder(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("order_no"),
                row.getLong("pay_order_id"),
                row.getString("pay_order_no"),
                row.getLong("member_id"),
                row.getLong("merchant_id"),
                FulfillmentType.valueOf(row.getString("fulfillment_type")),
                nullableLong(row, "pickup_store_id"),
                nullableLong(row, "pickup_store_merchant_id"),
                row.getString("pickup_store_no"),
                row.getString("pickup_store_name"),
                row.getString("pickup_store_address"),
                row.getString("pickup_store_contact_name"),
                row.getString("pickup_store_contact_mobile"),
                row.getString("pickup_store_region_code"),
                jsonColumnString(row, "pickup_store_business_hours_json"),
                row.getLong("goods_amount_cents"),
                row.getLong("shipping_amount_cents"),
                row.getLong("total_discount_cents"),
                row.getLong("platform_discount_cents"),
                row.getLong("merchant_discount_cents"),
                row.getLong("payable_amount_cents"),
                row.getLong("refunded_amount_cents"),
                row.getLong("shipping_refunded_cents"),
                row.getLong("settled_platform_promo_cents"),
                row.getLong("settled_commission_cents"),
                row.getLong("refunded_platform_promo_cents"),
                row.getLong("refunded_commission_cents"),
                OrderStatus.valueOf(row.getString("status")),
                row.getString("receiver_name"),
                row.getString("receiver_mobile"),
                row.getString("receiver_address"),
                row.getLong("receiver_address_id"),
                row.getString("receiver_province"),
                row.getString("receiver_city"),
                row.getString("receiver_district"),
                row.getString("receiver_region_code"),
                row.getString("buyer_remark"),
                row.getLong("pay_ledger_tx_id"),
                row.getLong("settlement_ledger_tx_id"),
                instant(row, "paid_at"),
                instant(row, "completed_at"),
                instant(row, "closed_at"),
                row.getString("close_reason"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static String jsonColumnString(Row row, String column) {
        Object value = row.getValue(column);
        if (value == null) {
            return null;
        }
        if (value instanceof io.vertx.core.json.JsonArray arr) {
            return arr.encode();
        }
        if (value instanceof io.vertx.core.json.JsonObject obj) {
            return obj.encode();
        }
        if (value instanceof byte[] bytes) {
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        }
        return String.valueOf(value);
    }

    private static Long nullableLong(Row row, String column) {
        Object value = row.getValue(column);
        return value == null ? null : ((Number) value).longValue();
    }

    private static OrderItem mapOrderItem(Row row) {
        return new OrderItem(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("order_id"),
                row.getString("order_no"),
                row.getString("pay_order_no"),
                row.getLong("merchant_id"),
                row.getLong("spu_id"),
                row.getLong("sku_id"),
                row.getString("spu_title"),
                row.getString("sku_name"),
                jsonMap(row, "spec_snapshot_json"),
                ItemType.valueOf(row.getString("item_type")),
                row.getString("warehouse_code"),
                row.getLong("unit_price_cents"),
                row.getInteger("quantity"),
                row.getLong("line_subtotal_cents"),
                row.getLong("total_discount_cents"),
                row.getLong("platform_discount_cents"),
                row.getLong("merchant_discount_cents"),
                row.getLong("payable_amount_cents"),
                row.getInteger("shipped_qty"),
                row.getInteger("refunded_qty"),
                row.getLong("refunded_amount_cents"),
                row.getLong("refunded_platform_discount_cents"),
                row.getLong("refunded_merchant_discount_cents"),
                instant(row, "created_at"));
    }

    private static OrderPromoAllocation mapPromoAllocation(Row row) {
        return new OrderPromoAllocation(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("pay_order_no"),
                row.getString("order_no"),
                row.getLong("order_item_id"),
                row.getLong("merchant_id"),
                row.getString("promo_type"),
                row.getLong("promo_id"),
                row.getString("coupon_no"),
                FundingParty.valueOf(row.getString("funding_party")),
                row.getInteger("platform_share_bps"),
                row.getLong("total_discount_cents"),
                row.getLong("platform_bear_cents"),
                row.getLong("merchant_bear_cents"),
                instant(row, "created_at"));
    }
}
