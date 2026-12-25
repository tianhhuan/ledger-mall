package io.ledgermall.core.service;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.ApplyAfterSaleCommand;
import io.ledgermall.core.command.ArbitrateAfterSaleCommand;
import io.ledgermall.core.command.ConfirmReturnReceiptCommand;
import io.ledgermall.core.command.EscalateAfterSaleCommand;
import io.ledgermall.core.command.ListAfterSalesQuery;
import io.ledgermall.core.command.ReviewAfterSaleCommand;
import io.ledgermall.core.command.SubmitReturnShipmentCommand;
import io.ledgermall.core.internal.DefaultAfterSaleService;
import io.ledgermall.core.internal.DefaultShipmentService;
import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.AfterSaleDetail;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.spi.DistributionHook;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallMetricsPort;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantDebtHook;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.OrderLifecycleHook;
import io.ledgermall.core.spi.PaymentGateway;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
import io.ledgermall.core.spi.PointsDeductionPort;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;

public interface AfterSaleService {
    String TOPIC_MERCHANT_TIMEOUT = "mall.after_sale.merchant_timeout";
    String TOPIC_AFTER_SALE_DECIDED = "mall.after_sale.decided";
    String TOPIC_AFTER_SALE_REFUNDED = "mall.after_sale.refunded";

    Future<AfterSaleDetail> apply(MallScope scope, long memberId, ApplyAfterSaleCommand command);

    Future<PageResult<AfterSale>> listMemberAfterSales(MallScope scope, long memberId, ListAfterSalesQuery query);

    Future<AfterSaleDetail> getMemberAfterSale(MallScope scope, long memberId, String afterSaleNo);

    Future<AfterSaleDetail> cancel(MallScope scope, long memberId, String afterSaleNo);

    Future<AfterSaleDetail> submitReturnShipment(MallScope scope, long memberId, String afterSaleNo,
                                                 SubmitReturnShipmentCommand command);

    Future<AfterSaleDetail> escalate(MallScope scope, long memberId, String afterSaleNo,
                                     EscalateAfterSaleCommand command);

    Future<PageResult<AfterSale>> listAdminAfterSales(MallScope scope, ListAfterSalesQuery query);

    Future<AfterSaleDetail> getAdminAfterSale(MallScope scope, String afterSaleNo);

    Future<AfterSaleDetail> merchantReview(MallScope scope, String afterSaleNo, ReviewAfterSaleCommand command);

    Future<AfterSaleDetail> confirmReturnReceipt(MallScope scope, String afterSaleNo,
                                                 ConfirmReturnReceiptCommand command);

    Future<AfterSaleDetail> arbitrate(MallScope scope, String afterSaleNo, ArbitrateAfterSaleCommand command);

    /**
     * Idempotently create (or replay) a system-driven full refund for an un-settled order
     * such as a failed group-buy. The returned after-sale is REFUNDING until executed.
     */
    Future<AfterSaleDetail> ensureSystemRefund(MallScope scope, long memberId, String orderNo,
                                               String reasonCode, String description,
                                               String idempotencyKey, boolean restockOnRefund);

    /**
     * Execute or converge an existing system refund after-sale (REFUNDING -> REFUNDED).
     */
    Future<AfterSaleDetail> executeSystemRefund(MallScope scope, String afterSaleNo);

    Future<AfterSaleDetail> retryRefund(MallScope scope, String afterSaleNo);

    Future<AfterSaleDetail> handleRefundCallback(MallScope scope, String channelCode,
                                                 PaymentGateway.VerifiedRefundCallback verified);

    Future<AfterSaleDetail> convergePendingRefund(MallScope scope, String afterSaleNo);

    Future<List<AfterSale>> listPendingRefundAfterSales(MallScope scope, int limit);

    Future<Void> handleMerchantTimeout(MallScope scope, String afterSaleNo);

    static AfterSaleService create(Pool pool,
                                   InventoryService inventoryService,
                                   MerchantScopePolicy scopePolicy,
                                   GovernancePolicy governancePolicy,
                                   SettlementStrategy settlementStrategy,
                                   PaymentGatewayRegistry paymentGatewayRegistry,
                                   MallLedgerPort ledgerPort,
                                   MallOutboxPort outboxPort,
                                   BizIdGenerator idGenerator,
                                   long merchantTimeoutOverrideSeconds) {
        return create(pool, inventoryService, scopePolicy, governancePolicy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator,
                merchantTimeoutOverrideSeconds, OrderLifecycleHook.NOOP,
                DefaultShipmentService.DEFAULT_AUTO_CONFIRM_SECONDS);
    }

    static AfterSaleService create(Pool pool,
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
        return create(pool, inventoryService, scopePolicy, governancePolicy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator,
                merchantTimeoutOverrideSeconds, lifecycleHook, autoConfirmSeconds, MerchantDebtHook.NOOP);
    }

    static AfterSaleService create(Pool pool,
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
        return create(pool, inventoryService, scopePolicy, governancePolicy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator,
                merchantTimeoutOverrideSeconds, lifecycleHook, autoConfirmSeconds, merchantDebtHook,
                PointsDeductionPort.NOOP, DistributionHook.NOOP);
    }

    static AfterSaleService create(Pool pool,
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
        return create(
                pool, inventoryService, scopePolicy, governancePolicy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator,
                merchantTimeoutOverrideSeconds, lifecycleHook, autoConfirmSeconds, merchantDebtHook,
                pointsDeductionPort, distributionHook, MallMetricsPort.NOOP);
    }

    static AfterSaleService create(Pool pool,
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
        return new DefaultAfterSaleService(
                pool, inventoryService, scopePolicy, governancePolicy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator,
                merchantTimeoutOverrideSeconds, lifecycleHook, autoConfirmSeconds, merchantDebtHook,
                pointsDeductionPort, distributionHook, metricsPort);
    }
}
