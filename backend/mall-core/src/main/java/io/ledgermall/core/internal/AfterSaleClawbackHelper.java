package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.internal.AfterSaleSupport.ClawbackHoldContext;
import io.ledgermall.core.internal.AfterSaleSupport.ClawbackSplit;
import io.ledgermall.core.internal.AfterSaleSupport.InsufficientClawbackBalanceSignal;
import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallLedgerPort.LedgerAccountBalance;
import io.ledgermall.core.spi.MallLedgerPort.LedgerHoldRequest;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;

import static io.ledgermall.core.internal.AfterSaleSupport.CLAWBACK_HOLD_BIZ_TYPE;
import static io.ledgermall.core.internal.AfterSaleSupport.CLAWBACK_HOLD_EXPIRES_AT;
import static io.ledgermall.core.internal.AfterSaleSupport.CLAWBACK_HOLD_IDEM_PREFIX;
import static io.ledgermall.core.internal.AfterSaleSupport.DEFAULT_CURRENCY;
import static io.ledgermall.core.internal.AfterSaleSupport.MERCHANT_CLAWBACK_RECEIVABLE;
import static io.ledgermall.core.internal.AfterSaleSupport.MERCHANT_SETTLEMENT_PAYABLE;

/**
 * Package-private helper for merchant clawback hold pre-reservation, arbitration advance split,
 * proportional override commission calculation, and post-rollback balance error enrichment.
 */
final class AfterSaleClawbackHelper {

    private final Pool pool;
    private final SettlementStrategy settlementStrategy;
    private final MallLedgerPort ledgerPort;
    private final OrderRepository orderRepository;
    private final AfterSaleRepository repository;

    AfterSaleClawbackHelper(Pool pool,
                             SettlementStrategy settlementStrategy,
                             MallLedgerPort ledgerPort,
                             OrderRepository orderRepository,
                             AfterSaleRepository repository) {
        this.pool = pool;
        this.settlementStrategy = settlementStrategy;
        this.ledgerPort = ledgerPort;
        this.orderRepository = orderRepository;
        this.repository = repository;
    }

    Future<ClawbackHoldContext> prepareClawbackHoldContext(MallScope scope, String afterSaleNo) {
        String tenantId = scope.tenantId();
        return repository.findByNo(pool, tenantId, afterSaleNo).compose(as -> {
            if (as == null || as.merchantId() == 1L) {
                return Future.succeededFuture(new ClawbackHoldContext(
                        as == null ? null : as.merchantId(), DEFAULT_CURRENCY, Map.of()));
            }
            return orderRepository.findPayOrderByNo(pool, tenantId, as.payOrderNo()).compose(payOrder -> {
                String currency = payOrder != null ? payOrder.currency() : DEFAULT_CURRENCY;
                return ledgerPort.ensureAccounts(scope, List.of(
                                new AccountSpec(MERCHANT_SETTLEMENT_PAYABLE, as.merchantId(), currency),
                                new AccountSpec(MERCHANT_CLAWBACK_RECEIVABLE, as.merchantId(), currency)))
                        .map(accounts -> new ClawbackHoldContext(as.merchantId(), currency, accounts));
            });
        });
    }

    Future<ClawbackSplit> reserveMerchantClawbackHoldIfNeeded(SqlConnection conn, MallScope scope, AfterSale as,
                                                               ClawbackHoldContext holdCtx,
                                                               boolean allowAdvance) {
        String tenantId = scope.tenantId();
        return orderRepository.lockOrderByNo(conn, tenantId, as.orderNo()).compose(order -> {
            if (order == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + as.orderNo()));
            }
            boolean orderSettled = order.status() == OrderStatus.COMPLETED;
            if (!orderSettled || as.merchantId() == 1L) {
                return Future.succeededFuture(new ClawbackSplit(0L, 0L, false));
            }
            long platformPromoBear = as.refundPlatformPromoCents();
            if (as.refundBuyerCents() == 0L && platformPromoBear == 0L) {
                return Future.succeededFuture(new ClawbackSplit(0L, 0L, false));
            }
            return computeOverrideCommission(conn, tenantId, as, order, true).compose(overrideComm -> {
                long refundGross = Math.addExact(as.refundBuyerCents(), platformPromoBear);
                long commission = overrideComm == null ? 0L : overrideComm;
                long clawbackCents = Math.max(0L, refundGross - commission);
                if (clawbackCents <= 0L) {
                    return Future.succeededFuture(new ClawbackSplit(0L, 0L, false));
                }
                boolean advanceMode = allowAdvance && settlementStrategy.allowArbitrationClawbackAdvance();
                if (!advanceMode) {
                    return holdAmountForClawback(conn, scope, as, holdCtx, clawbackCents)
                            .map(held -> new ClawbackSplit(held, 0L, false));
                }
                AccountSpec merchantAccount = new AccountSpec(
                        MERCHANT_SETTLEMENT_PAYABLE, as.merchantId(), holdCtx.currency());
                return ledgerPort.getAccountBalanceWithConnection(conn, scope, merchantAccount)
                        .compose(bal -> {
                            long avail = Math.max(0L, bal.availableBalanceCents());
                            long payableDeduct = Math.min(avail, clawbackCents);
                            long receivableAdvance = clawbackCents - payableDeduct;
                            Future<Long> holdFuture = payableDeduct > 0L
                                    ? holdAmountForClawback(conn, scope, as, holdCtx, payableDeduct)
                                    : Future.succeededFuture(0L);
                            return holdFuture.map(held -> new ClawbackSplit(payableDeduct, receivableAdvance, true));
                        });
            });
        });
    }

    Future<Long> holdAmountForClawback(SqlConnection conn, MallScope scope, AfterSale as,
                                       ClawbackHoldContext holdCtx, long holdAmountCents) {
        if (holdAmountCents <= 0L) {
            return Future.succeededFuture(0L);
        }
        AccountSpec merchantAccount = new AccountSpec(
                MERCHANT_SETTLEMENT_PAYABLE, as.merchantId(), holdCtx.currency());
        var holdReq = new LedgerHoldRequest(
                CLAWBACK_HOLD_IDEM_PREFIX + as.afterSaleNo(),
                merchantAccount,
                holdAmountCents,
                CLAWBACK_HOLD_EXPIRES_AT,
                CLAWBACK_HOLD_BIZ_TYPE,
                as.afterSaleNo(),
                "After-sale clawback hold " + as.afterSaleNo());
        return ledgerPort.holdWithConnection(conn, scope, holdReq, holdCtx.resolvedAccounts())
                .recover(cause -> {
                    if (cause instanceof MallException mall && mall.code() == MallErrorCode.INSUFFICIENT_BALANCE) {
                        return Future.failedFuture(new InsufficientClawbackBalanceSignal(
                                as.merchantId(), holdCtx.currency(), holdAmountCents, as.afterSaleNo()));
                    }
                    return Future.failedFuture(cause);
                })
                .map(holdAmountCents);
    }

    <T> Future<T> enrichInsufficientBalanceAfterRollback(MallScope scope, Throwable cause) {
        if (cause instanceof InsufficientClawbackBalanceSignal sig) {
            return ledgerPort.getAccountBalance(scope,
                            new AccountSpec(MERCHANT_SETTLEMENT_PAYABLE, sig.merchantId(), sig.currency()))
                    .recover(ignored -> Future.succeededFuture(new LedgerAccountBalance(0L, 0L, 0L)))
                    .compose(bal -> Future.failedFuture(new MallException(
                            MallErrorCode.INSUFFICIENT_BALANCE,
                            "merchantBalance",
                            String.format(
                                    "Merchant %d has insufficient available settlement balance for refund clawback: "
                                            + "available=%d cents, required=%d cents (afterSaleNo=%s)",
                                    sig.merchantId(),
                                    bal.availableBalanceCents(),
                                    sig.requiredClawbackCents(),
                                    sig.afterSaleNo()))));
        }
        return Future.failedFuture(cause);
    }

    Future<Long> computeOverrideCommission(SqlClient client, String tenantId, AfterSale as, MallOrder order,
                                           boolean orderSettled) {
        if (!orderSettled) {
            return Future.succeededFuture(null);
        }
        long remainingCommission = Math.max(0L, order.settledCommissionCents() - order.refundedCommissionCents());
        if (Math.addExact(order.refundedAmountCents(), as.refundBuyerCents()) == order.payableAmountCents()) {
            return Future.succeededFuture(remainingCommission);
        }
        return repository.sumPreSettlementRefundBuyer(client, tenantId, order.id()).map(preSettledBuyer -> {
            long settledGrossBase = (order.payableAmountCents() - preSettledBuyer)
                    + order.settledPlatformPromoCents();
            long refundGross = Math.addExact(as.refundBuyerCents(), as.refundPlatformPromoCents());
            if (settledGrossBase <= 0L || refundGross <= 0L) {
                return 0L;
            }
            long prop = BigInteger.valueOf(order.settledCommissionCents())
                    .multiply(BigInteger.valueOf(refundGross))
                    .divide(BigInteger.valueOf(settledGrossBase))
                    .longValueExact();
            return Math.min(prop, remainingCommission);
        });
    }
}
