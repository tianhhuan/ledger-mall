package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.ApplyAfterSaleCommand;
import io.ledgermall.core.command.ArbitrateAfterSaleCommand;
import io.ledgermall.core.command.ConfirmReturnReceiptCommand;
import io.ledgermall.core.command.EscalateAfterSaleCommand;
import io.ledgermall.core.command.ListAfterSalesQuery;
import io.ledgermall.core.command.ReviewAfterSaleCommand;
import io.ledgermall.core.command.SubmitReturnShipmentCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.AfterSaleDetail;
import io.ledgermall.core.model.AfterSaleStatus;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.DistributionHook;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallMetricsPort;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantDebtHook;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.OrderLifecycleHook;
import io.ledgermall.core.spi.PaymentGateway.VerifiedRefundCallback;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
import io.ledgermall.core.spi.PointsDeductionPort;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.checked;
import static io.ledgermall.core.internal.MallSql.require;
import static io.ledgermall.core.internal.MallSql.requireNonBlank;

public final class DefaultAfterSaleService implements AfterSaleService {

    private final Pool pool;
    private final SqlMerchantGuard merchantGuard;
    private final OrderRepository orderRepository = new OrderRepository();
    private final AfterSaleRepository repository = new AfterSaleRepository();
    private final AfterSaleSupport support;
    private final AfterSaleApplyCoordinator applyCoordinator;
    private final AfterSaleRefundExecutor refundExecutor;
    private final AfterSaleStateTransitions stateTransitions;
    private final MallMetricsPort metricsPort;

    public DefaultAfterSaleService(Pool pool,
                                   InventoryService inventoryService,
                                   MerchantScopePolicy scopePolicy,
                                   GovernancePolicy governancePolicy,
                                   SettlementStrategy settlementStrategy,
                                   PaymentGatewayRegistry paymentGatewayRegistry,
                                   MallLedgerPort ledgerPort,
                                   MallOutboxPort outboxPort,
                                   BizIdGenerator idGenerator,
                                   long merchantTimeoutOverrideSeconds) {
        this(pool, inventoryService, scopePolicy, governancePolicy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator,
                merchantTimeoutOverrideSeconds, OrderLifecycleHook.NOOP,
                DefaultShipmentService.DEFAULT_AUTO_CONFIRM_SECONDS);
    }

    public DefaultAfterSaleService(Pool pool,
                                   InventoryService inventoryService,
                                   MerchantScopePolicy scopePolicy,
                                   GovernancePolicy governancePolicy,
                                   SettlementStrategy settlementStrategy,
                                   PaymentGatewayRegistry paymentGatewayRegistry,
                                   MallLedgerPort ledgerPort,
                                   MallOutboxPort outboxPort,
                                   BizIdGenerator idGenerator,
                                   long merchantTimeoutOverrideSeconds,
                                   OrderLifecycleHook lifecycleHook,
                                   long autoConfirmSeconds) {
        this(pool, inventoryService, scopePolicy, governancePolicy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator,
                merchantTimeoutOverrideSeconds, lifecycleHook, autoConfirmSeconds, MerchantDebtHook.NOOP);
    }

    public DefaultAfterSaleService(Pool pool,
                                   InventoryService inventoryService,
                                   MerchantScopePolicy scopePolicy,
                                   GovernancePolicy governancePolicy,
                                   SettlementStrategy settlementStrategy,
                                   PaymentGatewayRegistry paymentGatewayRegistry,
                                   MallLedgerPort ledgerPort,
                                   MallOutboxPort outboxPort,
                                   BizIdGenerator idGenerator,
                                   long merchantTimeoutOverrideSeconds,
                                   OrderLifecycleHook lifecycleHook,
                                   long autoConfirmSeconds,
                                   MerchantDebtHook merchantDebtHook) {
        this(pool, inventoryService, scopePolicy, governancePolicy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator,
                merchantTimeoutOverrideSeconds, lifecycleHook, autoConfirmSeconds, merchantDebtHook,
                PointsDeductionPort.NOOP, DistributionHook.NOOP);
    }

    public DefaultAfterSaleService(Pool pool,
                                   InventoryService inventoryService,
                                   MerchantScopePolicy scopePolicy,
                                   GovernancePolicy governancePolicy,
                                   SettlementStrategy settlementStrategy,
                                   PaymentGatewayRegistry paymentGatewayRegistry,
                                   MallLedgerPort ledgerPort,
                                   MallOutboxPort outboxPort,
                                   BizIdGenerator idGenerator,
                                   long merchantTimeoutOverrideSeconds,
                                   OrderLifecycleHook lifecycleHook,
                                   long autoConfirmSeconds,
                                   MerchantDebtHook merchantDebtHook,
                                   PointsDeductionPort pointsDeductionPort,
                                   DistributionHook distributionHook) {
        this(pool, inventoryService, scopePolicy, governancePolicy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator,
                merchantTimeoutOverrideSeconds, lifecycleHook, autoConfirmSeconds, merchantDebtHook,
                pointsDeductionPort, distributionHook, MallMetricsPort.NOOP);
    }

    public DefaultAfterSaleService(Pool pool,
                                   InventoryService inventoryService,
                                   MerchantScopePolicy scopePolicy,
                                   GovernancePolicy governancePolicy,
                                   SettlementStrategy settlementStrategy,
                                   PaymentGatewayRegistry paymentGatewayRegistry,
                                   MallLedgerPort ledgerPort,
                                   MallOutboxPort outboxPort,
                                   BizIdGenerator idGenerator,
                                   long merchantTimeoutOverrideSeconds,
                                   OrderLifecycleHook lifecycleHook,
                                   long autoConfirmSeconds,
                                   MerchantDebtHook merchantDebtHook,
                                   PointsDeductionPort pointsDeductionPort,
                                   DistributionHook distributionHook,
                                   MallMetricsPort metricsPort) {
        this.pool = Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(inventoryService, "inventoryService");
        Objects.requireNonNull(scopePolicy, "scopePolicy");
        this.merchantGuard = new SqlMerchantGuard(scopePolicy);
        Objects.requireNonNull(governancePolicy, "governancePolicy");
        Objects.requireNonNull(settlementStrategy, "settlementStrategy");
        Objects.requireNonNull(paymentGatewayRegistry, "paymentGatewayRegistry");
        Objects.requireNonNull(ledgerPort, "ledgerPort");
        Objects.requireNonNull(outboxPort, "outboxPort");
        Objects.requireNonNull(idGenerator, "idGenerator");
        long effTimeoutOverride = Math.max(0L, merchantTimeoutOverrideSeconds);
        OrderLifecycleHook effLifecycle = lifecycleHook == null ? OrderLifecycleHook.NOOP : lifecycleHook;
        long effAutoConfirm = autoConfirmSeconds > 0L
                ? autoConfirmSeconds : DefaultShipmentService.DEFAULT_AUTO_CONFIRM_SECONDS;
        MerchantDebtHook effDebt = merchantDebtHook == null ? MerchantDebtHook.NOOP : merchantDebtHook;
        PointsDeductionPort effPoints = pointsDeductionPort == null ? PointsDeductionPort.NOOP : pointsDeductionPort;
        DistributionHook effDist = distributionHook == null ? DistributionHook.NOOP : distributionHook;
        this.metricsPort = metricsPort == null ? MallMetricsPort.NOOP : metricsPort;

        this.support = new AfterSaleSupport(
                this.orderRepository, this.repository, outboxPort, effDist, effAutoConfirm);
        this.applyCoordinator = new AfterSaleApplyCoordinator(
                this.pool, governancePolicy, outboxPort, idGenerator, effTimeoutOverride,
                this.orderRepository, this.repository, this.support);
        AfterSaleClawbackHelper clawbackHelper = new AfterSaleClawbackHelper(
                this.pool, settlementStrategy, ledgerPort, this.orderRepository, this.repository);
        AfterSaleStage3Executor stage3Executor = new AfterSaleStage3Executor(
                this.pool, inventoryService, ledgerPort, outboxPort, effLifecycle, effDebt,
                effPoints, effDist, this.orderRepository, this.repository, this.support);
        this.refundExecutor = new AfterSaleRefundExecutor(
                this.pool, this.merchantGuard, settlementStrategy, paymentGatewayRegistry, ledgerPort,
                effDist, this.orderRepository, this.repository, this.support, clawbackHelper, stage3Executor);
        this.stateTransitions = new AfterSaleStateTransitions(
                this.pool, scopePolicy, this.merchantGuard, governancePolicy,
                this.repository, this.support, clawbackHelper, this.refundExecutor);
    }

    @Override
    public Future<AfterSaleDetail> apply(MallScope scope, long memberId, ApplyAfterSaleCommand command) {
        return applyCoordinator.apply(scope, memberId, command)
                .onSuccess(detail -> {
                    if (!detail.idempotentReplay()) {
                        metricsPort.recordAfterSaleCreated();
                    }
                });
    }

    @Override
    public Future<PageResult<AfterSale>> listMemberAfterSales(MallScope scope, long memberId,
                                                              ListAfterSalesQuery query) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            validateQuery(query);
            return repository.listMemberAfterSales(pool, scope.tenantId(), memberId, query);
        });
    }

    @Override
    public Future<AfterSaleDetail> getMemberAfterSale(MallScope scope, long memberId, String afterSaleNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            return repository.findByNo(pool, scope.tenantId(), normalizedNo).compose(as -> {
                if (as == null || as.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                            "After-sale not found: " + normalizedNo));
                }
                return support.loadDetail(pool, scope.tenantId(), as, false);
            });
        });
    }

    @Override
    public Future<AfterSaleDetail> cancel(MallScope scope, long memberId, String afterSaleNo) {
        return stateTransitions.cancel(scope, memberId, afterSaleNo);
    }

    @Override
    public Future<AfterSaleDetail> submitReturnShipment(MallScope scope, long memberId, String afterSaleNo,
                                                        SubmitReturnShipmentCommand command) {
        return stateTransitions.submitReturnShipment(scope, memberId, afterSaleNo, command);
    }

    @Override
    public Future<AfterSaleDetail> escalate(MallScope scope, long memberId, String afterSaleNo,
                                            EscalateAfterSaleCommand command) {
        return stateTransitions.escalate(scope, memberId, afterSaleNo, command);
    }

    @Override
    public Future<PageResult<AfterSale>> listAdminAfterSales(MallScope scope, ListAfterSalesQuery query) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            validateQuery(query);
            return merchantGuard.requireReadScope(scope).compose(resolved -> {
                if (query.merchantId() != null && !resolved.platformGlobalRead()
                        && !Objects.equals(resolved.scopedMerchantId(), query.merchantId())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                            "Cannot query after-sales of another merchant"));
                }
                return merchantGuard.merchantFilter(scope, "merchant_id")
                        .compose(filter -> repository.listAdminAfterSales(pool, scope.tenantId(), filter, query));
            });
        });
    }

    @Override
    public Future<AfterSaleDetail> getAdminAfterSale(MallScope scope, String afterSaleNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            return merchantGuard.requireReadScope(scope).compose(resolved ->
                    repository.findByNo(pool, scope.tenantId(), normalizedNo).compose(as -> {
                        if (as == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                                    "After-sale not found: " + normalizedNo));
                        }
                        if (!resolved.platformGlobalRead()
                                && !Objects.equals(resolved.scopedMerchantId(), as.merchantId())) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MERCHANT_SCOPE_DENIED, "afterSaleNo",
                                    "Access denied for merchant " + as.merchantId()));
                        }
                        return support.loadDetail(pool, scope.tenantId(), as, false);
                    }));
        });
    }

    @Override
    public Future<AfterSaleDetail> merchantReview(MallScope scope, String afterSaleNo,
                                                  ReviewAfterSaleCommand command) {
        return stateTransitions.merchantReview(scope, afterSaleNo, command);
    }

    @Override
    public Future<AfterSaleDetail> confirmReturnReceipt(MallScope scope, String afterSaleNo,
                                                        ConfirmReturnReceiptCommand command) {
        return stateTransitions.confirmReturnReceipt(scope, afterSaleNo, command);
    }

    @Override
    public Future<AfterSaleDetail> arbitrate(MallScope scope, String afterSaleNo, ArbitrateAfterSaleCommand command) {
        return stateTransitions.arbitrate(scope, afterSaleNo, command)
                .onSuccess(detail -> {
                    if (detail.afterSale() != null && detail.afterSale().receivableAdvanceFlag()) {
                        metricsPort.recordAfterSaleArbitrationAdvance();
                    }
                });
    }

    @Override
    public Future<AfterSaleDetail> ensureSystemRefund(MallScope scope, long memberId, String orderNo,
                                                      String reasonCode, String description,
                                                      String idempotencyKey, boolean restockOnRefund) {
        return applyCoordinator.applySystemRefund(
                scope, memberId, orderNo, reasonCode, description, idempotencyKey, restockOnRefund);
    }

    @Override
    public Future<AfterSaleDetail> executeSystemRefund(MallScope scope, String afterSaleNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            return repository.findByNo(pool, scope.tenantId(), normalizedNo).compose(as -> {
                if (as == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                            "After-sale not found: " + normalizedNo));
                }
                if (as.status() == AfterSaleStatus.REFUNDED) {
                    return support.loadDetail(pool, scope.tenantId(), as, false);
                }
                if (as.status() != AfterSaleStatus.REFUNDING) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                            "System refund requires REFUNDING status; current=" + as.status()));
                }
                return refundExecutor.executeRefundStages2And3(scope, normalizedNo);
            });
        });
    }

    @Override
    public Future<AfterSaleDetail> retryRefund(MallScope scope, String afterSaleNo) {
        return refundExecutor.retryRefund(scope, afterSaleNo);
    }

    @Override
    public Future<AfterSaleDetail> handleRefundCallback(MallScope scope, String channelCode,
                                                        VerifiedRefundCallback verified) {
        return refundExecutor.handleRefundCallback(scope, channelCode, verified);
    }

    @Override
    public Future<AfterSaleDetail> convergePendingRefund(MallScope scope, String afterSaleNo) {
        return refundExecutor.convergePendingRefund(scope, afterSaleNo);
    }

    @Override
    public Future<List<AfterSale>> listPendingRefundAfterSales(MallScope scope, int limit) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            int safeLimit = Math.max(1, Math.min(200, limit));
            return repository.listPendingRefundAfterSales(pool, scope.tenantId(), safeLimit);
        });
    }

    @Override
    public Future<Void> handleMerchantTimeout(MallScope scope, String afterSaleNo) {
        return stateTransitions.handleMerchantTimeout(scope, afterSaleNo);
    }

    private static void validateQuery(ListAfterSalesQuery query) {
        require(query != null, "query", "query is required");
        require(query.page() >= 1, "page", "page must be >= 1");
        require(query.pageSize() >= 1 && query.pageSize() <= 100, "pageSize",
                "pageSize must be between 1 and 100");
    }
}
