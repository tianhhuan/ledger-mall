package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.ListOrdersQuery;
import io.ledgermall.core.command.PlaceOrderCommand;
import io.ledgermall.core.command.PreviewOrderCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.OrderPreviewResult;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.model.PayOrderDetail;
import io.ledgermall.core.model.PaymentCallbackResult;
import io.ledgermall.core.model.PlaceOrderResult;
import io.ledgermall.core.model.TimeoutCloseResult;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.DistributionHook;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallMetricsPort;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantDebtHook;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.OrderLifecycleHook;
import io.ledgermall.core.spi.OrderSplitStrategy;
import io.ledgermall.core.spi.PaymentGateway.PaymentInitiation;
import io.ledgermall.core.spi.PaymentGateway.RawPaymentCallback;
import io.ledgermall.core.spi.PaymentGateway.VerifiedPaymentCallback;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
import io.ledgermall.core.spi.PointsDeductionPort;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import io.ledgermall.core.spi.SeckillLuaPort;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.checked;
import static io.ledgermall.core.internal.MallSql.require;
import static io.ledgermall.core.internal.MallSql.requireNonBlank;
import static io.ledgermall.core.internal.OrderSupport.reconstructInitiation;

/**
 * Default reactive implementation of {@link OrderService} enforcing SPI-driven checkout,
 * deterministic lock ordering, out-of-transaction account provisioning, and rollback-before-reread idempotency.
 */
public final class DefaultOrderService implements OrderService {
    public static final String LEDGER_BALANCE_CHANNEL = "LEDGER_BALANCE";
    public static final String DEFAULT_PAY_CHANNEL = "MOCK_GATEWAY";
    public static final String DEFAULT_CURRENCY = "CNY";
    public static final String TOPIC_ORDER_TIMEOUT_CLOSE = "mall.order.timeout_close";
    public static final String TOPIC_ORDER_AUTO_CONFIRM = "mall.order.auto_confirm";
    public static final String TOPIC_ORDER_PAID = "mall.order.paid";
    public static final String TOPIC_ORDER_CLOSED = "mall.order.closed";
    public static final String TOPIC_ORDER_COMPLETED = "mall.order.completed";
    public static final String TOPIC_ORDER_AUTO_REVIEW = "mall.order.auto_review";
    public static final long DEFAULT_AUTO_REVIEW_SECONDS = 604_800L;

    private final Pool pool;
    private final SqlMerchantGuard merchantGuard;
    private final OrderRepository repository = new OrderRepository();
    private final OrderSupport support;
    private final OrderPricingPlanner pricingPlanner;
    private final OrderPlacementCoordinator placementCoordinator;
    private final OrderPaymentCoordinator paymentCoordinator;
    private final OrderCompletionCoordinator completionCoordinator;

    public DefaultOrderService(Pool pool,
                               InventoryService inventoryService,
                               MerchantScopePolicy scopePolicy,
                               GovernancePolicy governancePolicy,
                               OrderSplitStrategy orderSplitStrategy,
                               PromoAllocationStrategy promoAllocationStrategy,
                               SettlementStrategy settlementStrategy,
                               PaymentGatewayRegistry paymentGatewayRegistry,
                               MallLedgerPort ledgerPort,
                               MallOutboxPort outboxPort,
                               BizIdGenerator idGenerator) {
        this(pool, inventoryService, scopePolicy, governancePolicy, orderSplitStrategy,
                promoAllocationStrategy, settlementStrategy, paymentGatewayRegistry,
                ledgerPort, outboxPort, idGenerator, OrderLifecycleHook.NOOP);
    }

    public DefaultOrderService(Pool pool,
                               InventoryService inventoryService,
                               MerchantScopePolicy scopePolicy,
                               GovernancePolicy governancePolicy,
                               OrderSplitStrategy orderSplitStrategy,
                               PromoAllocationStrategy promoAllocationStrategy,
                               SettlementStrategy settlementStrategy,
                               PaymentGatewayRegistry paymentGatewayRegistry,
                               MallLedgerPort ledgerPort,
                               MallOutboxPort outboxPort,
                               BizIdGenerator idGenerator,
                               OrderLifecycleHook lifecycleHook) {
        this(pool, inventoryService, scopePolicy, governancePolicy, orderSplitStrategy,
                promoAllocationStrategy, settlementStrategy, paymentGatewayRegistry,
                ledgerPort, outboxPort, idGenerator, lifecycleHook, MerchantDebtHook.NOOP);
    }

    public DefaultOrderService(Pool pool,
                               InventoryService inventoryService,
                               MerchantScopePolicy scopePolicy,
                               GovernancePolicy governancePolicy,
                               OrderSplitStrategy orderSplitStrategy,
                               PromoAllocationStrategy promoAllocationStrategy,
                               SettlementStrategy settlementStrategy,
                               PaymentGatewayRegistry paymentGatewayRegistry,
                               MallLedgerPort ledgerPort,
                               MallOutboxPort outboxPort,
                               BizIdGenerator idGenerator,
                               OrderLifecycleHook lifecycleHook,
                               MerchantDebtHook merchantDebtHook) {
        this(pool, inventoryService, scopePolicy, governancePolicy, orderSplitStrategy,
                promoAllocationStrategy, settlementStrategy, paymentGatewayRegistry,
                ledgerPort, outboxPort, idGenerator, lifecycleHook, merchantDebtHook,
                DEFAULT_AUTO_REVIEW_SECONDS);
    }

    public DefaultOrderService(Pool pool,
                               InventoryService inventoryService,
                               MerchantScopePolicy scopePolicy,
                               GovernancePolicy governancePolicy,
                               OrderSplitStrategy orderSplitStrategy,
                               PromoAllocationStrategy promoAllocationStrategy,
                               SettlementStrategy settlementStrategy,
                               PaymentGatewayRegistry paymentGatewayRegistry,
                               MallLedgerPort ledgerPort,
                               MallOutboxPort outboxPort,
                               BizIdGenerator idGenerator,
                               OrderLifecycleHook lifecycleHook,
                               MerchantDebtHook merchantDebtHook,
                               long autoReviewSeconds) {
        this(pool, inventoryService, scopePolicy, governancePolicy, orderSplitStrategy,
                promoAllocationStrategy, settlementStrategy, paymentGatewayRegistry,
                ledgerPort, outboxPort, idGenerator, lifecycleHook, merchantDebtHook,
                autoReviewSeconds, PointsDeductionPort.NOOP, SeckillLuaPort.NOOP, DistributionHook.NOOP);
    }

    public DefaultOrderService(Pool pool,
                               InventoryService inventoryService,
                               MerchantScopePolicy scopePolicy,
                               GovernancePolicy governancePolicy,
                               OrderSplitStrategy orderSplitStrategy,
                               PromoAllocationStrategy promoAllocationStrategy,
                               SettlementStrategy settlementStrategy,
                               PaymentGatewayRegistry paymentGatewayRegistry,
                               MallLedgerPort ledgerPort,
                               MallOutboxPort outboxPort,
                               BizIdGenerator idGenerator,
                               OrderLifecycleHook lifecycleHook,
                               MerchantDebtHook merchantDebtHook,
                               long autoReviewSeconds,
                               PointsDeductionPort pointsDeductionPort,
                               SeckillLuaPort seckillLuaPort,
                               DistributionHook distributionHook) {
        this(pool, inventoryService, scopePolicy, governancePolicy, orderSplitStrategy,
                promoAllocationStrategy, settlementStrategy, paymentGatewayRegistry,
                ledgerPort, outboxPort, idGenerator, lifecycleHook, merchantDebtHook,
                autoReviewSeconds, pointsDeductionPort, seckillLuaPort, distributionHook,
                MallMetricsPort.NOOP);
    }

    public DefaultOrderService(Pool pool,
                               InventoryService inventoryService,
                               MerchantScopePolicy scopePolicy,
                               GovernancePolicy governancePolicy,
                               OrderSplitStrategy orderSplitStrategy,
                               PromoAllocationStrategy promoAllocationStrategy,
                               SettlementStrategy settlementStrategy,
                               PaymentGatewayRegistry paymentGatewayRegistry,
                               MallLedgerPort ledgerPort,
                               MallOutboxPort outboxPort,
                               BizIdGenerator idGenerator,
                               OrderLifecycleHook lifecycleHook,
                               MerchantDebtHook merchantDebtHook,
                               long autoReviewSeconds,
                               PointsDeductionPort pointsDeductionPort,
                               SeckillLuaPort seckillLuaPort,
                               DistributionHook distributionHook,
                               MallMetricsPort metricsPort) {
        this.pool = Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(inventoryService, "inventoryService");
        this.merchantGuard = new SqlMerchantGuard(Objects.requireNonNull(scopePolicy, "scopePolicy"));
        Objects.requireNonNull(governancePolicy, "governancePolicy");
        Objects.requireNonNull(orderSplitStrategy, "orderSplitStrategy");
        Objects.requireNonNull(promoAllocationStrategy, "promoAllocationStrategy");
        Objects.requireNonNull(settlementStrategy, "settlementStrategy");
        Objects.requireNonNull(paymentGatewayRegistry, "paymentGatewayRegistry");
        Objects.requireNonNull(ledgerPort, "ledgerPort");
        Objects.requireNonNull(outboxPort, "outboxPort");
        Objects.requireNonNull(idGenerator, "idGenerator");
        OrderLifecycleHook effLifecycle = lifecycleHook == null ? OrderLifecycleHook.NOOP : lifecycleHook;
        MerchantDebtHook effDebt = merchantDebtHook == null ? MerchantDebtHook.NOOP : merchantDebtHook;
        long effAutoReview = autoReviewSeconds > 0L ? autoReviewSeconds : DEFAULT_AUTO_REVIEW_SECONDS;
        PointsDeductionPort effPoints = pointsDeductionPort == null ? PointsDeductionPort.NOOP : pointsDeductionPort;
        SeckillLuaPort effSeckillLua = seckillLuaPort == null ? SeckillLuaPort.NOOP : seckillLuaPort;
        DistributionHook effDist = distributionHook == null ? DistributionHook.NOOP : distributionHook;
        MallMetricsPort effMetrics = metricsPort == null ? MallMetricsPort.NOOP : metricsPort;

        CouponRepository couponRepository = new CouponRepository();
        ShippingTemplateRepository shippingTemplateRepository = new ShippingTemplateRepository();
        AfterSaleRepository afterSaleRepository = new AfterSaleRepository();
        MemberAddressRepository addressRepository = new MemberAddressRepository();
        SeckillRepository seckillRepository = new SeckillRepository();
        GroupBuyRepository groupBuyRepository = new GroupBuyRepository();

        this.support = new OrderSupport(this.pool, this.repository, addressRepository, outboxPort);
        this.pricingPlanner = new OrderPricingPlanner(
                this.pool, governancePolicy, orderSplitStrategy, promoAllocationStrategy,
                effPoints, this.repository, couponRepository, shippingTemplateRepository,
                seckillRepository, groupBuyRepository, this.support);
        this.placementCoordinator = new OrderPlacementCoordinator(
                this.pool, inventoryService, paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator,
                effPoints, effSeckillLua, effMetrics, this.repository, seckillRepository,
                groupBuyRepository, this.pricingPlanner, this.support);
        this.paymentCoordinator = new OrderPaymentCoordinator(
                this.pool, inventoryService, settlementStrategy, paymentGatewayRegistry, ledgerPort, outboxPort,
                effPoints, effSeckillLua, effMetrics, this.repository, seckillRepository,
                groupBuyRepository, this.support);
        this.completionCoordinator = new OrderCompletionCoordinator(
                this.pool, settlementStrategy, ledgerPort, outboxPort, effLifecycle, effDebt,
                effAutoReview, effDist, this.repository, afterSaleRepository, this.support);
    }

    @Override
    public Future<OrderPreviewResult> previewOrder(MallScope scope, long memberId, PreviewOrderCommand command) {
        return pricingPlanner.previewOrder(scope, memberId, command);
    }

    @Override
    public Future<PlaceOrderResult> placeOrder(MallScope scope, long memberId, PlaceOrderCommand command) {
        return placementCoordinator.placeOrder(scope, memberId, command);
    }

    @Override
    public Future<PaymentCallbackResult> handlePaymentCallback(MallScope scope, String channel,
                                                               RawPaymentCallback rawCallback) {
        return paymentCoordinator.handlePaymentCallback(scope, channel, rawCallback);
    }

    @Override
    public Future<PaymentCallbackResult> captureVerifiedPayment(MallScope scope, String channel,
                                                                VerifiedPaymentCallback verified) {
        return paymentCoordinator.captureVerifiedPayment(scope, channel, verified);
    }

    @Override
    public Future<PayOrderDetail> getMemberPayOrder(MallScope scope, long memberId, String payOrderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedPayOrderNo = requireNonBlank(payOrderNo, "payOrderNo", 64);
            return support.loadPayOrderAndOrders(scope.tenantId(), normalizedPayOrderNo).map(loaded -> {
                PayOrder payOrder = loaded.payOrder();
                if (payOrder.memberId() != memberId) {
                    throw new MallException(
                            MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo",
                            "PayOrder not found: " + normalizedPayOrderNo);
                }
                PaymentInitiation initiation = reconstructInitiation(payOrder);
                return new PayOrderDetail(payOrder, loaded.orders(), initiation);
            });
        });
    }

    @Override
    public Future<List<PayOrder>> listExpiredUnpaidExternalPayOrders(MallScope scope, int limit) {
        return paymentCoordinator.listExpiredUnpaidExternalPayOrders(scope, limit);
    }

    @Override
    public Future<Void> touchPayOrderLastQueried(MallScope scope, long payOrderId) {
        return paymentCoordinator.touchPayOrderLastQueried(scope, payOrderId);
    }

    @Override
    public Future<PaymentCallbackResult> confirmBalancePayment(MallScope scope, long memberId, String payOrderNo) {
        return paymentCoordinator.confirmBalancePayment(scope, memberId, payOrderNo);
    }

    @Override
    public Future<PayOrder> cancelPayOrder(MallScope scope, long memberId, String payOrderNo) {
        return paymentCoordinator.cancelPayOrder(scope, memberId, payOrderNo);
    }

    @Override
    public Future<TimeoutCloseResult> timeoutClosePayOrder(MallScope scope, String payOrderNo) {
        return paymentCoordinator.timeoutClosePayOrder(scope, payOrderNo);
    }

    @Override
    public Future<OrderDetail> completeOrder(MallScope scope, long memberId, String orderNo) {
        return completionCoordinator.completeOrder(scope, memberId, orderNo);
    }

    @Override
    public Future<OrderDetail> completePickupOrder(MallScope scope, String orderNo, long credentialId,
                                                   long storeId, long staffId, String channel, Long previewId) {
        return completionCoordinator.completePickupOrder(scope, orderNo, credentialId,
                storeId, staffId, channel, previewId);
    }

    @Override
    public Future<Void> autoConfirmOrder(MallScope scope, String orderNo) {
        return completionCoordinator.autoConfirmOrder(scope, orderNo);
    }

    @Override
    public Future<PageResult<MallOrder>> listMemberOrders(MallScope scope, long memberId, ListOrdersQuery query) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(query != null, "query", "query is required");
            require(query.page() >= 1, "page", "page must be >= 1");
            require(query.pageSize() >= 1 && query.pageSize() <= 100, "pageSize", "pageSize must be between 1 and 100");
            return repository.listMemberOrders(pool, scope.tenantId(), memberId, query);
        });
    }

    @Override
    public Future<OrderDetail> getMemberOrder(MallScope scope, long memberId, String orderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);
            return repository.findOrderByNo(pool, scope.tenantId(), normalizedOrderNo).compose(order -> {
                if (order == null || order.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + normalizedOrderNo));
                }
                return support.loadOrderDetail(scope.tenantId(), order);
            });
        });
    }

    @Override
    public Future<PageResult<MallOrder>> listAdminOrders(MallScope scope, ListOrdersQuery query) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(query != null, "query", "query is required");
            require(query.page() >= 1, "page", "page must be >= 1");
            require(query.pageSize() >= 1 && query.pageSize() <= 100, "pageSize", "pageSize must be between 1 and 100");
            return merchantGuard.requireReadScope(scope).compose(resolved -> {
                if (query.merchantId() != null && !resolved.platformGlobalRead()
                        && !Objects.equals(resolved.scopedMerchantId(), query.merchantId())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                            "Cannot query orders of another merchant"));
                }
                return merchantGuard.merchantFilter(scope, "merchant_id")
                        .compose(filter -> repository.listAdminOrders(pool, scope.tenantId(), filter, query));
            });
        });
    }

    @Override
    public Future<OrderDetail> getAdminOrder(MallScope scope, String orderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);
            return merchantGuard.requireReadScope(scope).compose(resolved ->
                    repository.findOrderByNo(pool, scope.tenantId(), normalizedOrderNo).compose(order -> {
                        if (order == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + normalizedOrderNo));
                        }
                        if (!resolved.platformGlobalRead()
                                && !Objects.equals(resolved.scopedMerchantId(), order.merchantId())) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MERCHANT_SCOPE_DENIED, "orderNo",
                                    "Access denied for merchant " + order.merchantId()));
                        }
                        return support.loadOrderDetail(scope.tenantId(), order);
                    }));
        });
    }
}
