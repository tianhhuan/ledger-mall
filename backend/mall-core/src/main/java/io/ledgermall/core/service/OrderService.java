package io.ledgermall.core.service;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.ListOrdersQuery;
import io.ledgermall.core.command.PlaceOrderCommand;
import io.ledgermall.core.command.PreviewOrderCommand;
import io.ledgermall.core.internal.DefaultOrderService;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.model.OrderPreviewResult;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.model.PayOrderDetail;
import io.ledgermall.core.model.PaymentCallbackResult;
import io.ledgermall.core.model.PlaceOrderResult;
import io.ledgermall.core.model.TimeoutCloseResult;
import io.ledgermall.core.spi.DistributionHook;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallMetricsPort;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantDebtHook;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.OrderLifecycleHook;
import io.ledgermall.core.spi.OrderSplitStrategy;
import io.ledgermall.core.spi.PaymentGateway;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
import io.ledgermall.core.spi.PointsDeductionPort;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import io.ledgermall.core.spi.SeckillLuaPort;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;

/**
 * Three-tier order orchestration, payment capture, cancellation/timeout close, and settlement service contract.
 */
public interface OrderService {
    Future<OrderPreviewResult> previewOrder(MallScope scope, long memberId, PreviewOrderCommand command);

    Future<PlaceOrderResult> placeOrder(MallScope scope, long memberId, PlaceOrderCommand command);

    Future<PaymentCallbackResult> handlePaymentCallback(MallScope scope, String channel,
                                                        PaymentGateway.RawPaymentCallback rawCallback);

    Future<PaymentCallbackResult> captureVerifiedPayment(MallScope scope, String channel,
                                                         PaymentGateway.VerifiedPaymentCallback verified);

    Future<PayOrderDetail> getMemberPayOrder(MallScope scope, long memberId, String payOrderNo);

    Future<List<PayOrder>> listExpiredUnpaidExternalPayOrders(MallScope scope, int limit);

    Future<Void> touchPayOrderLastQueried(MallScope scope, long payOrderId);

    Future<PaymentCallbackResult> confirmBalancePayment(MallScope scope, long memberId, String payOrderNo);

    Future<PayOrder> cancelPayOrder(MallScope scope, long memberId, String payOrderNo);

    Future<TimeoutCloseResult> timeoutClosePayOrder(MallScope scope, String payOrderNo);

    Future<OrderDetail> completeOrder(MallScope scope, long memberId, String orderNo);

    Future<OrderDetail> completePickupOrder(MallScope scope, String orderNo, long credentialId,
                                            long storeId, long staffId, String channel, Long previewId);

    Future<Void> autoConfirmOrder(MallScope scope, String orderNo);

    Future<PageResult<MallOrder>> listMemberOrders(MallScope scope, long memberId, ListOrdersQuery query);

    Future<OrderDetail> getMemberOrder(MallScope scope, long memberId, String orderNo);

    Future<PageResult<MallOrder>> listAdminOrders(MallScope scope, ListOrdersQuery query);

    Future<OrderDetail> getAdminOrder(MallScope scope, String orderNo);

    static OrderService create(Pool pool,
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
        return create(pool, inventoryService, scopePolicy, governancePolicy,
                orderSplitStrategy, promoAllocationStrategy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator, OrderLifecycleHook.NOOP);
    }

    static OrderService create(Pool pool,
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
        return create(pool, inventoryService, scopePolicy, governancePolicy,
                orderSplitStrategy, promoAllocationStrategy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator, lifecycleHook,
                MerchantDebtHook.NOOP);
    }

    static OrderService create(Pool pool,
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
        return create(pool, inventoryService, scopePolicy, governancePolicy,
                orderSplitStrategy, promoAllocationStrategy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator, lifecycleHook,
                merchantDebtHook, DefaultOrderService.DEFAULT_AUTO_REVIEW_SECONDS);
    }

    static OrderService create(Pool pool,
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
        return create(pool, inventoryService, scopePolicy, governancePolicy,
                orderSplitStrategy, promoAllocationStrategy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator, lifecycleHook,
                merchantDebtHook, autoReviewSeconds, PointsDeductionPort.NOOP,
                SeckillLuaPort.NOOP, DistributionHook.NOOP);
    }

    static OrderService create(Pool pool,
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
        return create(pool, inventoryService, scopePolicy, governancePolicy,
                orderSplitStrategy, promoAllocationStrategy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator, lifecycleHook,
                merchantDebtHook, autoReviewSeconds, pointsDeductionPort, seckillLuaPort,
                distributionHook, MallMetricsPort.NOOP);
    }

    static OrderService create(Pool pool,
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
        return new DefaultOrderService(
                pool, inventoryService, scopePolicy, governancePolicy,
                orderSplitStrategy, promoAllocationStrategy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator, lifecycleHook,
                merchantDebtHook, autoReviewSeconds, pointsDeductionPort, seckillLuaPort,
                distributionHook, metricsPort);
    }
}
