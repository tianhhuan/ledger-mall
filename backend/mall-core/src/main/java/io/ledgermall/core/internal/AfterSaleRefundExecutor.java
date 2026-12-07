package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.internal.AfterSaleStage3Executor.PreparedRefundSettlement;
import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.AfterSaleDetail;
import io.ledgermall.core.model.AfterSaleStatus;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.DistributionHook;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.PaymentGateway;
import io.ledgermall.core.spi.PaymentGateway.GatewayRefundQueryRequest;
import io.ledgermall.core.spi.PaymentGateway.GatewayRefundRequest;
import io.ledgermall.core.spi.PaymentGateway.GatewayRefundResult;
import io.ledgermall.core.spi.PaymentGateway.GatewayStatus;
import io.ledgermall.core.spi.PaymentGateway.VerifiedRefundCallback;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
import io.ledgermall.core.spi.SettlementStrategy;
import io.ledgermall.core.spi.SettlementStrategy.SettlementEventType;
import io.ledgermall.core.spi.SettlementStrategy.SettlementLeg;
import io.ledgermall.core.spi.SettlementStrategy.SettlementPlan;
import io.ledgermall.core.spi.SettlementStrategy.SettlementRequest;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.ledgermall.core.internal.AfterSaleSupport.CLAWBACK_HOLD_BIZ_TYPE;
import static io.ledgermall.core.internal.AfterSaleSupport.MERCHANT_CLAWBACK_RECEIVABLE;
import static io.ledgermall.core.internal.AfterSaleSupport.MERCHANT_SETTLEMENT_PAYABLE;
import static io.ledgermall.core.internal.MallSql.checked;
import static io.ledgermall.core.internal.MallSql.require;
import static io.ledgermall.core.internal.MallSql.requireNonBlank;

/**
 * Package-private executor for after-sale refund retry, gateway refund invocation/callbacks/convergence,
 * and settlement preparation before delegating to {@link AfterSaleStage3Executor}.
 */
final class AfterSaleRefundExecutor {

    private final Pool pool;
    private final SqlMerchantGuard merchantGuard;
    private final SettlementStrategy settlementStrategy;
    private final PaymentGatewayRegistry paymentGatewayRegistry;
    private final MallLedgerPort ledgerPort;
    private final DistributionHook distributionHook;
    private final OrderRepository orderRepository;
    private final AfterSaleRepository repository;
    private final AfterSaleSupport support;
    private final AfterSaleClawbackHelper clawbackHelper;
    private final AfterSaleStage3Executor stage3Executor;

    AfterSaleRefundExecutor(Pool pool,
                            SqlMerchantGuard merchantGuard,
                            SettlementStrategy settlementStrategy,
                            PaymentGatewayRegistry paymentGatewayRegistry,
                            MallLedgerPort ledgerPort,
                            DistributionHook distributionHook,
                            OrderRepository orderRepository,
                            AfterSaleRepository repository,
                            AfterSaleSupport support,
                            AfterSaleClawbackHelper clawbackHelper,
                            AfterSaleStage3Executor stage3Executor) {
        this.pool = pool;
        this.merchantGuard = merchantGuard;
        this.settlementStrategy = settlementStrategy;
        this.paymentGatewayRegistry = paymentGatewayRegistry;
        this.ledgerPort = ledgerPort;
        this.distributionHook = distributionHook;
        this.orderRepository = orderRepository;
        this.repository = repository;
        this.support = support;
        this.clawbackHelper = clawbackHelper;
        this.stage3Executor = stage3Executor;
    }

    Future<AfterSaleDetail> retryRefund(MallScope scope, String afterSaleNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            String tenantId = scope.tenantId();
            return repository.findByNo(pool, tenantId, normalizedNo).compose(initialAs -> {
                if (initialAs == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                            "After-sale not found: " + normalizedNo));
                }
                return merchantGuard.assertWriteAllowed(scope, initialAs.merchantId()).compose(ignored -> {
                    if (initialAs.status() == AfterSaleStatus.REFUNDED) {
                        return support.loadDetail(pool, tenantId, initialAs, true);
                    }
                    if (initialAs.status() != AfterSaleStatus.REFUNDING) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                                "Retry refund requires REFUNDING status; current=" + initialAs.status()));
                    }
                    return clawbackHelper.prepareClawbackHoldContext(scope, normalizedNo).compose(holdCtx ->
                            pool.withTransaction(conn -> support.lockMerchantIfNeeded(conn, holdCtx.merchantId())
                                            .compose(ignoredLock -> repository.lockByNo(conn, tenantId, normalizedNo))
                                            .compose(as -> {
                                                if (as == null) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                                                            "After-sale not found: " + normalizedNo));
                                                }
                                                return merchantGuard.assertWriteAllowed(scope, as.merchantId())
                                                        .compose(ignored2 -> {
                                                            if (as.status() == AfterSaleStatus.REFUNDED) {
                                                                return Future.succeededFuture(true);
                                                            }
                                                            if (as.status() != AfterSaleStatus.REFUNDING) {
                                                                return Future.failedFuture(new MallException(
                                                                        MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                                                                        "Retry refund requires REFUNDING status; current="
                                                                                + as.status()));
                                                            }
                                                            if (as.merchantId() == 1L) {
                                                                return Future.succeededFuture(false);
                                                            }
                                                            if (as.receivableAdvanceFlag()
                                                                    && as.payableDeductCents() <= 0L) {
                                                                return Future.succeededFuture(false);
                                                            }
                                                            AccountSpec merchantSpec = new AccountSpec(
                                                                    MERCHANT_SETTLEMENT_PAYABLE,
                                                                    as.merchantId(),
                                                                    holdCtx.currency());
                                                            return ledgerPort.hasOpenHoldForBizRefWithConnection(
                                                                            conn, scope, merchantSpec,
                                                                            CLAWBACK_HOLD_BIZ_TYPE, as.afterSaleNo())
                                                                    .compose(hasHold -> {
                                                                        if (hasHold) {
                                                                            return Future.succeededFuture(false);
                                                                        }
                                                                        if (as.receivableAdvanceFlag()) {
                                                                            return clawbackHelper.holdAmountForClawback(
                                                                                            conn, scope, as, holdCtx,
                                                                                            as.payableDeductCents())
                                                                                    .map(false);
                                                                        }
                                                                        return clawbackHelper.reserveMerchantClawbackHoldIfNeeded(
                                                                                        conn, scope, as, holdCtx, false)
                                                                                .map(ignoredSplit -> false);
                                                                    });
                                                        });
                                            }))
                                    .recover(cause -> clawbackHelper.enrichInsufficientBalanceAfterRollback(scope, cause))
                                    .compose(alreadyRefunded -> alreadyRefunded
                                            ? repository.findByNo(pool, tenantId, normalizedNo)
                                                    .compose(done -> support.loadDetail(pool, tenantId, done, true))
                                            : executeRefundStages2And3(scope, normalizedNo)));
                });
            });
        });
    }

    Future<AfterSaleDetail> handleRefundCallback(MallScope scope, String channelCode,
                                                 VerifiedRefundCallback verified) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(verified != null, "verified", "verified callback is required");
            String tenantId = scope.tenantId();
            return repository.findByRefundNoOrAfterSaleNo(
                            pool, tenantId, verified.refundNo(), verified.afterSaleNo())
                    .compose(as -> {
                        if (as == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                                    "After-sale not found for refund callback: "
                                            + verified.refundNo() + "/" + verified.afterSaleNo()));
                        }
                        if (as.status() == AfterSaleStatus.REFUNDED) {
                            return support.loadDetail(pool, tenantId, as, true);
                        }
                        if (as.status() != AfterSaleStatus.REFUNDING) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                                    "Refund callback received in non-REFUNDING status: " + as.status()));
                        }
                        if (verified.status() == GatewayStatus.SUCCEEDED) {
                            if (verified.refundAmountCents() != as.refundBuyerCents()) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.PAYMENT_AMOUNT_MISMATCH, "refundAmountCents",
                                        "Refund callback amount (" + verified.refundAmountCents()
                                                + ") does not match after-sale refundBuyerCents ("
                                                + as.refundBuyerCents() + ")"));
                            }
                            return convergeToRefundedStage3(scope, as, verified.gatewayRefundNo());
                        }
                        String detail = verified.status().name();
                        String err = verified.status() == GatewayStatus.FAILED
                                ? "Upstream refund failed in async callback" : null;
                        return repository.updateRefundProgress(
                                        pool, tenantId, as.id(), channelCode,
                                        verified.gatewayRefundNo(), detail, err)
                                .compose(ignored -> repository.findById(pool, tenantId, as.id()))
                                .compose(updated -> support.loadDetail(pool, tenantId, updated, false));
                    });
        });
    }

    Future<AfterSaleDetail> convergePendingRefund(MallScope scope, String afterSaleNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            String tenantId = scope.tenantId();
            return repository.findByNo(pool, tenantId, normalizedNo).compose(as -> {
                if (as == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                            "After-sale not found: " + normalizedNo));
                }
                if (as.status() != AfterSaleStatus.REFUNDING) {
                    return support.loadDetail(pool, tenantId, as, false);
                }
                return orderRepository.findPayOrderByNo(pool, tenantId, as.payOrderNo()).compose(payOrder -> {
                    if (payOrder == null) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo",
                                "PayOrder not found: " + as.payOrderNo()));
                    }
                    if (as.refundBuyerCents() <= 0L
                            || DefaultOrderService.LEDGER_BALANCE_CHANNEL.equals(payOrder.payChannel())) {
                        return convergeToRefundedStage3(scope, as, null);
                    }
                    if (DefaultOrderService.DEFAULT_PAY_CHANNEL.equals(payOrder.payChannel())) {
                        return support.loadDetail(pool, tenantId, as, false);
                    }
                    PaymentGateway gateway = paymentGatewayRegistry.find(payOrder.payChannel()).orElse(null);
                    if (gateway == null || !gateway.isConfigured()) {
                        return support.loadDetail(pool, tenantId, as, false);
                    }
                    String refundNo = as.refundNo() != null ? as.refundNo() : "RF" + as.afterSaleNo();
                    return gateway.queryRefund(scope, new GatewayRefundQueryRequest(
                                    payOrder.payOrderNo(), payOrder.gatewayTradeNo(), refundNo,
                                    as.afterSaleNo(), as.gatewayRefundNo()))
                            .recover(cause -> Future.succeededFuture(new GatewayRefundResult(
                                    refundNo, as.gatewayRefundNo(), GatewayStatus.UNKNOWN,
                                    "QUERY_ERROR", cause.getMessage(), null)))
                            .compose(res -> {
                                if (res.status() == GatewayStatus.SUCCEEDED) {
                                    return convergeToRefundedStage3(scope, as, res.gatewayRefundNo());
                                }
                                String reason = res.status() == GatewayStatus.SUCCEEDED ? null : res.failureReason();
                                return repository.updateRefundProgress(
                                                pool, tenantId, as.id(), payOrder.payChannel(),
                                                res.gatewayRefundNo(), res.status().name(), reason)
                                        .compose(ignored -> repository.findById(pool, tenantId, as.id()))
                                        .compose(updated -> support.loadDetail(pool, tenantId, updated, false));
                            });
                });
            });
        });
    }

    Future<AfterSaleDetail> executeRefundStages2And3(MallScope scope, String afterSaleNo) {
        String tenantId = scope.tenantId();
        // Stage 2 (ZERO DB locks): read order/payOrder, call gateway refund, plan settlement, ensureAccounts
        return repository.findByNo(pool, tenantId, afterSaleNo).compose(as -> {
            if (as == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo", "After-sale not found: " + afterSaleNo));
            }
            if (as.status() == AfterSaleStatus.REFUNDED) {
                return support.loadDetail(pool, tenantId, as, false);
            }
            if (as.status() != AfterSaleStatus.REFUNDING) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                        "After-sale must be REFUNDING to execute refund; current=" + as.status()));
            }
            return Future.all(
                            orderRepository.findOrderByNo(pool, tenantId, as.orderNo()),
                            orderRepository.findPayOrderByNo(pool, tenantId, as.payOrderNo()))
                    .compose(all -> {
                        MallOrder order = all.resultAt(0);
                        PayOrder payOrder = all.resultAt(1);
                        if (order == null || payOrder == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + as.orderNo()));
                        }
                        boolean orderSettled = order.status() == OrderStatus.COMPLETED;
                        Future<Long> overrideCommFuture = clawbackHelper.computeOverrideCommission(
                                pool, tenantId, as, order, orderSettled);
                        Future<GatewayRefundResult> gatewayRefundFuture = callGatewayRefundIfNeeded(scope, as, payOrder);
                        return Future.all(overrideCommFuture, gatewayRefundFuture).compose(stage2All -> {
                            Long overrideComm = stage2All.resultAt(0);
                            GatewayRefundResult refundRes = stage2All.resultAt(1);
                            if (refundRes != null && refundRes.status() != GatewayStatus.SUCCEEDED) {
                                String reason = refundRes.failureReason();
                                String gwRefundNo = refundRes.gatewayRefundNo();
                                return repository.updateRefundProgress(
                                                pool, tenantId, as.id(), payOrder.payChannel(),
                                                gwRefundNo, refundRes.status().name(), reason)
                                        .compose(ignored -> {
                                            if (refundRes.status() == GatewayStatus.FAILED) {
                                                String msg = reason != null ? reason
                                                        : "Gateway refund unsuccessful for " + refundRes.refundNo();
                                                return Future.failedFuture(new MallException(
                                                        MallErrorCode.PAYMENT_REFUND_FAILED, "refundNo", msg));
                                            }
                                            // PENDING or UNKNOWN: remain REFUNDING with clawback hold locked!
                                            return repository.findById(pool, tenantId, as.id())
                                                    .compose(updated -> support.loadDetail(
                                                            pool, tenantId, updated, false));
                                        });
                            }
                            String gatewayRefundNo = refundRes == null ? null : refundRes.gatewayRefundNo();
                            return prepareRefundSettlement(scope, as, order, payOrder, orderSettled, overrideComm)
                                    .compose(prep -> stage3Executor.executeRefundStage3Tx(
                                            scope, afterSaleNo, orderSettled, gatewayRefundNo, prep));
                        });
                    });
        });
    }

    private Future<AfterSaleDetail> convergeToRefundedStage3(MallScope scope, AfterSale as, String gatewayRefundNo) {
        String tenantId = scope.tenantId();
        return orderRepository.findOrderByNo(pool, tenantId, as.orderNo()).compose(order -> {
            if (order == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + as.orderNo()));
            }
            return orderRepository.findPayOrderByNo(pool, tenantId, as.payOrderNo()).compose(payOrder -> {
                if (payOrder == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo",
                            "PayOrder not found: " + as.payOrderNo()));
                }
                boolean orderSettled = order.status() == OrderStatus.COMPLETED;
                return clawbackHelper.computeOverrideCommission(pool, tenantId, as, order, orderSettled)
                        .compose(overrideComm -> prepareRefundSettlement(
                                scope, as, order, payOrder, orderSettled, overrideComm))
                        .compose(prep -> stage3Executor.executeRefundStage3Tx(
                                scope, as.afterSaleNo(), orderSettled, gatewayRefundNo, prep));
            });
        });
    }

    private Future<GatewayRefundResult> callGatewayRefundIfNeeded(MallScope scope, AfterSale as, PayOrder payOrder) {
        String refundNo = as.refundNo() != null ? as.refundNo() : "RF" + as.afterSaleNo();
        if (as.refundBuyerCents() <= 0L
                || DefaultOrderService.LEDGER_BALANCE_CHANNEL.equals(payOrder.payChannel())) {
            return Future.succeededFuture(new GatewayRefundResult(
                    refundNo, null, GatewayStatus.SUCCEEDED, null, null, Instant.now()));
        }
        PaymentGateway gateway = paymentGatewayRegistry.require(payOrder.payChannel());
        if ("PENDING".equals(as.refundStatusDetail()) || "UNKNOWN".equals(as.refundStatusDetail())) {
            return gateway.queryRefund(scope, new GatewayRefundQueryRequest(
                            payOrder.payOrderNo(), payOrder.gatewayTradeNo(), refundNo,
                            as.afterSaleNo(), as.gatewayRefundNo()))
                    .compose(queryRes -> {
                        if (queryRes.status() == GatewayStatus.SUCCEEDED
                                || queryRes.status() == GatewayStatus.PENDING
                                || queryRes.status() == GatewayStatus.UNKNOWN) {
                            return Future.succeededFuture(queryRes);
                        }
                        // Query confirmed upstream has no record / failed -> safe to retry refund with same out_request_no
                        return invokeGatewayRefund(scope, gateway, as, payOrder, refundNo);
                    });
        }
        return invokeGatewayRefund(scope, gateway, as, payOrder, refundNo);
    }

    private Future<GatewayRefundResult> invokeGatewayRefund(MallScope scope, PaymentGateway gateway,
                                                            AfterSale as, PayOrder payOrder, String refundNo) {
        return gateway.refund(scope, new GatewayRefundRequest(
                        payOrder.payOrderNo(), payOrder.gatewayTradeNo(), refundNo,
                        as.afterSaleNo(), as.refundBuyerCents(), payOrder.payAmountCents(),
                        as.reasonCode()))
                .recover(cause -> {
                    if (cause instanceof MallException mall) {
                        return Future.failedFuture(mall);
                    }
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PAYMENT_REFUND_FAILED, "refundNo",
                            "Gateway refund failed for " + refundNo + ": " + cause.getMessage()));
                })
                .map(res -> {
                    if (res == null) {
                        return new GatewayRefundResult(refundNo, null, GatewayStatus.FAILED,
                                "EMPTY_RESPONSE", "Empty gateway refund result", null);
                    }
                    return res;
                });
    }

    private Future<PreparedRefundSettlement> prepareRefundSettlement(MallScope scope, AfterSale as, MallOrder order,
                                                                     PayOrder payOrder, boolean orderSettled,
                                                                     Long overrideCommissionCents) {
        long platformPromoBear = orderSettled ? as.refundPlatformPromoCents() : 0L;
        long merchantPromoBear = orderSettled ? as.refundMerchantPromoCents() : 0L;
        String currency = payOrder.currency();
        Future<List<AccountSpec>> distSpecsFuture = distributionHook.prepareAfterSaleRefundAccounts(scope, order, as);

        if (as.refundBuyerCents() == 0L && platformPromoBear == 0L) {
            return distSpecsFuture.compose(distSpecs -> {
                if (distSpecs == null || distSpecs.isEmpty()) {
                    return Future.succeededFuture(new PreparedRefundSettlement(
                            as.merchantId(), null, Map.of(), currency));
                }
                return ledgerPort.ensureAccounts(scope, distSpecs)
                        .map(accounts -> new PreparedRefundSettlement(as.merchantId(), null, accounts, currency));
            });
        }
        boolean isBalancePay = DefaultOrderService.LEDGER_BALANCE_CHANNEL.equals(payOrder.payChannel());
        String targetRole = isBalancePay ? "BUYER_BALANCE" : "PLATFORM_REFUND_PAYABLE";
        Long refundMemberId = isBalancePay ? order.memberId() : null;
        String txIdemKey = "MALL:AFTER_SALE_REFUNDED:" + as.afterSaleNo();
        long receivableAdvance = (orderSettled && as.receivableAdvanceFlag()) ? as.receivableAdvanceCents() : 0L;

        return Future.all(
                        settlementStrategy.planSettlement(scope, new SettlementRequest(
                                SettlementEventType.AFTER_SALE_REFUNDED,
                                order.orderNo(),
                                order.merchantId(),
                                as.refundBuyerCents(),
                                platformPromoBear,
                                merchantPromoBear,
                                null,
                                orderSettled,
                                targetRole,
                                refundMemberId,
                                overrideCommissionCents,
                                txIdemKey,
                                List.of(),
                                receivableAdvance)),
                        distSpecsFuture)
                .compose(all -> {
                    SettlementPlan plan = all.resultAt(0);
                    List<AccountSpec> distSpecs = all.resultAt(1);
                    var unique = new LinkedHashMap<String, AccountSpec>();
                    for (SettlementLeg leg : plan.legs()) {
                        var spec = new AccountSpec(leg.accountRole(), leg.ledgerOwnerId(), currency);
                        unique.putIfAbsent(spec.key(), spec);
                    }
                    if (as.merchantId() != 1L) {
                        var payableSpec = new AccountSpec(MERCHANT_SETTLEMENT_PAYABLE, as.merchantId(), currency);
                        var receivableSpec = new AccountSpec(MERCHANT_CLAWBACK_RECEIVABLE, as.merchantId(), currency);
                        unique.putIfAbsent(payableSpec.key(), payableSpec);
                        unique.putIfAbsent(receivableSpec.key(), receivableSpec);
                    }
                    if (distSpecs != null) {
                        for (AccountSpec spec : distSpecs) {
                            unique.putIfAbsent(spec.key(), spec);
                        }
                    }
                    return ledgerPort.ensureAccounts(scope, List.copyOf(unique.values()))
                            .map(accounts -> new PreparedRefundSettlement(
                                    as.merchantId(), plan, accounts, currency));
                });
    }
}
