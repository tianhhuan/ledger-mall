package io.ledgermall.extension;

import io.adminplatform.api.OutboxEvent;
import io.adminplatform.api.OutboxHandler;
import io.ledgermall.core.internal.DefaultAfterSaleService;
import io.ledgermall.core.internal.DefaultOrderService;
import io.ledgermall.core.internal.DefaultShipmentService;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.GroupBuyService;
import io.ledgermall.core.service.InvoiceService;
import io.ledgermall.core.internal.NotificationTemplateRenderer;
import io.ledgermall.core.model.NotificationTemplate;
import io.ledgermall.core.service.NotificationService;
import io.ledgermall.core.service.NotificationTemplateService;
import io.ledgermall.core.spi.NotificationChannelSender;
import io.ledgermall.core.spi.NotificationChannelSender.NotificationDispatchCommand;
import io.ledgermall.core.spi.NotificationDeliveryException;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Unified outbox consumer that translates core mall domain events into multi-channel notifications
 * via {@link NotificationChannelSender} SPIs.
 */
public final class MallNotificationOutboxHandler implements OutboxHandler {

    public static final String TOPIC_MERCHANT_APPROVED = "mall.merchant.approved";
    public static final String TOPIC_MERCHANT_REJECTED = "mall.merchant.rejected";
    public static final String TOPIC_WITHDRAWAL_PAID = "mall.merchant.withdrawal_paid";
    public static final String TOPIC_WITHDRAWAL_FAILED = "mall.merchant.withdrawal_failed";
    public static final String TOPIC_OPS_RECONCILE_ALERT = "mall.ops.reconcile_alert";

    public static final List<String> SUPPORTED_TOPICS = List.of(
            DefaultOrderService.TOPIC_ORDER_PAID,
            DefaultOrderService.TOPIC_ORDER_COMPLETED,
            DefaultShipmentService.TOPIC_ORDER_SHIPPED,
            AfterSaleService.TOPIC_AFTER_SALE_DECIDED,
            DefaultAfterSaleService.TOPIC_AFTER_SALE_REFUNDED,
            TOPIC_MERCHANT_APPROVED,
            TOPIC_MERCHANT_REJECTED,
            TOPIC_WITHDRAWAL_PAID,
            TOPIC_WITHDRAWAL_FAILED,
            TOPIC_OPS_RECONCILE_ALERT,
            InvoiceService.TOPIC_INVOICE_RED_FLUSH_REQUIRED,
            GroupBuyService.TOPIC_GROUP_BUY_SUCCESS
    );

    private static final Logger LOG = LoggerFactory.getLogger(MallNotificationOutboxHandler.class);

    private final Pool pool;
    private final List<NotificationChannelSender> channelSenders;
    private final NotificationTemplateService templateService;

    public MallNotificationOutboxHandler(Pool pool, List<NotificationChannelSender> channelSenders) {
        this(pool, channelSenders, null);
    }

    public MallNotificationOutboxHandler(
            Pool pool,
            List<NotificationChannelSender> channelSenders,
            NotificationTemplateService templateService) {
        this.pool = Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(channelSenders, "channelSenders");
        if (channelSenders.isEmpty()) {
            throw new IllegalArgumentException("At least one NotificationChannelSender is required");
        }
        this.channelSenders = List.copyOf(channelSenders);
        this.templateService = templateService;
    }

    @Override
    public Future<Void> handle(OutboxEvent event) {
        if (event == null || event.topic() == null) {
            return Future.succeededFuture();
        }
        JsonObject payload = event.payload() == null ? new JsonObject() : event.payload();
        String tenantId = nonBlankOrDefault(payload.getString("tenantId"), "default");

        return switch (event.topic()) {
            case DefaultOrderService.TOPIC_ORDER_PAID -> handleOrderPaid(tenantId, payload);
            case DefaultOrderService.TOPIC_ORDER_COMPLETED -> handleOrderCompleted(tenantId, payload);
            case DefaultShipmentService.TOPIC_ORDER_SHIPPED -> handleOrderShipped(tenantId, payload);
            case AfterSaleService.TOPIC_AFTER_SALE_DECIDED -> handleAfterSaleDecided(tenantId, payload);
            case DefaultAfterSaleService.TOPIC_AFTER_SALE_REFUNDED -> handleAfterSaleRefunded(tenantId, payload);
            case TOPIC_MERCHANT_APPROVED -> handleMerchantApproved(tenantId, payload);
            case TOPIC_MERCHANT_REJECTED -> handleMerchantRejected(tenantId, payload);
            case TOPIC_WITHDRAWAL_PAID -> handleWithdrawalPaid(tenantId, payload);
            case TOPIC_WITHDRAWAL_FAILED -> handleWithdrawalFailed(tenantId, payload);
            case TOPIC_OPS_RECONCILE_ALERT -> handleReconcileAlert(tenantId, payload);
            case InvoiceService.TOPIC_INVOICE_RED_FLUSH_REQUIRED -> handleInvoiceRedFlushRequired(tenantId, payload);
            case GroupBuyService.TOPIC_GROUP_BUY_SUCCESS -> handleGroupBuySuccess(tenantId, payload);
            default -> Future.succeededFuture();
        };
    }

    private Future<Void> handleOrderPaid(String tenantId, JsonObject payload) {
        String payOrderNo = payload.getString("payOrderNo");
        if (isBlank(payOrderNo)) {
            return Future.succeededFuture();
        }
        long payAmountCents = payload.getLong("payAmountCents", 0L);
        String payChannel = nonBlankOrDefault(payload.getString("payChannel"), "ONLINE");

        return pool.preparedQuery("""
                        SELECT order_no, member_id, merchant_id, payable_amount_cents
                        FROM mall_order
                        WHERE tenant_id = ? AND pay_order_no = ?
                        ORDER BY id ASC
                        """)
                .execute(Tuple.of(tenantId, payOrderNo))
                .compose(rs -> {
                    Long buyerId = null;
                    List<NotificationDispatchCommand> commands = new ArrayList<>();
                    for (Row row : rs) {
                        if (buyerId == null) {
                            buyerId = row.getLong("member_id");
                        }
                        String orderNo = row.getString("order_no");
                        Long merchantId = row.getLong("merchant_id");
                        long subAmount = row.getLong("payable_amount_cents");
                        if (merchantId != null && merchantId > 0L && orderNo != null) {
                            commands.add(new NotificationDispatchCommand(
                                    tenantId,
                                    NotificationService.REALM_MERCHANT,
                                    merchantId,
                                    "ORDER_PAID",
                                    orderNo,
                                    "新订单支付成功待发货",
                                    "订单 " + orderNo + " 已支付 ¥" + formatYuan(subAmount) + "，请及时安排发货。",
                                    new JsonObject()
                                            .put("orderNo", orderNo)
                                            .put("payOrderNo", payOrderNo)
                                            .put("payAmountCents", subAmount),
                                    "ORDER_PAID:" + orderNo + ":merchant:" + merchantId));
                        }
                    }
                    if (buyerId != null && buyerId > 0L) {
                        commands.add(0, new NotificationDispatchCommand(
                                tenantId,
                                NotificationService.REALM_MALL,
                                buyerId,
                                "ORDER_PAID",
                                payOrderNo,
                                "订单支付成功",
                                "您的支付单 " + payOrderNo + "（" + payChannel + "）已成功支付 ¥"
                                        + formatYuan(payAmountCents) + "，商家将尽快为您发货。",
                                new JsonObject()
                                        .put("payOrderNo", payOrderNo)
                                        .put("payChannel", payChannel)
                                        .put("payAmountCents", payAmountCents),
                                "ORDER_PAID:" + payOrderNo + ":mall:" + buyerId));
                    }
                    return dispatchAll(commands);
                });
    }

    private Future<Void> handleOrderCompleted(String tenantId, JsonObject payload) {
        String orderNo = payload.getString("orderNo");
        if (isBlank(orderNo)) {
            return Future.succeededFuture();
        }
        return pool.preparedQuery("""
                        SELECT member_id, fulfillment_type, pickup_store_name
                        FROM mall_order
                        WHERE tenant_id = ? AND order_no = ?
                        """)
                .execute(Tuple.of(tenantId, orderNo))
                .compose(rs -> {
                    if (!rs.iterator().hasNext()) {
                        return Future.succeededFuture();
                    }
                    Row row = rs.iterator().next();
                    long memberId = row.getLong("member_id");
                    if (memberId <= 0L || !"PICKUP".equals(row.getString("fulfillment_type"))) {
                        return Future.succeededFuture();
                    }
                    String storeName = nonBlankOrDefault(row.getString("pickup_store_name"), "自提门店");
                    return dispatchAll(List.of(new NotificationDispatchCommand(
                            tenantId,
                            NotificationService.REALM_MALL,
                            memberId,
                            "PICKUP_VERIFIED",
                            orderNo,
                            "自提核销完成通知",
                            "您的自提订单 " + orderNo + " 已在门店【" + storeName + "】完成核销，感谢惠顾。",
                            new JsonObject().put("orderNo", orderNo).put("storeName", storeName),
                            "PICKUP_VERIFIED:" + orderNo + ":mall:" + memberId)));
                });
    }

    private Future<Void> handleOrderShipped(String tenantId, JsonObject payload) {
        String orderNo = payload.getString("orderNo");
        String shipmentNo = payload.getString("shipmentNo");
        if (isBlank(orderNo) || isBlank(shipmentNo)) {
            return Future.succeededFuture();
        }
        Long memberIdFromPayload = payload.getLong("memberId");
        Future<Long> memberIdFuture = (memberIdFromPayload != null && memberIdFromPayload > 0L)
                ? Future.succeededFuture(memberIdFromPayload)
                : pool.preparedQuery("SELECT member_id FROM mall_order WHERE tenant_id = ? AND order_no = ? LIMIT 1")
                        .execute(Tuple.of(tenantId, orderNo))
                        .map(rs -> rs.iterator().hasNext() ? rs.iterator().next().getLong("member_id") : null);

        return memberIdFuture.compose(memberId -> {
            if (memberId == null || memberId <= 0L) {
                return Future.succeededFuture();
            }
            return dispatchAll(List.of(new NotificationDispatchCommand(
                    tenantId,
                    NotificationService.REALM_MALL,
                    memberId,
                    "ORDER_SHIPPED",
                    orderNo,
                    "订单已发货",
                    "您的订单 " + orderNo + " 已发出（发货单号：" + shipmentNo + "），请注意查收。",
                    new JsonObject()
                            .put("orderNo", orderNo)
                            .put("shipmentNo", shipmentNo)
                            .put("orderStatus", nonBlankOrDefault(payload.getString("orderStatus"), "SHIPPED")),
                    "ORDER_SHIPPED:" + shipmentNo + ":mall:" + memberId)));
        });
    }

    private Future<Void> handleAfterSaleDecided(String tenantId, JsonObject payload) {
        String afterSaleNo = payload.getString("afterSaleNo");
        String orderNo = payload.getString("orderNo");
        String decision = nonBlankOrDefault(payload.getString("decision"), "APPROVE");
        String source = nonBlankOrDefault(payload.getString("source"), "MERCHANT");
        String nextStatus = nonBlankOrDefault(payload.getString("nextStatus"), "UNKNOWN");
        String remark = payload.getString("remark");
        Long memberId = payload.getLong("memberId");
        Long merchantId = payload.getLong("merchantId");
        if (isBlank(afterSaleNo)) {
            return Future.succeededFuture();
        }

        List<NotificationDispatchCommand> commands = new ArrayList<>();
        boolean approved = "APPROVE".equalsIgnoreCase(decision);
        String sourceLabel = "PLATFORM".equalsIgnoreCase(source) ? "平台仲裁" : "商家审核";
        String decisionLabel = approved ? "已通过" : "已拒绝";
        String remarkSuffix = isBlank(remark) ? "" : "，说明：" + remark;

        if (memberId != null && memberId > 0L) {
            commands.add(new NotificationDispatchCommand(
                    tenantId,
                    NotificationService.REALM_MALL,
                    memberId,
                    "AFTER_SALE_DECIDED",
                    afterSaleNo,
                    "售后" + sourceLabel + decisionLabel,
                    "您的售后单 " + afterSaleNo + "（订单 " + nonBlankOrDefault(orderNo, "-") + "）"
                            + sourceLabel + decisionLabel + remarkSuffix + "。",
                    new JsonObject()
                            .put("afterSaleNo", afterSaleNo)
                            .put("orderNo", orderNo)
                            .put("source", source)
                            .put("decision", decision)
                            .put("nextStatus", nextStatus),
                    "AFTER_SALE_DECIDED:" + afterSaleNo + ":" + nextStatus + ":mall:" + memberId));
        }

        if ("PLATFORM".equalsIgnoreCase(source) && merchantId != null && merchantId > 0L) {
            commands.add(new NotificationDispatchCommand(
                    tenantId,
                    NotificationService.REALM_MERCHANT,
                    merchantId,
                    "AFTER_SALE_ARBITRATED",
                    afterSaleNo,
                    "售后平台仲裁结果通知",
                    "售后单 " + afterSaleNo + "（订单 " + nonBlankOrDefault(orderNo, "-") + "）平台仲裁"
                            + decisionLabel + remarkSuffix + "。",
                    new JsonObject()
                            .put("afterSaleNo", afterSaleNo)
                            .put("orderNo", orderNo)
                            .put("decision", decision)
                            .put("nextStatus", nextStatus),
                    "AFTER_SALE_ARBITRATED:" + afterSaleNo + ":" + nextStatus + ":merchant:" + merchantId));
        }

        return dispatchAll(commands);
    }

    private Future<Void> handleAfterSaleRefunded(String tenantId, JsonObject payload) {
        String afterSaleNo = payload.getString("afterSaleNo");
        String orderNo = payload.getString("orderNo");
        if (isBlank(afterSaleNo)) {
            return Future.succeededFuture();
        }
        long refundBuyerCents = payload.getLong("refundBuyerCents", 0L);

        return pool.preparedQuery("""
                        SELECT member_id, merchant_id
                        FROM mall_after_sale
                        WHERE tenant_id = ? AND after_sale_no = ?
                        LIMIT 1
                        """)
                .execute(Tuple.of(tenantId, afterSaleNo))
                .compose(rs -> {
                    if (!rs.iterator().hasNext()) {
                        return Future.succeededFuture();
                    }
                    Row row = rs.iterator().next();
                    Long memberId = row.getLong("member_id");
                    Long merchantId = row.getLong("merchant_id");
                    List<NotificationDispatchCommand> commands = new ArrayList<>();
                    if (memberId != null && memberId > 0L) {
                        commands.add(new NotificationDispatchCommand(
                                tenantId,
                                NotificationService.REALM_MALL,
                                memberId,
                                "AFTER_SALE_REFUNDED",
                                afterSaleNo,
                                "退款已完成",
                                "您的售后单 " + afterSaleNo + " 已完成退款 ¥" + formatYuan(refundBuyerCents)
                                        + "，请注意查收。",
                                new JsonObject()
                                        .put("afterSaleNo", afterSaleNo)
                                        .put("orderNo", orderNo)
                                        .put("refundBuyerCents", refundBuyerCents),
                                "AFTER_SALE_REFUNDED:" + afterSaleNo + ":mall:" + memberId));
                    }
                    if (merchantId != null && merchantId > 0L) {
                        commands.add(new NotificationDispatchCommand(
                                tenantId,
                                NotificationService.REALM_MERCHANT,
                                merchantId,
                                "AFTER_SALE_REFUNDED",
                                afterSaleNo,
                                "售后退款已完成",
                                "售后单 " + afterSaleNo + "（订单 " + nonBlankOrDefault(orderNo, "-")
                                        + "）已完成买家退款 ¥" + formatYuan(refundBuyerCents) + "。",
                                new JsonObject()
                                        .put("afterSaleNo", afterSaleNo)
                                        .put("orderNo", orderNo)
                                        .put("refundBuyerCents", refundBuyerCents),
                                "AFTER_SALE_REFUNDED:" + afterSaleNo + ":merchant:" + merchantId));
                    }
                    return dispatchAll(commands);
                });
    }

    private Future<Void> handleMerchantApproved(String tenantId, JsonObject payload) {
        Long merchantId = payload.getLong("merchantId");
        String applicationNo = nonBlankOrDefault(payload.getString("applicationNo"), "APP");
        String merchantCode = nonBlankOrDefault(payload.getString("merchantCode"), "");
        if (merchantId == null || merchantId <= 0L) {
            return Future.succeededFuture();
        }
        return dispatchAll(List.of(new NotificationDispatchCommand(
                tenantId,
                NotificationService.REALM_MERCHANT,
                merchantId,
                "MERCHANT_ONBOARDING_APPROVED",
                applicationNo,
                "商户入驻审核通过",
                "您的入驻申请 " + applicationNo + "（商户编码：" + merchantCode + "）已审核通过，欢迎入驻平台！",
                payload,
                "MERCHANT_APPROVED:" + merchantId)));
    }

    private Future<Void> handleMerchantRejected(String tenantId, JsonObject payload) {
        String applicationNo = payload.getString("applicationNo");
        if (isBlank(applicationNo)) {
            return Future.succeededFuture();
        }
        String merchantName = nonBlankOrDefault(payload.getString("merchantName"), applicationNo);
        return listActiveAdminIds().compose(adminIds -> {
            List<NotificationDispatchCommand> commands = new ArrayList<>(adminIds.size());
            for (Long adminId : adminIds) {
                commands.add(new NotificationDispatchCommand(
                        tenantId,
                        NotificationService.REALM_ADMIN,
                        adminId,
                        "MERCHANT_ONBOARDING_REJECTED",
                        applicationNo,
                        "商户入驻申请已驳回",
                        "商户入驻申请 " + applicationNo + "（" + merchantName + "）已被驳回。",
                        payload,
                        "MERCHANT_REJECTED:" + applicationNo + ":admin:" + adminId));
            }
            return dispatchAll(commands);
        });
    }

    private Future<Void> handleWithdrawalPaid(String tenantId, JsonObject payload) {
        String withdrawalNo = payload.getString("withdrawalNo");
        Long merchantId = payload.getLong("merchantId");
        long amountCents = payload.getLong("amountCents", 0L);
        if (isBlank(withdrawalNo) || merchantId == null || merchantId <= 0L) {
            return Future.succeededFuture();
        }
        return dispatchAll(List.of(new NotificationDispatchCommand(
                tenantId,
                NotificationService.REALM_MERCHANT,
                merchantId,
                "WITHDRAWAL_PAID",
                withdrawalNo,
                "提现打款成功",
                "您的提现单 " + withdrawalNo + "（金额 ¥" + formatYuan(amountCents) + "）已打款成功。",
                payload,
                "WITHDRAWAL_PAID:" + withdrawalNo + ":merchant:" + merchantId)));
    }

    private Future<Void> handleWithdrawalFailed(String tenantId, JsonObject payload) {
        String withdrawalNo = payload.getString("withdrawalNo");
        Long merchantId = payload.getLong("merchantId");
        long amountCents = payload.getLong("amountCents", 0L);
        String status = nonBlankOrDefault(payload.getString("status"), "FAILED");
        String reason = payload.getString("reason");
        if (isBlank(withdrawalNo) || merchantId == null || merchantId <= 0L) {
            return Future.succeededFuture();
        }
        String reasonSuffix = isBlank(reason) ? "" : "，原因：" + reason;
        return dispatchAll(List.of(new NotificationDispatchCommand(
                tenantId,
                NotificationService.REALM_MERCHANT,
                merchantId,
                "WITHDRAWAL_FAILED",
                withdrawalNo,
                "提现打款失败/驳回",
                "您的提现单 " + withdrawalNo + "（金额 ¥" + formatYuan(amountCents) + "）状态变更为 "
                        + status + reasonSuffix + "。",
                payload,
                "WITHDRAWAL_FAILED:" + withdrawalNo + ":" + status + ":merchant:" + merchantId)));
    }

    private Future<Void> handleInvoiceRedFlushRequired(String tenantId, JsonObject payload) {
        String invoiceNo = payload.getString("invoiceNo");
        String orderNo = payload.getString("orderNo");
        Long merchantId = payload.getLong("merchantId");
        long amountCents = payload.getLong("amountCents", 0L);
        if (isBlank(invoiceNo) || isBlank(orderNo)) {
            return Future.succeededFuture();
        }
        String title = "电子发票待红冲提醒";
        String content = "订单 " + orderNo + " 已发生全额退款，原已开具电子发票 " + invoiceNo
                + "（金额 ¥" + formatYuan(amountCents) + "）已标记为待红冲，请及时处理红冲！";
        if (merchantId != null && merchantId > 1L) {
            return dispatchAll(List.of(new NotificationDispatchCommand(
                    tenantId,
                    NotificationService.REALM_MERCHANT,
                    merchantId,
                    "INVOICE_RED_FLUSH_REQUIRED",
                    invoiceNo,
                    title,
                    content,
                    payload,
                    "INVOICE_RED_FLUSH_REQUIRED:" + invoiceNo + ":merchant:" + merchantId)));
        }
        return listActiveAdminIds().compose(adminIds -> {
            List<NotificationDispatchCommand> commands = new ArrayList<>(adminIds.size());
            for (Long adminId : adminIds) {
                commands.add(new NotificationDispatchCommand(
                        tenantId,
                        NotificationService.REALM_ADMIN,
                        adminId,
                        "INVOICE_RED_FLUSH_REQUIRED",
                        invoiceNo,
                        title,
                        content,
                        payload,
                        "INVOICE_RED_FLUSH_REQUIRED:" + invoiceNo + ":admin:" + adminId));
            }
            return dispatchAll(commands);
        });
    }

    private Future<Void> handleGroupBuySuccess(String tenantId, JsonObject payload) {
        String groupNo = payload.getString("groupNo");
        if (isBlank(groupNo)) {
            return Future.succeededFuture();
        }
        return pool.preparedQuery("""
                        SELECT g.activity_id, g.item_id, a.title AS activity_title,
                               p.title AS spu_title, k.sku_name
                        FROM mall_group_buy_group g
                        JOIN mall_group_buy_activity a ON a.tenant_id = g.tenant_id AND a.id = g.activity_id
                        JOIN mall_group_buy_item it ON it.tenant_id = g.tenant_id AND it.id = g.item_id
                        JOIN mall_spu p ON p.tenant_id = it.tenant_id AND p.id = it.spu_id
                        JOIN mall_sku k ON k.tenant_id = it.tenant_id AND k.id = it.sku_id
                        WHERE g.tenant_id = ? AND g.group_no = ?
                        LIMIT 1
                        """)
                .execute(Tuple.of(tenantId, groupNo))
                .compose(rs -> {
                    if (!rs.iterator().hasNext()) {
                        return Future.succeededFuture();
                    }
                    Row info = rs.iterator().next();
                    String activityId = Long.toUnsignedString(info.getLong("activity_id"));
                    String itemId = Long.toUnsignedString(info.getLong("item_id"));
                    String activityTitle = nonBlankOrDefault(info.getString("activity_title"), "拼团活动");
                    String spuTitle = nonBlankOrDefault(info.getString("spu_title"), "拼团商品");
                    String skuName = nonBlankOrDefault(info.getString("sku_name"), "默认规格");
                    return pool.preparedQuery("""
                                    SELECT member_id
                                    FROM mall_group_buy_participant
                                    WHERE tenant_id = ? AND group_no = ?
                                      AND status IN ('PAID', 'SUCCESS')
                                    ORDER BY id ASC
                                    """)
                            .execute(Tuple.of(tenantId, groupNo))
                            .compose(memberRs -> {
                                List<NotificationDispatchCommand> commands = new ArrayList<>();
                                for (Row memberRow : memberRs) {
                                    long memberId = memberRow.getLong("member_id");
                                    if (memberId <= 0L) {
                                        continue;
                                    }
                                    JsonObject vars = new JsonObject()
                                            .put("groupNo", groupNo)
                                            .put("activityId", activityId)
                                            .put("activityTitle", activityTitle)
                                            .put("itemId", itemId)
                                            .put("spuTitle", spuTitle)
                                            .put("skuName", skuName);
                                    commands.add(new NotificationDispatchCommand(
                                            tenantId,
                                            NotificationService.REALM_MALL,
                                            memberId,
                                            "GROUP_BUY_SUCCESS",
                                            groupNo,
                                            "拼团成团通知",
                                            "您参与的拼团活动【" + activityTitle + "】已成团（团号 " + groupNo
                                                    + "），商品 " + spuTitle + " / " + skuName
                                                    + " 将尽快为您安排发货。",
                                            vars,
                                            "GROUP_BUY_SUCCESS:" + groupNo + ":mall:" + memberId));
                                }
                                return dispatchAll(commands);
                            });
                });
    }

    private Future<Void> handleReconcileAlert(String tenantId, JsonObject payload) {
        String runNo = payload.getString("runNo");
        if (isBlank(runNo)) {
            return Future.succeededFuture();
        }
        String ledgerCode = nonBlankOrDefault(payload.getString("ledgerCode"), "mall-default");
        long discrepancyCount = payload.getLong("discrepancyCount", 0L);
        return listActiveAdminIds().compose(adminIds -> {
            List<NotificationDispatchCommand> commands = new ArrayList<>(adminIds.size());
            for (Long adminId : adminIds) {
                commands.add(new NotificationDispatchCommand(
                        tenantId,
                        NotificationService.REALM_ADMIN,
                        adminId,
                        "LEDGER_RECONCILE_ALERT",
                        runNo,
                        "账本对账差异告警",
                        "对账批次 " + runNo + "（账本 " + ledgerCode + "）发现 " + discrepancyCount
                                + " 项差异，请及时核查！",
                        payload,
                        "RECONCILE_ALERT:" + runNo + ":admin:" + adminId));
            }
            return dispatchAll(commands);
        });
    }

    private Future<List<Long>> listActiveAdminIds() {
        return pool.preparedQuery("""
                        SELECT DISTINCT u.id
                        FROM sys_user u
                        LEFT JOIN sys_user_role ur ON ur.user_id = u.id
                        LEFT JOIN sys_role_menu rm ON rm.role_id = ur.role_id
                        LEFT JOIN sys_menu m ON m.id = rm.menu_id
                        WHERE u.enabled = TRUE
                          AND u.deleted_at IS NULL
                          AND (u.is_super_admin = TRUE OR m.permission = 'mall:notification:read')
                        ORDER BY u.id ASC
                        """)
                .execute()
                .map(rs -> {
                    List<Long> ids = new ArrayList<>(rs.size());
                    for (Row row : rs) {
                        ids.add(row.getLong("id"));
                    }
                    return ids;
                });
    }

    private Future<Void> dispatchAll(List<NotificationDispatchCommand> commands) {
        if (commands.isEmpty()) {
            return Future.succeededFuture();
        }
        Future<Void> chain = Future.succeededFuture();
        for (NotificationDispatchCommand command : commands) {
            chain = chain.compose(ignored -> dispatchCommandAcrossChannels(command));
        }
        return chain;
    }

    private Future<Void> dispatchCommandAcrossChannels(NotificationDispatchCommand command) {
        List<Future<?>> futures = new ArrayList<>(channelSenders.size());
        for (NotificationChannelSender sender : channelSenders) {
            futures.add(dispatchToSingleChannel(sender, command));
        }
        return Future.join(futures).mapEmpty();
    }

    private Future<Void> dispatchToSingleChannel(
            NotificationChannelSender sender, NotificationDispatchCommand command) {
        String channel = sender.channelCode();
        boolean isInApp = NotificationTemplateService.CHANNEL_IN_APP.equals(channel);
        if (templateService == null) {
            return isInApp ? sender.send(command) : Future.succeededFuture();
        }
        return templateService.findTemplate(command.tenantId(), command.eventType(), channel)
                .recover(err -> {
                    LOG.warn("Failed to lookup notification template eventType={} channel={}",
                            command.eventType(), channel, err);
                    return Future.succeededFuture(Optional.<NotificationTemplate>empty());
                })
                .compose(optTemplate -> {
                    if (optTemplate.isPresent()) {
                        NotificationTemplate tpl = optTemplate.get();
                        if (!tpl.enabled()) {
                            return Future.succeededFuture();
                        }
                        NotificationDispatchCommand rendered = applyTemplate(command, tpl);
                        if (isInApp) {
                            return sender.send(rendered);
                        }
                        return sendExternalWithAudit(sender, rendered);
                    }
                    // Backward compatibility: IN_APP still dispatches with default title/content when no template row exists
                    if (isInApp) {
                        return sender.send(command);
                    }
                    return Future.succeededFuture();
                });
    }

    private Future<Void> sendExternalWithAudit(
            NotificationChannelSender sender, NotificationDispatchCommand command) {
        long startNs = System.nanoTime();
        Future<String> targetHintFuture = resolveTargetHint(sender, command);
        return targetHintFuture.recover(err -> Future.succeededFuture(null))
                .compose(targetHint -> sender.send(command)
                        .compose(ignored -> {
                            int latencyMs = elapsedMs(startNs);
                            return templateService.recordDeliverySuccess(
                                            command.tenantId(),
                                            command.eventType(),
                                            sender.channelCode(),
                                            command.recipientRealm(),
                                            command.recipientId(),
                                            targetHint,
                                            command.bizNo(),
                                            command.idempotencyKey(),
                                            command.title(),
                                            command.content(),
                                            command.payloadJson(),
                                            sender.provider(),
                                            latencyMs)
                                    .<Void>mapEmpty();
                        })
                        .recover(err -> {
                            int latencyMs = elapsedMs(startNs);
                            String errorCode = (err instanceof NotificationDeliveryException nde)
                                    ? nde.errorCode()
                                    : "DELIVERY_FAILED";
                            boolean retryable = !(err instanceof NotificationDeliveryException nde) || nde.retryable();
                            String errorMsg = err.getMessage() == null ? err.getClass().getSimpleName() : err.getMessage();
                            LOG.warn("External notification delivery failed channel={} eventType={} bizNo={} code={}",
                                    sender.channelCode(), command.eventType(), command.bizNo(), errorCode, err);
                            return templateService.recordDeliveryFailure(
                                            command.tenantId(),
                                            command.eventType(),
                                            sender.channelCode(),
                                            command.recipientRealm(),
                                            command.recipientId(),
                                            targetHint,
                                            command.bizNo(),
                                            command.idempotencyKey(),
                                            command.title(),
                                            command.content(),
                                            command.payloadJson(),
                                            sender.provider(),
                                            latencyMs,
                                            errorCode,
                                            errorMsg,
                                            retryable)
                                    .<Void>mapEmpty()
                                    .recover(logErr -> {
                                        LOG.error("Failed to record notification delivery failure", logErr);
                                        return Future.<Void>succeededFuture();
                                    });
                        }));
    }

    static NotificationDispatchCommand applyTemplate(
            NotificationDispatchCommand command, NotificationTemplate tpl) {
        String renderedTitle = NotificationTemplateRenderer.render(tpl.titleTemplate(), command, Map.of());
        String renderedContent = NotificationTemplateRenderer.render(tpl.contentTemplate(), command, Map.of());
        JsonObject payload = command.payloadJson() == null ? new JsonObject() : command.payloadJson().copy();
        if (tpl.smsTemplateCode() != null) {
            payload.put("_smsTemplateCode", tpl.smsTemplateCode());
        }
        if (tpl.signName() != null) {
            payload.put("_signName", tpl.signName());
        }
        if (tpl.webhookTarget() != null) {
            payload.put("_webhookTarget", tpl.webhookTarget());
        }
        return new NotificationDispatchCommand(
                command.tenantId(),
                command.recipientRealm(),
                command.recipientId(),
                command.eventType(),
                command.bizNo(),
                renderedTitle.isBlank() ? command.title() : renderedTitle,
                renderedContent.isBlank() ? command.content() : renderedContent,
                payload,
                command.idempotencyKey());
    }

    static Future<String> resolveTargetHint(
            NotificationChannelSender sender, NotificationDispatchCommand command) {
        if (sender instanceof SmsNotificationSender sms) {
            return sms.resolveTargetHint(command);
        }
        if (sender instanceof EmailNotificationSender email) {
            return Future.succeededFuture(email.resolveTargetHint(command));
        }
        if (sender instanceof WebhookNotificationSender webhook) {
            return Future.succeededFuture(webhook.resolveTargetHint(command));
        }
        return Future.succeededFuture(null);
    }

    private static int elapsedMs(long startNs) {
        long ms = (System.nanoTime() - startNs) / 1_000_000L;
        return (int) Math.max(0L, Math.min(ms, Integer.MAX_VALUE));
    }

    private static String formatYuan(long cents) {
        return BigDecimal.valueOf(cents)
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)
                .toPlainString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String nonBlankOrDefault(String value, String fallback) {
        return isBlank(value) ? fallback : value.trim();
    }
}
