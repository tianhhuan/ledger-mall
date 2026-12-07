package io.ledgermall.extension;

import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.CartService;
import io.ledgermall.core.service.CategoryService;
import io.ledgermall.core.service.CouponService;
import io.ledgermall.core.service.DistributionService;
import io.ledgermall.core.service.ExpressCarrierService;
import io.ledgermall.core.service.FavoriteService;
import io.ledgermall.core.service.GuaranteeCatalogService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.LogisticsService;
import io.ledgermall.core.service.MallAnalyticsService;
import io.ledgermall.core.service.MediaService;
import io.ledgermall.core.service.MemberAddressService;
import io.ledgermall.core.service.MemberService;
import io.ledgermall.core.service.NotificationService;
import io.ledgermall.core.service.NotificationTemplateService;
import io.ledgermall.core.service.OpsConfigService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.ProductReviewService;
import io.ledgermall.core.service.ProductService;
import io.ledgermall.core.service.RegionService;
import io.ledgermall.core.service.SeckillService;
import io.ledgermall.core.service.ShipmentService;
import io.ledgermall.core.service.ShippingTemplateService;
import io.vertx.core.Future;
import io.vertx.ext.web.RoutingContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

final class MallHttpHandlers {
    private final MallMemberProfileHandlers memberProfileHandlers;
    private final MallMemberCatalogHandlers memberCatalogHandlers;
    private final MallTradeHandlers tradeHandlers;
    private final MallMarketingOpsHandlers marketingOpsHandlers;
    private final MallNotificationHandlers notificationHandlers;
    private final MallMetricsService metricsService;

    MallHttpHandlers(MemberService memberService,
                     CategoryService categoryService,
                     ProductService productService,
                     InventoryService inventoryService,
                     CartService cartService,
                     CouponService couponService,
                     OrderService orderService,
                     ShippingTemplateService shippingTemplateService,
                     ShipmentService shipmentService,
                     AfterSaleService afterSaleService,
                     MallOpsReconcileService opsReconcileService,
                     MallChannelOpsService channelOpsService,
                     MallPaymentCompensatorService compensatorService,
                     RegionService regionService,
                     MemberAddressService memberAddressService,
                     ExpressCarrierService expressCarrierService,
                     LogisticsService logisticsService,
                     FavoriteService favoriteService,
                     MediaService mediaService,
                     GuaranteeCatalogService guaranteeCatalogService,
                     ProductReviewService productReviewService,
                     MallAnalyticsService analyticsService,
                     SeckillService seckillService,
                     DistributionService distributionService,
                     OpsConfigService opsConfigService,
                     MallMetricsService metricsService,
                     MallOutboxOpsService outboxOpsService,
                     NotificationService notificationService,
                     NotificationTemplateService notificationTemplateService,
                     MallNotificationDeliveryOpsService notificationDeliveryOpsService,
                     MallRealmAuthenticator authenticator) {
        this.metricsService = metricsService;
        this.memberProfileHandlers = new MallMemberProfileHandlers(
                memberService,
                regionService,
                memberAddressService,
                expressCarrierService,
                favoriteService,
                mediaService,
                authenticator);
        this.memberCatalogHandlers = new MallMemberCatalogHandlers(
                categoryService,
                productService,
                inventoryService,
                guaranteeCatalogService,
                productReviewService);
        this.tradeHandlers = new MallTradeHandlers(
                cartService,
                orderService,
                shippingTemplateService,
                shipmentService,
                afterSaleService,
                logisticsService);
        this.marketingOpsHandlers = new MallMarketingOpsHandlers(
                couponService,
                opsReconcileService,
                channelOpsService,
                compensatorService,
                analyticsService,
                seckillService,
                distributionService,
                opsConfigService,
                metricsService,
                outboxOpsService);
        this.notificationHandlers = new MallNotificationHandlers(
                notificationService, notificationTemplateService, notificationDeliveryOpsService);
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        Map<String, Function<RoutingContext, Future<?>>> operations = new LinkedHashMap<>();
        operations.putAll(memberProfileHandlers.handlers());
        operations.putAll(memberCatalogHandlers.handlers());
        operations.putAll(tradeHandlers.handlers());
        operations.putAll(marketingOpsHandlers.handlers());
        operations.putAll(notificationHandlers.handlers());
        return operations.entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> ctx -> {
                    long startedNanos = System.nanoTime();
                    if (metricsService != null) {
                        ctx.addEndHandler(end -> {
                            int status = end.failed() || !ctx.response().ended()
                                    ? 499
                                    : ctx.response().getStatusCode();
                            metricsService.recordHttpRequest(entry.getKey(), status, System.nanoTime() - startedNanos);
                        });
                    }
                    return Future.succeededFuture(ctx)
                            .compose(req -> entry.getValue().apply(req).map(val -> (Object) val))
                            .recover(MallHttpSupport::mapFailure);
                }));
    }

    public static Throwable mapThrowable(Throwable failure) {
        return MallHttpSupport.mapThrowable(failure);
    }
}
