package io.ledgermall.extension;

import io.adminplatform.api.OutboxEvent;
import io.adminplatform.api.OutboxHandler;
import io.ledgermall.channels.WechatShippingClient;
import io.ledgermall.channels.WechatShippingClient.UploadShippingCommand;
import io.ledgermall.channels.WechatShippingClient.UploadShippingResult;
import io.ledgermall.core.internal.DefaultShipmentService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Outbox consumer for {@link DefaultShipmentService#TOPIC_WECHAT_SHIPPING_UPLOAD}.
 * Asynchronously uploads WeChat MiniProgram shipping info and records upload status & retry logs.
 */
public final class MallWechatShippingOutboxHandler implements OutboxHandler {
    private static final Logger LOG = LoggerFactory.getLogger(MallWechatShippingOutboxHandler.class);

    private final Pool pool;
    private final WechatShippingClient shippingClient;

    public MallWechatShippingOutboxHandler(Pool pool, WechatShippingClient shippingClient) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.shippingClient = Objects.requireNonNull(shippingClient, "shippingClient");
    }

    @Override
    public Future<Void> handle(OutboxEvent event) {
        if (event == null || !DefaultShipmentService.TOPIC_WECHAT_SHIPPING_UPLOAD.equals(event.topic())) {
            return Future.succeededFuture();
        }
        JsonObject payload = event.payload() == null ? new JsonObject() : event.payload();
        String tenantId = nonBlankOrDefault(payload.getString("tenantId"), "default");
        String shipmentNo = payload.getString("shipmentNo");
        String orderNo = payload.getString("orderNo");
        String payOrderNo = payload.getString("payOrderNo");
        long memberId = payload.getLong("memberId", 0L);
        String carrierCode = nonBlankOrDefault(payload.getString("carrierCode"), "");
        String trackingNo = nonBlankOrDefault(payload.getString("trackingNo"), "");
        String orderStatus = nonBlankOrDefault(payload.getString("orderStatus"), "SHIPPED");

        if (isBlank(shipmentNo) || isBlank(orderNo) || isBlank(payOrderNo)) {
            return Future.succeededFuture();
        }

        String expressCompany = WechatShippingClient.mapExpressCompany(carrierCode);

        return loadUploadState(tenantId, shipmentNo).compose(existing -> {
            if (existing != null && "SUCCEEDED".equals(existing.status())) {
                return Future.succeededFuture();
            }
            int nextAttempt = (existing == null ? 0 : existing.attemptCount()) + 1;

            return loadContext(tenantId, orderNo, payOrderNo, shipmentNo, memberId).compose(ctx -> {
                if (!shippingClient.isConfigured()) {
                    return recordOutcome(
                            tenantId, shipmentNo, orderNo, payOrderNo,
                            ctx.transactionId(), expressCompany, trackingNo,
                            nextAttempt, "SKIPPED", null,
                            "WeChat MiniApp shipping client is not configured", null, null);
                }
                if (isBlank(ctx.openId())) {
                    return recordOutcome(
                            tenantId, shipmentNo, orderNo, payOrderNo,
                            ctx.transactionId(), expressCompany, trackingNo,
                            nextAttempt, "SKIPPED", null,
                            "No WECHAT_MINIAPP openId bound for member " + memberId, null, null);
                }

                boolean isAllDelivered = "SHIPPED".equalsIgnoreCase(orderStatus)
                        || "SHIPPED".equalsIgnoreCase(ctx.orderStatus());
                var cmd = new UploadShippingCommand(
                        ctx.transactionId(),
                        payOrderNo,
                        ctx.openId(),
                        carrierCode,
                        trackingNo,
                        ctx.receiverMobile(),
                        ctx.itemDesc(),
                        isAllDelivered);

                return shippingClient.uploadShippingInfo(cmd)
                        .recover(err -> {
                            String errMsg = truncate(err.getMessage(), 512);
                            LOG.warn("WeChat shipping upload exception for shipment {} (attempt {}): {}",
                                    shipmentNo, nextAttempt, errMsg);
                            return Future.succeededFuture(
                                    new UploadShippingResult(false, -1, errMsg, null, null));
                        })
                        .compose(res -> handleClientResult(
                                tenantId, shipmentNo, orderNo, payOrderNo,
                                ctx.transactionId(), expressCompany, trackingNo,
                                nextAttempt, res));
            });
        });
    }

    private Future<Void> handleClientResult(
            String tenantId,
            String shipmentNo,
            String orderNo,
            String payOrderNo,
            String transactionId,
            String expressCompany,
            String trackingNo,
            int attemptNo,
            UploadShippingResult res) {
        if (res.success()) {
            return recordOutcome(
                    tenantId, shipmentNo, orderNo, payOrderNo,
                    transactionId, expressCompany, trackingNo,
                    attemptNo, "SUCCEEDED", res.errcode(), res.errmsg(),
                    res.requestJson(), res.responseJson());
        }
        String errMsg = "WeChat upload_shipping_info failed errcode=" + res.errcode()
                + ", errmsg=" + nonBlankOrDefault(res.errmsg(), "");
        return recordOutcome(
                tenantId, shipmentNo, orderNo, payOrderNo,
                transactionId, expressCompany, trackingNo,
                attemptNo, "FAILED", res.errcode(), truncate(res.errmsg(), 512),
                res.requestJson(), res.responseJson())
                .compose(ignored -> Future.failedFuture(new IllegalStateException(errMsg)));
    }

    private record UploadState(String status, int attemptCount) {}

    private record ShippingUploadContext(
            String transactionId,
            String orderStatus,
            String receiverMobile,
            String openId,
            String itemDesc) {}

    private Future<UploadState> loadUploadState(String tenantId, String shipmentNo) {
        return pool.preparedQuery("""
                        SELECT status, attempt_count
                        FROM mall_wechat_shipping_upload
                        WHERE tenant_id = ? AND shipment_no = ?
                        """)
                .execute(Tuple.of(tenantId, shipmentNo))
                .map(rs -> {
                    if (rs.size() == 0) {
                        return null;
                    }
                    Row row = rs.iterator().next();
                    return new UploadState(row.getString("status"), row.getInteger("attempt_count"));
                });
    }

    private Future<ShippingUploadContext> loadContext(
            String tenantId,
            String orderNo,
            String payOrderNo,
            String shipmentNo,
            long memberId) {
        Future<String> txFuture = pool.preparedQuery("""
                        SELECT gateway_trade_no
                        FROM mall_pay_order
                        WHERE tenant_id = ? AND pay_order_no = ?
                        """)
                .execute(Tuple.of(tenantId, payOrderNo))
                .map(rs -> rs.size() == 0 ? null : rs.iterator().next().getString("gateway_trade_no"));

        Future<Row> orderFuture = pool.preparedQuery("""
                        SELECT status, receiver_mobile
                        FROM mall_order
                        WHERE tenant_id = ? AND order_no = ?
                        """)
                .execute(Tuple.of(tenantId, orderNo))
                .map(rs -> rs.size() == 0 ? null : rs.iterator().next());

        Future<String> openIdFuture = memberId <= 0L
                ? Future.succeededFuture(null)
                : pool.preparedQuery("""
                                SELECT open_id
                                FROM mall_member_oauth_binding
                                WHERE tenant_id = ? AND member_id = ? AND provider = 'WECHAT_MINIAPP'
                                ORDER BY id ASC
                                LIMIT 1
                                """)
                        .execute(Tuple.of(tenantId, memberId))
                        .map(rs -> rs.size() == 0 ? null : rs.iterator().next().getString("open_id"));

        Future<String> itemsFuture = pool.preparedQuery("""
                        SELECT oi.spu_title, oi.sku_name, si.quantity
                        FROM mall_shipment_item si
                        JOIN mall_order_item oi
                          ON oi.tenant_id = si.tenant_id AND oi.id = si.order_item_id
                        WHERE si.tenant_id = ? AND si.shipment_no = ?
                        ORDER BY si.id ASC
                        """)
                .execute(Tuple.of(tenantId, shipmentNo))
                .map(rs -> {
                    List<String> titles = new ArrayList<>(rs.size());
                    for (Row row : rs) {
                        String spuTitle = nonBlankOrDefault(row.getString("spu_title"), "商品");
                        String skuName = row.getString("sku_name");
                        int qty = row.getInteger("quantity");
                        String entry = (skuName == null || skuName.isBlank())
                                ? spuTitle + " x" + qty
                                : spuTitle + "(" + skuName + ") x" + qty;
                        titles.add(entry);
                    }
                    return WechatShippingClient.buildItemDesc(titles);
                });

        return Future.all(txFuture, orderFuture, openIdFuture, itemsFuture).map(all -> {
            String txId = all.resultAt(0);
            Row orderRow = all.resultAt(1);
            String orderStatus = orderRow == null ? "SHIPPED" : orderRow.getString("status");
            String receiverMobile = orderRow == null ? null : orderRow.getString("receiver_mobile");
            String openId = all.resultAt(2);
            String itemDesc = all.resultAt(3);
            return new ShippingUploadContext(txId, orderStatus, receiverMobile, openId, itemDesc);
        });
    }

    private Future<Void> recordOutcome(
            String tenantId,
            String shipmentNo,
            String orderNo,
            String payOrderNo,
            String transactionId,
            String expressCompany,
            String trackingNo,
            int attemptNo,
            String status,
            Integer errcode,
            String errmsg,
            String requestPayload,
            String responsePayload) {
        String safeErrmsg = truncate(errmsg, 512);
        String safeReq = truncate(requestPayload, 4000);
        String safeResp = truncate(responsePayload, 4000);

        return pool.withTransaction(conn -> conn.preparedQuery("""
                        INSERT INTO mall_wechat_shipping_upload (
                            tenant_id, shipment_no, order_no, pay_order_no,
                            transaction_id, wechat_express_company, tracking_no,
                            status, attempt_count, wechat_errcode, wechat_errmsg,
                            last_attempt_at, succeeded_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3), IF(? = 'SUCCEEDED', UTC_TIMESTAMP(3), NULL))
                        ON DUPLICATE KEY UPDATE
                            transaction_id = VALUES(transaction_id),
                            wechat_express_company = VALUES(wechat_express_company),
                            tracking_no = VALUES(tracking_no),
                            status = VALUES(status),
                            attempt_count = VALUES(attempt_count),
                            wechat_errcode = VALUES(wechat_errcode),
                            wechat_errmsg = VALUES(wechat_errmsg),
                            last_attempt_at = UTC_TIMESTAMP(3),
                            succeeded_at = IF(VALUES(status) = 'SUCCEEDED', UTC_TIMESTAMP(3), succeeded_at)
                        """)
                .execute(Tuple.from(new Object[]{
                        tenantId, shipmentNo, orderNo, payOrderNo,
                        transactionId, expressCompany, trackingNo,
                        status, attemptNo, errcode, safeErrmsg, status
                }))
                .compose(ignored -> conn.preparedQuery("""
                                INSERT INTO mall_wechat_shipping_retry_log (
                                    tenant_id, shipment_no, attempt_no, status,
                                    wechat_errcode, wechat_errmsg, request_payload, response_payload
                                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                                """)
                        .execute(Tuple.from(new Object[]{
                                tenantId, shipmentNo, attemptNo, status,
                                errcode, safeErrmsg, safeReq, safeResp
                        })))
                .mapEmpty());
    }

    private static boolean isBlank(String val) {
        return val == null || val.isBlank();
    }

    private static String nonBlankOrDefault(String val, String def) {
        return isBlank(val) ? def : val.strip();
    }

    private static String truncate(String val, int maxLen) {
        if (val == null) {
            return null;
        }
        return val.length() <= maxLen ? val : val.substring(0, maxLen);
    }
}
