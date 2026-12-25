package io.ledgermall.core.internal;

import io.ledgermall.core.command.ConfirmInventoryCommand;
import io.ledgermall.core.command.ReleaseInventoryCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.model.PayOrderStatus;
import io.ledgermall.core.model.PaymentCallbackResult;
import io.ledgermall.core.model.TimeoutCloseResult;
import io.ledgermall.core.service.GroupBuyService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallMetricsPort;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.PaymentGateway;
import io.ledgermall.core.spi.PaymentGateway.CallbackPaymentStatus;
import io.ledgermall.core.spi.PaymentGateway.RawPaymentCallback;
import io.ledgermall.core.spi.PaymentGateway.VerifiedPaymentCallback;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
import io.ledgermall.core.spi.PointsDeductionPort;
import io.ledgermall.core.spi.SeckillLuaPort;
import io.ledgermall.core.spi.SettlementStrategy;
import io.ledgermall.core.spi.SettlementStrategy.SettlementEventType;
import io.ledgermall.core.spi.SettlementStrategy.SettlementPlan;
import io.ledgermall.core.spi.SettlementStrategy.SettlementRequest;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.ledgermall.core.internal.MallSql.checked;
import static io.ledgermall.core.internal.MallSql.duplicateConstraint;
import static io.ledgermall.core.internal.MallSql.require;
import static io.ledgermall.core.internal.MallSql.requireNonBlank;
import static io.ledgermall.core.internal.OrderSupport.collectAccountSpecs;

/**
 * Package-private coordinator for payment callback verification/capture, balance payment confirmation,
 * buyer cancellation, timeout close, and expired unpaid order compensation queries.
 */
final class OrderPaymentCoordinator {

    private static final Logger LOG = LoggerFactory.getLogger(OrderPaymentCoordinator.class);

    private final Pool pool;
    private final InventoryService inventoryService;
    private final SettlementStrategy settlementStrategy;
    private final PaymentGatewayRegistry paymentGatewayRegistry;
    private final MallLedgerPort ledgerPort;
    private final MallOutboxPort outboxPort;
    private final PointsDeductionPort pointsDeductionPort;
    private final SeckillLuaPort seckillLuaPort;
    private final MallMetricsPort metricsPort;
    private final OrderRepository repository;
    private final SeckillRepository seckillRepository;
    private final GroupBuyRepository groupBuyRepository;
    private final OrderSupport support;

    OrderPaymentCoordinator(Pool pool,
                            InventoryService inventoryService,
                            SettlementStrategy settlementStrategy,
                            PaymentGatewayRegistry paymentGatewayRegistry,
                            MallLedgerPort ledgerPort,
                            MallOutboxPort outboxPort,
                            PointsDeductionPort pointsDeductionPort,
                            SeckillLuaPort seckillLuaPort,
                            MallMetricsPort metricsPort,
                            OrderRepository repository,
                            SeckillRepository seckillRepository,
                            GroupBuyRepository groupBuyRepository,
                            OrderSupport support) {
        this.pool = pool;
        this.inventoryService = inventoryService;
        this.settlementStrategy = settlementStrategy;
        this.paymentGatewayRegistry = paymentGatewayRegistry;
        this.ledgerPort = ledgerPort;
        this.outboxPort = outboxPort;
        this.pointsDeductionPort = pointsDeductionPort;
        this.seckillLuaPort = seckillLuaPort;
        this.metricsPort = metricsPort;
        this.repository = repository;
        this.seckillRepository = seckillRepository;
        this.groupBuyRepository = groupBuyRepository;
        this.support = support;
    }

    Future<PaymentCallbackResult> handlePaymentCallback(MallScope scope, String channel,
                                                        RawPaymentCallback rawCallback) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(rawCallback != null, "rawCallback", "rawCallback is required");
            String channelCode = requireNonBlank(channel, "channel", 32);
            PaymentGateway gateway = paymentGatewayRegistry.require(channelCode);
            return gateway.verifyAndParseCallback(scope, rawCallback)
                    .compose(verified -> captureVerifiedPayment(scope, channelCode, verified))
                    .onFailure(err -> metricsPort.recordPaymentResult(false));
        });
    }

    Future<PaymentCallbackResult> captureVerifiedPayment(MallScope scope, String channel,
                                                         VerifiedPaymentCallback verified) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(verified != null, "verified", "verified callback is required");
            String channelCode = requireNonBlank(channel, "channel", 32);
            if (verified.status() != CallbackPaymentStatus.SUCCEEDED) {
                metricsPort.recordPaymentResult(false);
                return support.loadPayOrderAndOrders(scope.tenantId(), verified.payOrderNo())
                        .map(loaded -> new PaymentCallbackResult(loaded.payOrder(), loaded.orders(), false));
            }
            return capturePayment(scope, verified.payOrderNo(), channelCode,
                    verified.gatewayTradeNo(), verified.paidAmountCents(), null);
        });
    }

    Future<List<PayOrder>> listExpiredUnpaidExternalPayOrders(MallScope scope, int limit) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            int safeLimit = Math.max(1, Math.min(200, limit));
            return repository.listExpiredUnpaidExternalPayOrders(pool, scope.tenantId(), safeLimit);
        });
    }

    Future<Void> touchPayOrderLastQueried(MallScope scope, long payOrderId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            return repository.touchPayOrderLastQueried(pool, scope.tenantId(), payOrderId);
        });
    }

    Future<PaymentCallbackResult> confirmBalancePayment(MallScope scope, long memberId, String payOrderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedPayOrderNo = requireNonBlank(payOrderNo, "payOrderNo", 64);
            return support.loadPayOrderAndOrders(scope.tenantId(), normalizedPayOrderNo).compose(loaded -> {
                PayOrder payOrder = loaded.payOrder();
                if (payOrder.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo",
                            "PayOrder not found: " + normalizedPayOrderNo));
                }
                if (!DefaultOrderService.LEDGER_BALANCE_CHANNEL.equals(payOrder.payChannel())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_STATE_CONFLICT, "payChannel",
                            "PayOrder channel is not LEDGER_BALANCE: " + payOrder.payChannel()));
                }
                return capturePayment(scope, normalizedPayOrderNo, DefaultOrderService.LEDGER_BALANCE_CHANNEL,
                        null, payOrder.payAmountCents(), memberId);
            });
        });
    }

    Future<PayOrder> cancelPayOrder(MallScope scope, long memberId, String payOrderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedPayOrderNo = requireNonBlank(payOrderNo, "payOrderNo", 64);
            return closePayOrderInternal(scope, memberId, normalizedPayOrderNo, "BUYER_CANCELLED", false)
                    .compose(ignored -> repository.findPayOrderByNo(pool, scope.tenantId(), normalizedPayOrderNo));
        });
    }

    Future<TimeoutCloseResult> timeoutClosePayOrder(MallScope scope, String payOrderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedPayOrderNo = requireNonBlank(payOrderNo, "payOrderNo", 64);
            return repository.findPayOrderByNo(pool, scope.tenantId(), normalizedPayOrderNo).compose(payOrder -> {
                if (payOrder == null || payOrder.status() != PayOrderStatus.UNPAID) {
                    return closePayOrderInternal(scope, null, normalizedPayOrderNo, "PAYMENT_TIMEOUT", true);
                }
                if (DefaultOrderService.LEDGER_BALANCE_CHANNEL.equals(payOrder.payChannel())
                        || DefaultOrderService.DEFAULT_PAY_CHANNEL.equals(payOrder.payChannel())) {
                    return closePayOrderInternal(scope, null, normalizedPayOrderNo, "PAYMENT_TIMEOUT", true);
                }
                PaymentGateway gateway = paymentGatewayRegistry.find(payOrder.payChannel()).orElse(null);
                if (gateway == null || !gateway.isConfigured()) {
                    return closePayOrderInternal(scope, null, normalizedPayOrderNo, "PAYMENT_TIMEOUT", true);
                }
                // Paid-wins invariant: query upstream before closing expired external PayOrder
                return gateway.queryOrder(scope, new PaymentGateway.GatewayOrderQueryRequest(
                                payOrder.payOrderNo(), payOrder.gatewayTradeNo()))
                        .compose(queryRes -> {
                            if (queryRes.status() == CallbackPaymentStatus.SUCCEEDED) {
                                return capturePayment(scope, payOrder.payOrderNo(), payOrder.payChannel(),
                                                queryRes.gatewayTradeNo(), queryRes.paidAmountCents(), null)
                                        .map(ignored -> new TimeoutCloseResult(
                                                payOrder.payOrderNo(), false, PayOrderStatus.PAID));
                            }
                            return gateway.closeOrder(scope, new PaymentGateway.GatewayCloseRequest(
                                            payOrder.payOrderNo(), payOrder.gatewayTradeNo()))
                                    .recover(ignored -> Future.succeededFuture(new PaymentGateway.GatewayCloseResult(
                                            payOrder.payOrderNo(), false, "close_error")))
                                    .compose(closeRes -> {
                                        if (!closeRes.closed()) {
                                            return gateway.queryOrder(scope, new PaymentGateway.GatewayOrderQueryRequest(
                                                            payOrder.payOrderNo(), payOrder.gatewayTradeNo()))
                                                    .compose(recheck -> {
                                                        if (recheck.status() == CallbackPaymentStatus.SUCCEEDED) {
                                                            return capturePayment(scope, payOrder.payOrderNo(),
                                                                            payOrder.payChannel(),
                                                                            recheck.gatewayTradeNo(),
                                                                            recheck.paidAmountCents(), null)
                                                                    .map(ignored -> new TimeoutCloseResult(
                                                                            payOrder.payOrderNo(), false,
                                                                            PayOrderStatus.PAID));
                                                        }
                                                        return closePayOrderInternal(scope, null, normalizedPayOrderNo,
                                                                "PAYMENT_TIMEOUT", true);
                                                    });
                                        }
                                        return closePayOrderInternal(scope, null, normalizedPayOrderNo,
                                                "PAYMENT_TIMEOUT", true);
                                    });
                        })
                        .recover(cause -> {
                            LOG.warn("Upstream queryOrder failed during timeout close for {}; leaving UNPAID for compensator",
                                    normalizedPayOrderNo, cause);
                            return Future.succeededFuture(new TimeoutCloseResult(
                                    normalizedPayOrderNo, false, PayOrderStatus.UNPAID));
                        });
            });
        });
    }

    private Future<PaymentCallbackResult> capturePayment(MallScope scope, String payOrderNo, String channelCode,
                                                         String gatewayTradeNo, long paidAmountCents,
                                                         Long expectedMemberId) {
        // Phase A (outside transaction): load orders, validate state/amount, plan settlements, ensure accounts.
        return support.loadPayOrderAndOrders(scope.tenantId(), payOrderNo).compose(loaded -> {
            PayOrder payOrder = loaded.payOrder();
            if (expectedMemberId != null && payOrder.memberId() != expectedMemberId) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo", "PayOrder not found: " + payOrderNo));
            }
            if (payOrder.status() == PayOrderStatus.PAID) {
                if (gatewayTradeNo != null && payOrder.gatewayTradeNo() != null
                        && !gatewayTradeNo.equals(payOrder.gatewayTradeNo())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_STATE_CONFLICT, "gatewayTradeNo",
                            "PayOrder already paid with a different gatewayTradeNo"));
                }
                return Future.succeededFuture(new PaymentCallbackResult(payOrder, loaded.orders(), true));
            }
            if (payOrder.status() == PayOrderStatus.CLOSED) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PAY_ORDER_ALREADY_CLOSED, "payOrderNo",
                        "PayOrder is already closed: " + payOrderNo));
            }
            if (!channelCode.equals(payOrder.payChannel())) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.ORDER_STATE_CONFLICT, "payChannel",
                        "PayOrder channel mismatch: expected " + payOrder.payChannel() + ", got " + channelCode));
            }
            if (paidAmountCents != payOrder.payAmountCents()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PAYMENT_AMOUNT_MISMATCH, "paidAmountCents",
                        "Paid amount (" + paidAmountCents + ") does not match pay order amount ("
                                + payOrder.payAmountCents() + ")"));
            }

            return planCaptureSettlements(scope, loaded.orders()).compose(plansByOrderNo -> {
                List<AccountSpec> specs = collectAccountSpecs(
                        List.copyOf(plansByOrderNo.values()), payOrder.currency(),
                        payOrder.ledgerHoldId() != null ? payOrder.memberId() : null);
                Future<Map<String, String>> accountsFuture = specs.isEmpty()
                        ? Future.succeededFuture(Map.of())
                        : ledgerPort.ensureAccounts(scope, specs);
                return accountsFuture.compose(resolvedAccounts -> executeCaptureTx(
                        scope, payOrderNo, gatewayTradeNo, paidAmountCents, plansByOrderNo, resolvedAccounts))
                        .onSuccess(res -> {
                            if (!res.idempotentReplay()
                                    && res.payOrder() != null
                                    && res.payOrder().status() == PayOrderStatus.PAID) {
                                metricsPort.recordPaymentResult(true);
                            }
                        });
            });
        });
    }

    private Future<Map<String, SettlementPlan>> planCaptureSettlements(MallScope scope, List<MallOrder> orders) {
        Future<Map<String, SettlementPlan>> chain = Future.succeededFuture(new LinkedHashMap<>());
        for (MallOrder order : orders) {
            if (order.payableAmountCents() <= 0L) {
                continue;
            }
            chain = chain.compose(map -> settlementStrategy.planSettlement(scope, new SettlementRequest(
                            SettlementEventType.PAY_CAPTURED,
                            order.orderNo(),
                            order.merchantId(),
                            order.payableAmountCents(),
                            order.platformDiscountCents(),
                            order.merchantDiscountCents(),
                            null))
                    .map(plan -> {
                        map.put(order.orderNo(), plan);
                        return map;
                    }));
        }
        return chain;
    }

    private Future<PaymentCallbackResult> executeCaptureTx(MallScope scope, String payOrderNo, String gatewayTradeNo,
                                                           long paidAmountCents,
                                                           Map<String, SettlementPlan> plansByOrderNo,
                                                           Map<String, String> resolvedAccounts) {
        return pool.withTransaction(conn ->
                // Global lock order 1: mall_pay_order FOR UPDATE
                repository.lockPayOrderByNo(conn, scope.tenantId(), payOrderNo).compose(payOrder -> {
                    if (payOrder == null) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo", "PayOrder not found: " + payOrderNo));
                    }
                    if (payOrder.status() == PayOrderStatus.PAID) {
                        if (gatewayTradeNo != null && payOrder.gatewayTradeNo() != null
                                && !gatewayTradeNo.equals(payOrder.gatewayTradeNo())) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_STATE_CONFLICT, "gatewayTradeNo",
                                    "PayOrder already paid with a different gatewayTradeNo"));
                        }
                        return repository.findOrdersByPayOrderNo(conn, scope.tenantId(), payOrderNo)
                                .map(orders -> new PaymentCallbackResult(payOrder, orders, true));
                    }
                    if (payOrder.status() == PayOrderStatus.CLOSED) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.PAY_ORDER_ALREADY_CLOSED, "payOrderNo",
                                "PayOrder is already closed: " + payOrderNo));
                    }
                    if (paidAmountCents != payOrder.payAmountCents()) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.PAYMENT_AMOUNT_MISMATCH, "paidAmountCents",
                                "Paid amount does not match pay order amount"));
                    }

                    // Global lock order 2: mall_order ORDER BY id ASC FOR UPDATE
                    return repository.lockOrdersByPayOrderNo(conn, scope.tenantId(), payOrderNo).compose(orders ->
                            // Update pay order & sub-orders
                            repository.markPayOrderPaid(conn, scope.tenantId(), payOrder.id(), gatewayTradeNo)
                                    .recover(cause -> {
                                        if (duplicateConstraint(cause, "uk_mall_pay_order_gw_trade")) {
                                            return Future.failedFuture(new MallException(
                                                    MallErrorCode.CONFLICT, "gatewayTradeNo",
                                                    "Duplicate gatewayTradeNo: " + gatewayTradeNo));
                                        }
                                        return Future.failedFuture(cause);
                                    })
                                    .compose(ignored -> repository.markOrdersPaid(conn, scope.tenantId(), payOrderNo))
                                    // Global lock order 3: InventoryService.confirmWithConnection
                                    .compose(ignored -> inventoryService.confirmWithConnection(
                                            conn, scope, new ConfirmInventoryCommand(payOrderNo, payOrderNo)))
                                    // Global lock order 4: mall_user_coupon LOCKED -> USED & seckill confirm
                                    .compose(ignored -> payOrder.couponNos().isEmpty()
                                            ? Future.succeededFuture()
                                            : repository.markCouponUsed(conn, scope.tenantId(), payOrderNo))
                                    .compose(ignored -> "SECKILL".equals(payOrder.orderType())
                                            ? seckillRepository.confirmSeckillOrders(conn, scope.tenantId(), payOrderNo)
                                            : Future.succeededFuture())
                                    .compose(ignored -> "GROUP_BUY".equals(payOrder.orderType())
                                            ? confirmGroupBuyPayment(conn, scope, payOrderNo)
                                            : Future.succeededFuture())
                                    // Global lock order 5: MallLedgerPort.postSettlementWithConnection
                                    .compose(ignored -> postCaptureSettlements(
                                            conn, scope, payOrder, orders, plansByOrderNo, resolvedAccounts))
                                    // Analytics ORDER_PAID funnel event (deduped by deterministic event_id)
                                    .compose(ignored -> repository.recordOrderPaidAnalyticsEvents(
                                            conn, scope.tenantId(), payOrderNo, payOrder.memberId(), orders))
                                    // Global lock order 6: MallOutboxPort
                                    .compose(ignored -> support.publishPaidOutbox(conn, scope.tenantId(), payOrder))
                                    .compose(ignored -> repository.findPayOrderById(conn, scope.tenantId(), payOrder.id())
                                            .compose(updatedPay -> repository.findOrdersByPayOrderNo(
                                                            conn, scope.tenantId(), payOrderNo)
                                                    .map(updatedOrders -> new PaymentCallbackResult(
                                                            updatedPay, updatedOrders, false)))));
                }));
    }

    private Future<Void> confirmGroupBuyPayment(SqlConnection conn, MallScope scope, String payOrderNo) {
        return groupBuyRepository.confirmParticipantPaid(conn, scope.tenantId(), payOrderNo)
                .compose(result -> {
                    if (result == null || result.participant() == null) {
                        return Future.succeededFuture();
                    }
                    Future<Void> chain = Future.succeededFuture();
                    var group = result.group();
                    if (result.groupFailedNow() || result.latePaidOnFailed()) {
                        String reason = group != null && group.failureReason() != null
                                ? group.failureReason() : "GROUP_BUY_EXPIRED";
                        String payloadJson = new JsonObject()
                                .put("tenantId", scope.tenantId())
                                .put("groupId", group == null ? null : Long.toUnsignedString(group.id()))
                                .put("groupNo", group == null ? null : group.groupNo())
                                .put("failureReason", reason)
                                .encode();
                        chain = chain.compose(ignored -> outboxPort.publish(conn,
                                        GroupBuyService.TOPIC_GROUP_BUY_FAILED,
                                        "GROUP_BUY_FAILED:" + (group == null ? payOrderNo : group.groupNo())
                                                + ":PAY:" + payOrderNo,
                                        payloadJson, Instant.now())
                                .mapEmpty());
                    }
                    if (result.groupSucceededNow()) {
                        String payloadJson = new JsonObject()
                                .put("tenantId", scope.tenantId())
                                .put("groupId", group == null ? null : Long.toUnsignedString(group.id()))
                                .put("groupNo", group == null ? null : group.groupNo())
                                .encode();
                        chain = chain.compose(ignored -> outboxPort.publish(conn,
                                        GroupBuyService.TOPIC_GROUP_BUY_SUCCESS,
                                        "GROUP_BUY_SUCCESS:" + (group == null ? payOrderNo : group.groupNo()),
                                        payloadJson, Instant.now())
                                .mapEmpty());
                    }
                    return chain;
                });
    }

    private Future<Void> postCaptureSettlements(SqlConnection conn, MallScope scope, PayOrder payOrder,
                                                List<MallOrder> orders, Map<String, SettlementPlan> plansByOrderNo,
                                                Map<String, String> resolvedAccounts) {
        Future<Long> chain = Future.succeededFuture(null);
        boolean holdPending = payOrder.ledgerHoldId() != null;
        for (MallOrder order : orders) {
            SettlementPlan plan = plansByOrderNo.get(order.orderNo());
            if (plan == null) {
                continue;
            }
            String captureHoldId = holdPending ? payOrder.ledgerHoldId() : null;
            holdPending = false;
            chain = chain.compose(firstTxId -> ledgerPort.postSettlementWithConnection(
                            conn, scope, plan, resolvedAccounts, captureHoldId)
                    .compose(txId -> repository.updateOrderPayLedgerTx(conn, scope.tenantId(), order.id(), txId)
                            .map(ignored -> firstTxId == null ? txId : firstTxId)));
        }
        return chain.compose(firstTxId -> firstTxId == null
                ? Future.succeededFuture()
                : repository.updatePayOrderLedgerTx(conn, scope.tenantId(), payOrder.id(), firstTxId));
    }

    private Future<TimeoutCloseResult> closePayOrderInternal(MallScope scope, Long memberId, String payOrderNo,
                                                             String closeReason, boolean timeoutMode) {
        return pool.withTransaction(conn ->
                // Global lock order 1: mall_pay_order FOR UPDATE
                repository.lockPayOrderByNo(conn, scope.tenantId(), payOrderNo).compose(payOrder -> {
                    if (payOrder == null || (memberId != null && payOrder.memberId() != memberId)) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo", "PayOrder not found: " + payOrderNo));
                    }
                    if (payOrder.status() == PayOrderStatus.CLOSED) {
                        return Future.succeededFuture(new CloseTxOutcome(
                                new TimeoutCloseResult(payOrderNo, false, PayOrderStatus.CLOSED), List.of()));
                    }
                    if (payOrder.status() == PayOrderStatus.PAID) {
                        if (timeoutMode) {
                            return Future.succeededFuture(new CloseTxOutcome(
                                    new TimeoutCloseResult(payOrderNo, false, PayOrderStatus.PAID), List.of()));
                        }
                        return Future.failedFuture(new MallException(
                                MallErrorCode.ORDER_STATE_CONFLICT, "status",
                                "Cannot cancel already paid order: " + payOrderNo));
                    }

                    // Global lock order 2: mall_order ORDER BY id ASC FOR UPDATE
                    return repository.lockOrdersByPayOrderNo(conn, scope.tenantId(), payOrderNo)
                            .compose(ignoredOrders -> repository.markPayOrderClosed(
                                    conn, scope.tenantId(), payOrder.id(), closeReason))
                            .compose(ignored -> repository.markOrdersClosed(
                                    conn, scope.tenantId(), payOrderNo, closeReason))
                            // Global lock order 3: InventoryService.releaseWithConnection
                            .compose(ignored -> inventoryService.releaseWithConnection(
                                    conn, scope, new ReleaseInventoryCommand(payOrderNo, payOrderNo, closeReason)))
                            // Global lock order 3b: Seckill DB release (RESERVED -> RELEASED)
                            .compose(ignored -> "SECKILL".equals(payOrder.orderType())
                                    ? seckillRepository.releaseSeckillOrders(conn, scope.tenantId(), payOrderNo)
                                    : Future.succeededFuture(List.<SeckillRepository.SeckillOrderRec>of()))
                            // Global lock order 3c: Group-buy unpaid placeholder release
                            .compose(releasedSeckill -> ("GROUP_BUY".equals(payOrder.orderType())
                                    ? groupBuyRepository.releaseParticipantOnClose(
                                            conn, scope.tenantId(), payOrderNo, closeReason).mapEmpty()
                                    : Future.succeededFuture())
                                    .map(ignored -> releasedSeckill))
                            // Global lock order 4: mall_user_coupon LOCKED -> AVAILABLE/EXPIRED
                            .compose(releasedSeckill -> (payOrder.couponNos().isEmpty()
                                            ? Future.<Void>succeededFuture()
                                            : repository.releaseLockedCoupon(conn, scope.tenantId(), payOrderNo))
                                    // Global lock order 4b: Refund deducted points on unpaid cancel
                                    .compose(ignored -> payOrder.pointsUsed() <= 0L
                                            ? Future.succeededFuture()
                                            : pointsDeductionPort.refundInOrderTx(
                                                    conn, scope, payOrder.memberId(), payOrderNo,
                                                    payOrder.pointsUsed(), closeReason))
                                    // Global lock order 5: MallLedgerPort.releaseHoldWithConnection
                                    .compose(ignored -> payOrder.ledgerHoldId() == null
                                            ? Future.succeededFuture()
                                            : ledgerPort.releaseHoldWithConnection(
                                                    conn, scope, payOrder.ledgerHoldId(),
                                                    "RELEASE_HOLD:" + payOrderNo, closeReason))
                                    // Global lock order 6: MallOutboxPort
                                    .compose(ignored -> {
                                        String payloadJson = new JsonObject()
                                                .put("tenantId", scope.tenantId())
                                                .put("payOrderNo", payOrderNo)
                                                .put("closeReason", closeReason)
                                                .encode();
                                        return outboxPort.publish(conn, DefaultOrderService.TOPIC_ORDER_CLOSED,
                                                "ORDER_CLOSED:" + payOrderNo, payloadJson, Instant.now());
                                    })
                                    .map(ignored -> new CloseTxOutcome(
                                            new TimeoutCloseResult(payOrderNo, true, PayOrderStatus.CLOSED),
                                            releasedSeckill)));
                }))
                .compose(outcome -> {
                    if (outcome.releasedSeckill().isEmpty()) {
                        return Future.succeededFuture(outcome.result());
                    }
                    Future<Void> luaChain = Future.succeededFuture();
                    for (SeckillRepository.SeckillOrderRec rec : outcome.releasedSeckill()) {
                        luaChain = luaChain.compose(v -> seckillLuaPort.release(
                                scope.tenantId(), payOrderNo, rec.activityId(), rec.skuId(),
                                rec.memberId(), rec.quantity(), 604_800L));
                    }
                    return luaChain.map(outcome.result());
                });
    }

    private record CloseTxOutcome(TimeoutCloseResult result, List<SeckillRepository.SeckillOrderRec> releasedSeckill) {}
}
