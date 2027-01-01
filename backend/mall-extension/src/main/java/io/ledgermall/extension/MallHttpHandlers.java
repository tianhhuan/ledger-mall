package io.ledgermall.extension;

import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.CartService;
import io.ledgermall.core.service.CategoryService;
import io.ledgermall.core.service.CouponService;
import io.ledgermall.core.service.DistributionService;
import io.ledgermall.core.service.ExpressCarrierService;
import io.ledgermall.core.service.FavoriteService;
import io.ledgermall.core.service.GuaranteeCatalogService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.InvoiceService;
import io.ledgermall.core.service.LogisticsService;
import io.ledgermall.core.service.MallAnalyticsService;
import io.ledgermall.core.service.MediaService;
import io.ledgermall.core.service.MemberAddressService;
import io.ledgermall.core.service.MemberOAuthService;
import io.ledgermall.core.service.MemberService;
import io.ledgermall.core.service.NotificationService;
import io.ledgermall.core.service.NotificationTemplateService;
import io.ledgermall.core.service.OpsConfigService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.PickupService;
import io.ledgermall.core.service.ProductReviewService;
import io.ledgermall.core.service.ProductService;
import io.ledgermall.core.service.RegionService;
import io.ledgermall.core.service.GroupBuyService;
import io.ledgermall.core.service.SeckillService;
import io.ledgermall.core.service.ShipmentService;
import io.ledgermall.core.service.ShippingTemplateService;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.ext.web.RoutingContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

final class MallHttpHandlers {
    private final MallMemberProfileHandlers memberProfileHandlers;
    private final MallMemberSegmentHandlers memberSegmentHandlers;
    private final MallArticleHandlers articles;
    private final MallLayoutHandlers layouts;
    private final MallMemberCouponGrantHandlers memberCouponGrantHandlers;
    private final MallMemberCatalogHandlers memberCatalogHandlers;
    private final MallTradeHandlers tradeHandlers;
    private final MallMarketingOpsHandlers marketingOpsHandlers;
    private final MallNotificationHandlers notificationHandlers;
    private final MallRiskHandlers riskHandlers;
    private final MallInvoiceHandlers invoiceHandlers;
    private final MallPickupHandlers pickupHandlers;
    private final MallMemberOAuthHandlers memberOAuthHandlers;
    private final MallMetricsService metricsService;
    private final MallRateLimiter rateLimiter;
    private final MallRiskService riskService;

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
                     GroupBuyService groupBuyService,
                     DistributionService distributionService,
                     OpsConfigService opsConfigService,
                     MallMetricsService metricsService,
                     MallOutboxOpsService outboxOpsService,
                     NotificationService notificationService,
                     NotificationTemplateService notificationTemplateService,
                     MallNotificationDeliveryOpsService notificationDeliveryOpsService,
                     MallRealmAuthenticator authenticator,
                     MallRateLimiter rateLimiter,
                     MallCaptchaService captchaService,
                     MallRiskService riskService,
                     MallSearchRebuildService searchRebuildService,
                     InvoiceService invoiceService,
                     MemberOAuthService memberOAuthService,
                     WechatOAuthClient wechatOAuthClient,
                     PickupService pickupService,
                     io.vertx.redis.client.Redis redis,
                     String redisPrefix,
                     Pool pool,
                     Vertx vertx) {
        this.metricsService = metricsService;
        this.rateLimiter = rateLimiter;
        this.riskService = riskService;
        this.memberProfileHandlers = new MallMemberProfileHandlers(
                memberService,
                regionService,
                memberAddressService,
                expressCarrierService,
                favoriteService,
                mediaService,
                authenticator,
                captchaService,
                riskService);
        this.memberCatalogHandlers = new MallMemberCatalogHandlers(
                categoryService,
                productService,
                inventoryService,
                guaranteeCatalogService,
                productReviewService,
                searchRebuildService);
        this.tradeHandlers = new MallTradeHandlers(
                cartService,
                orderService,
                shippingTemplateService,
                shipmentService,
                afterSaleService,
                logisticsService,
                memberOAuthService);
        this.marketingOpsHandlers = new MallMarketingOpsHandlers(
                couponService,
                opsReconcileService,
                channelOpsService,
                compensatorService,
                analyticsService,
                seckillService,
                groupBuyService,
                distributionService,
                opsConfigService,
                metricsService,
                outboxOpsService,
                captchaService,
                riskService,
                authenticator);
        this.notificationHandlers = new MallNotificationHandlers(
                notificationService, notificationTemplateService, notificationDeliveryOpsService);
        this.riskHandlers = new MallRiskHandlers(captchaService, riskService, rateLimiter);
        this.invoiceHandlers = new MallInvoiceHandlers(invoiceService);
        this.pickupHandlers = new MallPickupHandlers(pickupService);
        this.memberOAuthHandlers = new MallMemberOAuthHandlers(
                memberOAuthService, wechatOAuthClient, authenticator, redis, redisPrefix);
        this.memberSegmentHandlers = new MallMemberSegmentHandlers(pool);
        this.articles = new MallArticleHandlers(pool);
        this.layouts = new MallLayoutHandlers(pool, redis, redisPrefix);
        this.memberCouponGrantHandlers = new MallMemberCouponGrantHandlers(pool, vertx, couponService);
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        Map<String, Function<RoutingContext, Future<?>>> operations = new LinkedHashMap<>();
        operations.putAll(memberProfileHandlers.handlers());
        operations.putAll(memberSegmentHandlers.handlers());
        operations.putAll(articles.handlers());
        operations.putAll(layouts.handlers());
        operations.putAll(memberCouponGrantHandlers.handlers());
        operations.putAll(memberCatalogHandlers.handlers());
        operations.putAll(tradeHandlers.handlers());
        operations.putAll(marketingOpsHandlers.handlers());
        operations.putAll(notificationHandlers.handlers());
        operations.putAll(riskHandlers.handlers());
        operations.putAll(invoiceHandlers.handlers());
        operations.putAll(memberOAuthHandlers.handlers());
        operations.putAll(pickupHandlers.handlers());
        return operations.entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> ctx -> {
                    String operationId = entry.getKey();
                    long startedNanos = System.nanoTime();
                    if (metricsService != null) {
                        ctx.addEndHandler(end -> {
                            int status = end.failed() || !ctx.response().ended()
                                    ? 499
                                    : ctx.response().getStatusCode();
                            metricsService.recordHttpRequest(operationId, status, System.nanoTime() - startedNanos);
                        });
                    }
                    return checkRiskAndRateLimit(ctx, operationId)
                            .compose(ignored -> entry.getValue().apply(ctx).map(val -> (Object) val))
                            .recover(failure -> {
                                if (failure instanceof MallRateLimiter.RateLimitExceededException rateEx) {
                                    ctx.response().putHeader("Retry-After", Long.toString(rateEx.retryAfterSeconds()));
                                    return Future.failedFuture(rateEx.toApiException());
                                }
                                return MallHttpSupport.mapFailure(failure);
                            });
                }));
    }

    private Future<Void> checkRiskAndRateLimit(RoutingContext ctx, String operationId) {
        boolean isAdminOp = operationId.startsWith("mallAdmin")
                || operationId.startsWith("mallMerchant")
                || "mallListMembers".equals(operationId)
                || "mallUpdateMemberStatus".equals(operationId);
        if (isAdminOp) {
            return Future.succeededFuture();
        }
        String clientIp = resolveClientIp(ctx);
        AuthPrincipal principal = ctx.get("principal");
        String memberId = (principal instanceof MallPrincipal mp) ? Long.toString(mp.id()) : null;
        JsonObject body = MallHttpSupport.body(ctx);
        String mobile = body == null ? null : body.getString("mobile");
        String tenantId = MallHttpSupport.resolveTenant(ctx, principal);
        String accountKey = memberId != null ? memberId : mobile;

        Future<Void> riskCheck = riskService == null
                ? Future.succeededFuture()
                : riskService.checkBlocked(tenantId, clientIp, mobile, memberId);
        if (rateLimiter == null) {
            return riskCheck;
        }
        return riskCheck.compose(ignored -> rateLimiter.checkAndConsume(operationId, clientIp, accountKey));
    }

    static String resolveClientIp(RoutingContext ctx) {
        String remoteIp = ctx.request().remoteAddress() == null
                ? null
                : ctx.request().remoteAddress().hostAddress();
        return resolveClientIp(
                remoteIp,
                ctx.request().getHeader("X-Forwarded-For"),
                ctx.request().getHeader("X-Real-IP"));
    }

    static String resolveClientIp(String remoteIp, String forwardedFor, String realIp) {
        String peer = remoteIp == null || remoteIp.isBlank() ? null : remoteIp.strip();
        if (peer != null && !isTrustedProxyAddress(peer)) {
            return peer;
        }
        if (forwardedFor != null && !forwardedFor.isBlank()) {
            String[] parts = forwardedFor.split(",");
            String firstNonBlank = null;
            for (int i = parts.length - 1; i >= 0; i--) {
                String hop = parts[i].strip();
                if (hop.isEmpty()) {
                    continue;
                }
                if (firstNonBlank == null) {
                    firstNonBlank = hop;
                }
                if (!isTrustedProxyAddress(hop)) {
                    return hop;
                }
            }
            // All hops are private/loopback (e.g. local proxy chain or integration test)
            for (String part : parts) {
                String hop = part.strip();
                if (!hop.isEmpty()) {
                    return hop;
                }
            }
            if (firstNonBlank != null) {
                return firstNonBlank;
            }
        }
        if (realIp != null && !realIp.isBlank()) {
            return realIp.strip();
        }
        return peer == null ? "unknown" : peer;
    }

    private static boolean isTrustedProxyAddress(String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        String normalized = ip.strip();
        if (normalized.equals("::1") || normalized.equals("0:0:0:0:0:0:0:1") || normalized.startsWith("127.")) {
            return true;
        }
        if (normalized.startsWith("10.") || normalized.startsWith("192.168.")) {
            return true;
        }
        if (normalized.startsWith("172.")) {
            String[] octets = normalized.split("\\.");
            if (octets.length == 4) {
                try {
                    int second = Integer.parseInt(octets[1]);
                    if (second >= 16 && second <= 31) {
                        return true;
                    }
                } catch (NumberFormatException ignored) {
                    return false;
                }
            }
        }
        String lower = normalized.toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("fc") || lower.startsWith("fd") || lower.startsWith("fe80:");
    }

    public static Throwable mapThrowable(Throwable failure) {
        return MallHttpSupport.mapThrowable(failure);
    }
}
