package io.ledgermall.b2b2c;

import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.CouponService;
import io.ledgermall.core.service.GuaranteeCatalogService;
import io.ledgermall.core.service.GroupBuyService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.InvoiceService;
import io.ledgermall.core.service.LogisticsService;
import io.ledgermall.core.service.MallAnalyticsService;
import io.ledgermall.core.service.MediaService;
import io.ledgermall.core.service.NotificationService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.PickupService;
import io.ledgermall.core.service.ProductReviewService;
import io.ledgermall.core.service.ProductService;
import io.ledgermall.core.service.SeckillService;
import io.ledgermall.core.service.ShipmentService;
import io.ledgermall.core.service.ShippingTemplateService;
import io.ledgermall.core.spi.GovernancePolicy;
import io.vertx.core.Future;
import io.vertx.ext.web.RoutingContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.Objects;
import java.util.stream.Collectors;

final class B2b2cHttpHandlers {
    private final B2b2cMerchantOnboardingHandlers onboardingHandlers;
    private final B2b2cMerchantTradeHandlers tradeHandlers;
    private final B2b2cFinanceHandlers financeHandlers;
    private final B2b2cNotificationHandlers notificationHandlers;
    private final B2b2cInvoiceHandlers invoiceHandlers;
    private final B2b2cLayoutHandlers layoutHandlers;
    private final B2b2cPickupHandlers pickupHandlers;

    B2b2cHttpHandlers(MerchantOnboardingService onboardingService,
                      MerchantPortalAuthService portalAuthService,
                      MerchantSettlementService settlementService,
                      MerchantWithdrawalService withdrawalService,
                      MerchantPayoutAccountService payoutAccountService,
                      MerchantCategoryCommissionService categoryCommissionService,
                      B2b2cSettlementBatchService settlementBatchService,
                      B2b2cMerchantDebtService merchantDebtService,
                      MerchantDepositService depositService,
                      MerchantShopCategoryService shopCategoryService,
                      GovernancePolicy governancePolicy,
                      ProductService productService,
                      InventoryService inventoryService,
                      ShippingTemplateService shippingTemplateService,
                      CouponService couponService,
                      OrderService orderService,
                      ShipmentService shipmentService,
                      AfterSaleService afterSaleService,
                      LogisticsService logisticsService,
                      MediaService mediaService,
                      GuaranteeCatalogService guaranteeCatalogService,
                      ProductReviewService productReviewService,
                      MallAnalyticsService analyticsService,
                      SeckillService seckillService,
                      GroupBuyService groupBuyService,
                      NotificationService notificationService,
                      InvoiceService invoiceService,
                      B2b2cLayoutHandlers layoutHandlers,
                      PickupService pickupService) {
        this.onboardingHandlers = new B2b2cMerchantOnboardingHandlers(
                onboardingService,
                portalAuthService,
                depositService,
                shopCategoryService,
                mediaService,
                guaranteeCatalogService,
                productReviewService);
        this.tradeHandlers = new B2b2cMerchantTradeHandlers(
                governancePolicy,
                productService,
                inventoryService,
                shippingTemplateService,
                couponService,
                orderService,
                shipmentService,
                afterSaleService,
                logisticsService,
                seckillService,
                groupBuyService);
        this.financeHandlers = new B2b2cFinanceHandlers(
                settlementService,
                withdrawalService,
                payoutAccountService,
                categoryCommissionService,
                settlementBatchService,
                merchantDebtService,
                analyticsService);
        this.notificationHandlers = new B2b2cNotificationHandlers(notificationService);
        this.invoiceHandlers = new B2b2cInvoiceHandlers(invoiceService);
        this.layoutHandlers = Objects.requireNonNull(layoutHandlers, "layoutHandlers");
        this.pickupHandlers = new B2b2cPickupHandlers(pickupService);
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        Map<String, Function<RoutingContext, Future<?>>> operations = new LinkedHashMap<>();
        operations.putAll(onboardingHandlers.handlers());
        operations.putAll(tradeHandlers.handlers());
        operations.putAll(financeHandlers.handlers());
        operations.putAll(notificationHandlers.handlers());
        operations.putAll(invoiceHandlers.handlers());
        operations.putAll(layoutHandlers.handlers());
        operations.putAll(pickupHandlers.handlers());
        return operations.entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> ctx -> Future.succeededFuture(ctx)
                        .compose(req -> entry.getValue().apply(req).map(val -> (Object) val))
                        .recover(B2b2cHttpSupport::mapFailure)));
    }
}
