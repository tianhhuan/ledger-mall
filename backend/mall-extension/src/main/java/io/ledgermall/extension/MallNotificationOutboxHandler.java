package io.ledgermall.extension;

import io.adminplatform.api.OutboxEvent;
import io.adminplatform.api.OutboxHandler;
import io.ledgermall.core.internal.DefaultAfterSaleService;
import io.ledgermall.core.internal.DefaultOrderService;
import io.ledgermall.core.internal.DefaultShipmentService;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.NotificationService;
import io.ledgermall.core.spi.NotificationChannelSender;
import io.ledgermall.core.spi.NotificationChannelSender.NotificationDispatchCommand;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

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
            DefaultShipmentService.TOPIC_ORDER_SHIPPED,
            AfterSaleService.TOPIC_AFTER_SALE_DECIDED,
            DefaultAfterSaleService.TOPIC_AFTER_SALE_REFUNDED,
            TOPIC_MERCHANT_APPROVED,
            TOPIC_MERCHANT_REJECTED,
            TOPIC_WITHDRAWAL_PAID,
            TOPIC_WITHDRAWAL_FAILED,
            TOPIC_OPS_RECONCILE_ALERT
    );

    private final Pool pool;
    private final List<NotificationChannelSender> channelSenders;

    public MallNotificationOutboxHandler(Pool pool, List<NotificationChannelSender> channelSenders) {
        this.pool = Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(channelSenders, "channelSenders");
        if (channelSenders.isEmpty()) {
            throw new IllegalArgumentException("At least one NotificationChannelSender is required");
        }
        this.channelSenders = List.copyOf(channelSenders);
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
            case DefaultShipmentService.TOPIC_ORDER_SHIPPED -> handleOrderShipped(tenantId, payload);
            case AfterSaleService.TOPIC_AFTER_SALE_DECIDED -> handleAfterSaleDecided(tenantId, payload);
            case DefaultAfterSaleService.TOPIC_AFTER_SALE_REFUNDED -> handleAfterSaleRefunded(tenantId, payload);
            case TOPIC_MERCHANT_APPROVED -> handleMerchantApproved(tenantId, payload);
            case TOPIC_MERCHANT_REJECTED -> handleMerchantRejected(tenantId, payload);
            case TOPIC_WITHDRAWAL_PAID -> handleWithdrawalPaid(tenantId, payload);
            case TOPIC_WITHDRAWAL_FAILED -> handleWithdrawalFailed(tenantId, payload);
            case TOPIC_OPS_RECONCILE_ALERT -> handleReconcileAlert(tenantId, payload);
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
            for (NotificationChannelSender sender : channelSenders) {
                chain = chain.compose(ignored -> sender.send(command));
            }
        }
        return chain;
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
