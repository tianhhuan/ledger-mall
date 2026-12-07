package io.ledgermall.core.internal;

import io.ledgermall.core.command.RestockInventoryCommand;
import io.ledgermall.core.command.RestockInventoryLine;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AfterSaleActorType;
import io.ledgermall.core.model.AfterSaleDetail;
import io.ledgermall.core.model.AfterSaleItem;
import io.ledgermall.core.model.AfterSaleStatus;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.spi.DistributionHook;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantDebtHook;
import io.ledgermall.core.spi.MerchantDebtHook.ClawbackAdvanceEvent;
import io.ledgermall.core.spi.OrderLifecycleHook;
import io.ledgermall.core.spi.OrderLifecycleHook.AfterSaleRefundEvent;
import io.ledgermall.core.spi.PointsDeductionPort;
import io.ledgermall.core.spi.SettlementStrategy.SettlementPlan;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static io.ledgermall.core.internal.AfterSaleSupport.CLAWBACK_HOLD_BIZ_TYPE;
import static io.ledgermall.core.internal.AfterSaleSupport.CLAWBACK_HOLD_RELEASE_IDEM_PREFIX;
import static io.ledgermall.core.internal.AfterSaleSupport.MERCHANT_SETTLEMENT_PAYABLE;

/**
 * Package-private executor for Stage 3 atomic refund settlement: order/item refund totals,
 * restock, clawback hold release, ledger double-entry, coupon/points return, outbox, and hooks.
 */
final class AfterSaleStage3Executor {

    private final Pool pool;
    private final InventoryService inventoryService;
    private final MallLedgerPort ledgerPort;
    private final MallOutboxPort outboxPort;
    private final OrderLifecycleHook lifecycleHook;
    private final MerchantDebtHook merchantDebtHook;
    private final PointsDeductionPort pointsDeductionPort;
    private final DistributionHook distributionHook;
    private final OrderRepository orderRepository;
    private final AfterSaleRepository repository;
    private final AfterSaleSupport support;

    AfterSaleStage3Executor(Pool pool,
                            InventoryService inventoryService,
                            MallLedgerPort ledgerPort,
                            MallOutboxPort outboxPort,
                            OrderLifecycleHook lifecycleHook,
                            MerchantDebtHook merchantDebtHook,
                            PointsDeductionPort pointsDeductionPort,
                            DistributionHook distributionHook,
                            OrderRepository orderRepository,
                            AfterSaleRepository repository,
                            AfterSaleSupport support) {
        this.pool = pool;
        this.inventoryService = inventoryService;
        this.ledgerPort = ledgerPort;
        this.outboxPort = outboxPort;
        this.lifecycleHook = lifecycleHook;
        this.merchantDebtHook = merchantDebtHook;
        this.pointsDeductionPort = pointsDeductionPort;
        this.distributionHook = distributionHook;
        this.orderRepository = orderRepository;
        this.repository = repository;
        this.support = support;
    }

    Future<AfterSaleDetail> executeRefundStage3Tx(MallScope scope, String afterSaleNo,
                                                  boolean expectedOrderSettled, String gatewayRefundNo,
                                                  PreparedRefundSettlement prep) {
        String tenantId = scope.tenantId();
        return pool.withTransaction(conn ->
                // Lock order 0: mall_merchant FOR UPDATE (global lock order)
                support.lockMerchantIfNeeded(conn, prep.merchantId())
                        // Lock order 1: mall_after_sale FOR UPDATE
                        .compose(ignoredLock -> repository.lockByNo(conn, tenantId, afterSaleNo))
                        .compose(as -> {
                    if (as == null) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                                "After-sale not found: " + afterSaleNo));
                    }
                    if (as.status() == AfterSaleStatus.REFUNDED) {
                        return support.loadDetail(conn, tenantId, as, false);
                    }
                    if (as.status() != AfterSaleStatus.REFUNDING) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                                "After-sale is not REFUNDING: " + as.status()));
                    }
                    // Lock order 1b: mall_pay_order FOR UPDATE (serializes cross-sub-order 100% refund coupon return)
                    return orderRepository.lockPayOrderByNo(conn, tenantId, as.payOrderNo()).compose(payOrder ->
                            // Lock order 2: mall_order FOR UPDATE
                            orderRepository.lockOrderByNo(conn, tenantId, as.orderNo()).compose(order -> {
                                if (order == null) {
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.ORDER_NOT_FOUND, "orderNo",
                                            "Order not found: " + as.orderNo()));
                                }
                                boolean currentOrderSettled = order.status() == OrderStatus.COMPLETED;
                                if (currentOrderSettled != expectedOrderSettled) {
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.ORDER_STATE_CONFLICT, "status",
                                            "Order settlement state changed concurrently during refund; retry safely"));
                                }
                                // Lock order 3: mall_order_item ORDER BY id ASC FOR UPDATE
                                return orderRepository.lockItemsByOrderId(conn, tenantId, order.id())
                                        .compose(ignoredLockedItems -> repository.findItemsByAfterSaleId(
                                                        conn, tenantId, as.id())
                                                .compose(asItems -> {
                                                    long refundCommission = prep.plan() == null
                                                            ? 0L : prep.plan().platformCommissionCents();
                                                    Future<Void> updateChain = orderRepository.applyOrderRefundTotals(
                                                            conn, tenantId, order.id(), as.refundBuyerCents(),
                                                            as.refundShippingCents(), as.refundPlatformPromoCents(),
                                                            refundCommission);
                                                    for (AfterSaleItem item : asItems) {
                                                        updateChain = updateChain.compose(v ->
                                                                orderRepository.applyOrderItemRefundTotals(
                                                                        conn, tenantId, item.orderItemId(),
                                                                        item.quantity(), item.refundBuyerCents(),
                                                                        item.refundPlatformPromoCents(),
                                                                        item.refundMerchantPromoCents()));
                                                    }
                                                    // Lock order 4: InventoryService.restockWithConnection (sku_id ASC)
                                                    if (as.restockOnRefund() && !asItems.isEmpty()) {
                                                        List<RestockInventoryLine> restockLines = asItems.stream()
                                                                .map(i -> new RestockInventoryLine(
                                                                        i.skuId(), i.quantity()))
                                                                .toList();
                                                        updateChain = updateChain.compose(v ->
                                                                inventoryService.restockWithConnection(conn, scope,
                                                                        new RestockInventoryCommand(
                                                                                as.afterSaleNo(), as.orderNo(),
                                                                                restockLines,
                                                                                "Refund restock for "
                                                                                        + as.afterSaleNo())));
                                                    }
                                                    // Lock order 5: Release clawback hold if present, post double-entry, release distribution freeze if active
                                                    Future<Void> releaseHoldFuture = updateChain.compose(v ->
                                                            as.merchantId() == 1L
                                                                    ? Future.succeededFuture()
                                                                    : ledgerPort.releaseHoldByBizRefIfPresentWithConnection(
                                                                            conn,
                                                                            scope,
                                                                            new AccountSpec(
                                                                                    MERCHANT_SETTLEMENT_PAYABLE,
                                                                                    as.merchantId(),
                                                                                    prep.currency()),
                                                                            CLAWBACK_HOLD_BIZ_TYPE,
                                                                            as.afterSaleNo(),
                                                                            CLAWBACK_HOLD_RELEASE_IDEM_PREFIX
                                                                                    + as.afterSaleNo(),
                                                                            "Release after-sale clawback hold "
                                                                                    + as.afterSaleNo()));

                                                    Future<Long> ledgerFuture = releaseHoldFuture.compose(v ->
                                                            prep.plan() == null
                                                                    ? Future.succeededFuture(null)
                                                                    : ledgerPort.postSettlementWithConnection(
                                                                            conn, scope, prep.plan(),
                                                                            prep.resolvedAccounts(), null));

                                                    return ledgerFuture.compose(ledgerTxId -> repository.markRefunded(
                                                                    conn, tenantId, as.id(), expectedOrderSettled,
                                                                    refundCommission, gatewayRefundNo, ledgerTxId)
                                                            .compose(v -> repository.insertLog(
                                                                    conn, tenantId, as.id(), as.afterSaleNo(),
                                                                    AfterSaleStatus.REFUNDING, AfterSaleStatus.REFUNDED,
                                                                    "REFUND_COMPLETED", AfterSaleActorType.SYSTEM,
                                                                    scope.operatorId(), null))
                                                            .compose(v -> distributionHook.onAfterSaleRefunded(
                                                                    conn, scope, order, as, prep.resolvedAccounts()))
                                                            // Full pay_order refund check -> safe coupon refund & points refund
                                                            .compose(v -> payOrder == null
                                                                    ? Future.succeededFuture()
                                                                    : orderRepository.sumUnrefundedQtyByPayOrderNo(
                                                                                    conn, tenantId,
                                                                                    payOrder.payOrderNo())
                                                                            .compose(unrefundedQty -> {
                                                                                if (unrefundedQty > 0L) {
                                                                                    return Future.succeededFuture();
                                                                                }
                                                                                Future<Void> couponRefund =
                                                                                        payOrder.couponNos().isEmpty()
                                                                                        ? Future.succeededFuture()
                                                                                        : orderRepository.refundUsedCouponsForPayOrder(
                                                                                                conn, tenantId,
                                                                                                payOrder.payOrderNo());
                                                                                return couponRefund.compose(ignored ->
                                                                                        payOrder.pointsUsed() <= 0L
                                                                                                ? Future.succeededFuture()
                                                                                                : pointsDeductionPort.refundInOrderTx(
                                                                                                        conn, scope,
                                                                                                        payOrder.memberId(),
                                                                                                        payOrder.payOrderNo(),
                                                                                                        payOrder.pointsUsed(),
                                                                                                        "PAY_ORDER_FULL_REFUND"));
                                                                            }))
                                                            // Lock order 6: MallOutboxPort + OrderLifecycleHook
                                                            .compose(v -> {
                                                                String payloadJson = new JsonObject()
                                                                        .put("tenantId", tenantId)
                                                                        .put("afterSaleNo", as.afterSaleNo())
                                                                        .put("orderNo", as.orderNo())
                                                                        .put("refundBuyerCents", as.refundBuyerCents())
                                                                        .put("refundCommissionCents", refundCommission)
                                                                        .encode();
                                                                return outboxPort.publish(
                                                                        conn, DefaultAfterSaleService.TOPIC_AFTER_SALE_REFUNDED,
                                                                        "AFTER_SALE_REFUNDED:" + as.afterSaleNo(),
                                                                        payloadJson, Instant.now());
                                                            })
                                                            .compose(v -> {
                                                                long totalRefunded = order.refundedAmountCents()
                                                                        + as.refundBuyerCents();
                                                                if (totalRefunded < order.payableAmountCents()) {
                                                                    return Future.succeededFuture();
                                                                }
                                                                return DefaultInvoiceService.markRedFlushRequiredOnFullRefund(
                                                                        conn, outboxPort, tenantId, order.orderNo());
                                                            })
                                                            .compose(v -> {
                                                                if (!expectedOrderSettled
                                                                        || !as.receivableAdvanceFlag()
                                                                        || as.receivableAdvanceCents() <= 0L) {
                                                                    return Future.succeededFuture();
                                                                }
                                                                return merchantDebtHook.onClawbackAdvanced(conn,
                                                                        new ClawbackAdvanceEvent(
                                                                                scope, tenantId, as.merchantId(),
                                                                                as.id(), as.afterSaleNo(),
                                                                                order.id(), order.orderNo(),
                                                                                as.receivableAdvanceCents(),
                                                                                prep.currency(), scope.operatorId()));
                                                            })
                                                            .compose(v -> expectedOrderSettled
                                                                    ? repository.sumPreSettlementRefundBuyer(
                                                                                    conn, tenantId, order.id())
                                                                            .map(pre -> Math.max(0L,
                                                                                    order.payableAmountCents() - pre))
                                                                    : Future.succeededFuture(order.payableAmountCents()))
                                                            .compose(orderPaidAmountCents ->
                                                                    lifecycleHook.onAfterSaleRefunded(
                                                                            conn, new AfterSaleRefundEvent(
                                                                                    tenantId, as.id(),
                                                                                    as.afterSaleNo(),
                                                                                    order.id(), order.orderNo(),
                                                                                    as.memberId(), as.merchantId(),
                                                                                    as.refundBuyerCents(),
                                                                                    orderPaidAmountCents,
                                                                                    expectedOrderSettled)))
                                                            .compose(v -> repository.findById(conn, tenantId, as.id()))
                                                            .compose(updated -> support.loadDetail(
                                                                    conn, tenantId, updated, false)));
                                                }));
                            }));
                }));
    }

    record PreparedRefundSettlement(long merchantId, SettlementPlan plan,
                                    Map<String, String> resolvedAccounts, String currency) {}
}
