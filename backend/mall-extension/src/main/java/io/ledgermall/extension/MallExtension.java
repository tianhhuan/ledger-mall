package io.ledgermall.extension;

import io.adminplatform.api.AdminExtension;
import io.adminplatform.api.ExtensionContext;
import io.adminplatform.api.ModuleDescriptor;
import io.adminplatform.api.OutboxPublishRequest;
import io.adminplatform.infra.BizIdGenerator;
import io.adminplatform.persistence.OutboxRepository;
import io.ledger.core.LedgerFacade;
import io.ledgermall.channels.AlipayRsa2Gateway;
import io.ledgermall.channels.PaymentChannelConfigLoader;
import io.ledgermall.channels.PaymentChannelConfigLoader.AlipayConfig;
import io.ledgermall.channels.PaymentChannelConfigLoader.WechatPayConfig;
import io.ledgermall.channels.WechatPayV3Gateway;
import io.ledgermall.channels.WechatShippingClient;
import io.ledgermall.core.internal.DefaultInAppNotificationChannelSender;
import io.ledgermall.core.internal.DefaultOrderService;
import io.ledgermall.core.internal.DefaultShipmentService;
import io.ledgermall.core.internal.ProductSearchSupport;
import io.ledgermall.core.internal.ProductSearchSyncPublisher;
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
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.DistributionHook;
import io.ledgermall.core.spi.ElectronicInvoiceGateway;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.LogisticsTrackingPort;
import io.ledgermall.core.spi.MallCachePort;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallMetricsPort;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.NotificationChannelSender;
import io.ledgermall.core.spi.MerchantDebtHook;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.ObjectStoragePort;
import io.ledgermall.core.spi.OrderLifecycleHook;
import io.ledgermall.core.spi.OrderSplitStrategy;
import io.ledgermall.core.spi.PasswordHasher;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
import io.ledgermall.core.spi.PayoutCompensatorHook;
import io.ledgermall.core.spi.PointsDeductionPort;
import io.ledgermall.core.spi.ProductSearchPort;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import io.ledgermall.core.spi.SeckillLuaPort;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.redis.client.Redis;
import io.vertx.sqlclient.Pool;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.mindrot.jbcrypt.BCrypt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LedgerGate extension bridging mall-core domain services and SPIs to HTTP, security, ledger, and outbox infrastructure.
 */
public final class MallExtension implements AdminExtension {
    private static final Logger LOG = LoggerFactory.getLogger(MallExtension.class);
    private static final String MALL_JWT_SECRET_KEY = "APP_MODULE_MALL_JWT_SECRET";
    private static final String BASE_JWT_SECRET_KEY = "APP_JWT_SECRET";
    private static final String REDIS_PREFIX_KEY = "REDIS_KEY_PREFIX";
    private static final String BCRYPT_COST_KEY = "APP_MODULE_MALL_BCRYPT_COST";
    private static final String JWT_TTL_SECONDS_KEY = "APP_MODULE_MALL_JWT_TTL_SECONDS";
    private static final String PAYMENT_SECRET_KEY = "APP_MODULE_MALL_PAYMENT_SECRET";
    private static final String LEDGER_CODE_KEY = "APP_MODULE_MALL_LEDGER_CODE";
    private static final String AFTER_SALE_TIMEOUT_OVERRIDE_KEY =
            "APP_MODULE_MALL_AFTER_SALE_TIMEOUT_OVERRIDE_SECONDS";
    private static final String AUTO_CONFIRM_SECONDS_KEY = "APP_MODULE_MALL_AUTO_CONFIRM_SECONDS";
    private static final String AUTO_REVIEW_SECONDS_KEY = "APP_MODULE_MALL_AUTO_REVIEW_SECONDS";
    private static final String DISTRIBUTION_FREEZE_OVERRIDE_KEY =
            "APP_MODULE_MALL_DISTRIBUTION_FREEZE_OVERRIDE_SECONDS";
    private static final String OPS_RECONCILE_ENABLED_KEY = "APP_MODULE_MALL_OPS_RECONCILE_ENABLED";
    private static final String OPS_RECONCILE_INTERVAL_SECONDS_KEY =
            "APP_MODULE_MALL_OPS_RECONCILE_INTERVAL_SECONDS";
    private static final String PAYMENT_COMPENSATE_ENABLED_KEY = "APP_MODULE_MALL_PAYMENT_COMPENSATE_ENABLED";
    private static final String PAYMENT_COMPENSATE_INTERVAL_SECONDS_KEY =
            "APP_MODULE_MALL_PAYMENT_COMPENSATE_INTERVAL_SECONDS";
    private static final String NOTIFICATION_RETRY_ENABLED_KEY =
            "APP_MODULE_MALL_NOTIFICATION_RETRY_ENABLED";
    private static final String NOTIFICATION_RETRY_INTERVAL_SECONDS_KEY =
            "APP_MODULE_MALL_NOTIFICATION_RETRY_INTERVAL_SECONDS";
    private static final String S3_ENDPOINT_KEY = "APP_MODULE_MALL_S3_ENDPOINT";
    private static final String S3_BUCKET_KEY = "APP_MODULE_MALL_S3_BUCKET";
    private static final String S3_REGION_KEY = "APP_MODULE_MALL_S3_REGION";
    private static final String S3_ACCESS_KEY_KEY = "APP_MODULE_MALL_S3_ACCESS_KEY";
    private static final String S3_SECRET_KEY_KEY = "APP_MODULE_MALL_S3_SECRET_KEY";
    private static final String S3_PUBLIC_BASE_URL_KEY = "APP_MODULE_MALL_S3_PUBLIC_BASE_URL";
    private static final String S3_PATH_STYLE_KEY = "APP_MODULE_MALL_S3_PATH_STYLE";
    private static final String LOGISTICS_ENDPOINT_KEY = "APP_MODULE_MALL_LOGISTICS_ENDPOINT";
    private static final String LOGISTICS_API_KEY_KEY = "APP_MODULE_MALL_LOGISTICS_API_KEY";
    private static final String LOGISTICS_CUSTOMER_KEY = "APP_MODULE_MALL_LOGISTICS_CUSTOMER";
    private static final String LOGISTICS_CACHE_TTL_SECONDS_KEY = "APP_MODULE_MALL_LOGISTICS_CACHE_TTL_SECONDS";
    private static final String METRICS_ENABLED_KEY = "APP_MODULE_MALL_METRICS_ENABLED";
    private static final String METRICS_TOKEN_KEY = "APP_MODULE_MALL_METRICS_TOKEN";
    private static final String METRICS_BASIC_AUTH_KEY = "APP_MODULE_MALL_METRICS_BASIC_AUTH";
    private static final String METRICS_ALLOW_INTERNAL_KEY = "APP_MODULE_MALL_METRICS_ALLOW_INTERNAL";
    private static final String RATE_LIMIT_ENABLED_KEY = "APP_MODULE_MALL_RATE_LIMIT_ENABLED";
    private static final String SEARCH_ENGINE_KEY = "SEARCH_ENGINE";
    private static final String SEARCH_ENGINE_ALT_KEY = "APP_MODULE_MALL_SEARCH_ENGINE";
    private static final String MEILISEARCH_URL_KEY = "MEILISEARCH_URL";
    private static final String MEILISEARCH_URL_ALT_KEY = "APP_MODULE_MALL_MEILISEARCH_URL";
    private static final String MEILISEARCH_API_KEY = "MEILISEARCH_API_KEY";
    private static final String MEILISEARCH_API_KEY_ALT = "APP_MODULE_MALL_MEILISEARCH_API_KEY";
    private static final String MEILISEARCH_INDEX_KEY = "MEILISEARCH_INDEX_NAME";
    private static final String MEILISEARCH_INDEX_ALT_KEY = "APP_MODULE_MALL_MEILISEARCH_INDEX_NAME";
    private static final String MEILISEARCH_TIMEOUT_MS_KEY = "MEILISEARCH_TIMEOUT_MS";

    private MallHttpHandlers httpHandlers;
    private MallOpsReconcileService opsReconcileService;
    private MallPaymentCompensatorService compensatorService;
    private MallWebhookRoutes webhookRoutes;
    private MallMediaRoutes mediaRoutes;
    private MallMetricsService metricsService;
    private MallNotificationDeliveryOpsService notificationDeliveryOpsService;

    @Override
    public ModuleDescriptor descriptor() {
        return new ModuleDescriptor("mall", "LedgerMall Core", "0.1.0",
                "Multi-channel e-commerce core extension", List.of("core", "ledger"));
    }

    @Override
    public int order() {
        return 200;
    }

    @Override
    public List<String> contractResources() {
        return List.of("META-INF/contracts/mall-core.json");
    }

    @Override
    public void registerServices(ExtensionContext context) {
        Vertx vertx = context.requireService(Vertx.class);
        Pool pool = context.requireService(Pool.class);
        Redis redis = context.requireService(Redis.class);
        OutboxRepository outboxRepository = context.requireService(OutboxRepository.class);
        LedgerFacade ledgerFacade = context.getService(LedgerFacade.class)
                .orElseThrow(() -> new IllegalStateException(
                        "LedgerFacade is required; enable LedgerAdminExtension (APP_LEDGER_EXTENSION_ENABLED=true)"));

        int bcryptCost = context.setting(BCRYPT_COST_KEY)
                .map(Integer::parseInt)
                .orElse(10);
        if (bcryptCost < 4 || bcryptCost > 15) {
            throw new IllegalArgumentException(BCRYPT_COST_KEY + " must be between 4 and 15");
        }
        PasswordHasher passwordHasher = new BCryptPasswordHasher(vertx, bcryptCost);
        context.registerService(PasswordHasher.class, passwordHasher);

        MallOutboxPort outboxPort = (conn, topic, bizKey, payloadJson, availableAt) ->
                outboxRepository.append(conn, new OutboxPublishRequest(
                        topic, bizKey, new JsonObject(payloadJson), availableAt,
                        OutboxPublishRequest.DEFAULT_MAX_RETRIES, null));
        context.registerService(MallOutboxPort.class, outboxPort);

        String ledgerCodeOverride = resolveSetting(context, LEDGER_CODE_KEY);
        MallLedgerPort ledgerPort = new LedgerGateMallLedgerPort(ledgerFacade, ledgerCodeOverride);
        context.registerService(MallLedgerPort.class, ledgerPort);

        String paymentSecret = resolveSetting(context, PAYMENT_SECRET_KEY);
        var mockGateway = new MockPaymentGateway(paymentSecret);
        WechatPayConfig wechatConfig = PaymentChannelConfigLoader.loadWechatConfig(k -> resolveSetting(context, k));
        AlipayConfig alipayConfig = PaymentChannelConfigLoader.loadAlipayConfig(k -> resolveSetting(context, k));
        context.registerService(WechatPayConfig.class, wechatConfig);
        context.registerService(AlipayConfig.class, alipayConfig);
        var wechatGateway = new WechatPayV3Gateway(vertx, wechatConfig);
        var alipayGateway = new AlipayRsa2Gateway(vertx, alipayConfig);
        PaymentGatewayRegistry paymentGatewayRegistry = PaymentGatewayRegistry.of(
                List.of(mockGateway, wechatGateway, alipayGateway));
        context.registerService(PaymentGatewayRegistry.class, paymentGatewayRegistry);

        String mallJwtSecret = resolveSetting(context, MALL_JWT_SECRET_KEY);
        String baseJwtSecret = resolveSetting(context, BASE_JWT_SECRET_KEY);
        String redisPrefix = context.setting(REDIS_PREFIX_KEY).orElse("admin-platform:");
        int jwtTtlSeconds = context.setting(JWT_TTL_SECONDS_KEY)
                .map(Integer::parseInt)
                .orElse(28_800);

        var authenticator = new MallRealmAuthenticator(redis, redisPrefix, mallJwtSecret, baseJwtSecret, jwtTtlSeconds);
        context.registerAuthenticator(authenticator);
        context.registerService(MallRealmAuthenticator.class, authenticator);

        MerchantScopePolicy scopePolicy = context.requireService(MerchantScopePolicy.class);
        OrderSplitStrategy orderSplitStrategy = context.requireService(OrderSplitStrategy.class);
        PromoAllocationStrategy promoAllocationStrategy = context.requireService(PromoAllocationStrategy.class);
        SettlementStrategy settlementStrategy = context.requireService(SettlementStrategy.class);
        GovernancePolicy governancePolicy = context.requireService(GovernancePolicy.class);
        OrderLifecycleHook lifecycleHook = context.getService(OrderLifecycleHook.class)
                .orElse(OrderLifecycleHook.NOOP);
        MerchantDebtHook merchantDebtHook = context.getService(MerchantDebtHook.class)
                .orElse(MerchantDebtHook.NOOP);

        var merchantGuard = new SqlMerchantGuard(scopePolicy);
        context.registerService(SqlMerchantGuard.class, merchantGuard);

        var idGenerator = new BizIdGenerator();
        context.registerService(BizIdGenerator.class, idGenerator);

        var memberService = MemberService.create(pool, passwordHasher, idGenerator);
        context.registerService(MemberService.class, memberService);

        var memberOAuthService = MemberOAuthService.create(pool, passwordHasher, idGenerator);
        context.registerService(MemberOAuthService.class, memberOAuthService);

        var categoryService = CategoryService.create(pool);
        context.registerService(CategoryService.class, categoryService);

        var searchSupport = new ProductSearchSupport(pool);
        context.registerService(ProductSearchSupport.class, searchSupport);
        var mysqlSearchPort = new MysqlFallbackProductSearchPort(searchSupport);
        String searchEngine = firstNonBlank(
                resolveSetting(context, SEARCH_ENGINE_KEY),
                resolveSetting(context, SEARCH_ENGINE_ALT_KEY),
                ProductSearchPort.ENGINE_MYSQL).toUpperCase();
        String meiliUrl = firstNonBlank(
                resolveSetting(context, MEILISEARCH_URL_KEY),
                resolveSetting(context, MEILISEARCH_URL_ALT_KEY),
                "");
        String meiliApiKey = firstNonBlank(
                resolveSetting(context, MEILISEARCH_API_KEY),
                resolveSetting(context, MEILISEARCH_API_KEY_ALT),
                "");
        String meiliIndex = firstNonBlank(
                resolveSetting(context, MEILISEARCH_INDEX_KEY),
                resolveSetting(context, MEILISEARCH_INDEX_ALT_KEY),
                "mall_spus");
        int meiliTimeoutMs = (int) parsePositiveLongSetting(context, MEILISEARCH_TIMEOUT_MS_KEY, 3_000L);

        ProductSearchPort productSearchPort;
        if (ProductSearchPort.ENGINE_MEILISEARCH.equals(searchEngine) && !meiliUrl.isBlank()) {
            var meiliConfig = new MeilisearchProductSearchPort.MeilisearchConfig(
                    meiliUrl, meiliApiKey, meiliIndex, meiliTimeoutMs);
            productSearchPort = new MeilisearchProductSearchPort(vertx, meiliConfig, mysqlSearchPort, searchSupport);
        } else {
            if (ProductSearchPort.ENGINE_MEILISEARCH.equals(searchEngine)) {
                LOG.warn("SEARCH_ENGINE=MEILISEARCH requested but MEILISEARCH_URL is blank; falling back to MYSQL");
            }
            productSearchPort = mysqlSearchPort;
        }
        context.registerService(ProductSearchPort.class, productSearchPort);

        var productService = ProductService.create(
                pool, scopePolicy, governancePolicy, outboxPort, productSearchPort);
        context.registerService(ProductService.class, productService);

        var inventoryService = InventoryService.create(pool, scopePolicy);
        context.registerService(InventoryService.class, inventoryService);

        var cartService = CartService.create(pool);
        context.registerService(CartService.class, cartService);

        var couponService = CouponService.create(pool, scopePolicy, idGenerator);
        context.registerService(CouponService.class, couponService);

        PointsDeductionPort pointsDeductionPort = context.getService(PointsDeductionPort.class)
                .orElse(PointsDeductionPort.NOOP);
        SeckillLuaPort seckillLuaPort = new RedisSeckillLuaPort(redis, redisPrefix);
        context.registerService(SeckillLuaPort.class, seckillLuaPort);

        long distFreezeOverrideSeconds = 0L;
        String distFreezeRaw = resolveSetting(context, DISTRIBUTION_FREEZE_OVERRIDE_KEY);
        if (distFreezeRaw != null && !distFreezeRaw.isBlank()) {
            long parsed = Long.parseLong(distFreezeRaw.strip());
            if (parsed > 0L) {
                distFreezeOverrideSeconds = parsed;
            }
        }
        var distributionService = DistributionService.create(
                pool, ledgerPort, outboxPort, idGenerator, distFreezeOverrideSeconds);
        context.registerService(DistributionService.class, distributionService);
        context.registerService(DistributionHook.class, distributionService);

        var metricsConfig = new MallMetricsService.MetricsConfig(
                parseBooleanSetting(context, METRICS_ENABLED_KEY, true),
                resolveSetting(context, METRICS_TOKEN_KEY),
                resolveSetting(context, METRICS_BASIC_AUTH_KEY),
                parseBooleanSetting(context, METRICS_ALLOW_INTERNAL_KEY, true));
        var metrics = new MallMetricsService(pool, metricsConfig);
        context.registerService(MallMetricsService.class, metrics);
        context.registerService(MallMetricsPort.class, metrics);

        var outboxOpsService = new MallOutboxOpsService(pool);
        context.registerService(MallOutboxOpsService.class, outboxOpsService);

        long autoReviewSeconds = parsePositiveLongSetting(
                context, AUTO_REVIEW_SECONDS_KEY, DefaultOrderService.DEFAULT_AUTO_REVIEW_SECONDS);
        var orderService = OrderService.create(
                pool, inventoryService, scopePolicy, governancePolicy,
                orderSplitStrategy, promoAllocationStrategy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator, lifecycleHook,
                merchantDebtHook, autoReviewSeconds, pointsDeductionPort, seckillLuaPort,
                distributionService, metrics);
        context.registerService(OrderService.class, orderService);

        var seckillService = SeckillService.create(pool, scopePolicy, seckillLuaPort, orderService, metrics);
        context.registerService(SeckillService.class, seckillService);

        var opsConfigService = OpsConfigService.create(pool);
        context.registerService(OpsConfigService.class, opsConfigService);

        var shippingTemplateService = ShippingTemplateService.create(pool, scopePolicy);
        context.registerService(ShippingTemplateService.class, shippingTemplateService);

        long autoConfirmSeconds = parsePositiveLongSetting(
                context, AUTO_CONFIRM_SECONDS_KEY, DefaultShipmentService.DEFAULT_AUTO_CONFIRM_SECONDS);
        var shipmentService = ShipmentService.create(
                pool, scopePolicy, outboxPort, idGenerator, autoConfirmSeconds);
        context.registerService(ShipmentService.class, shipmentService);

        long afterSaleTimeoutOverrideSeconds = 0L;
        String timeoutOverrideRaw = resolveSetting(context, AFTER_SALE_TIMEOUT_OVERRIDE_KEY);
        if (timeoutOverrideRaw != null && !timeoutOverrideRaw.isBlank()) {
            long parsed = Long.parseLong(timeoutOverrideRaw.strip());
            if (parsed > 0L) {
                afterSaleTimeoutOverrideSeconds = parsed;
            }
        }
        var afterSaleService = AfterSaleService.create(
                pool, inventoryService, scopePolicy, governancePolicy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator,
                afterSaleTimeoutOverrideSeconds, lifecycleHook, autoConfirmSeconds, merchantDebtHook,
                pointsDeductionPort, distributionService, metrics);
        context.registerService(AfterSaleService.class, afterSaleService);
        var groupBuyService = GroupBuyService.create(
                pool, scopePolicy, orderService, afterSaleService, outboxPort);
        context.registerService(GroupBuyService.class, groupBuyService);

        boolean reconcileEnabled = parseBooleanSetting(context, OPS_RECONCILE_ENABLED_KEY, true);
        long reconcileIntervalSeconds = parsePositiveLongSetting(
                context, OPS_RECONCILE_INTERVAL_SECONDS_KEY, 3_600L);
        String effectiveLedgerCode = (ledgerCodeOverride == null || ledgerCodeOverride.isBlank())
                ? "mall-default" : ledgerCodeOverride.strip();
        var reconcileService = new MallOpsReconcileService(
                vertx, pool, redis, redisPrefix, ledgerPort, outboxPort, idGenerator,
                effectiveLedgerCode, reconcileEnabled, reconcileIntervalSeconds);
        context.registerService(MallOpsReconcileService.class, reconcileService);

        NotificationChannelSender inAppNotificationSender = new DefaultInAppNotificationChannelSender(pool);
        context.registerService(NotificationChannelSender.class, inAppNotificationSender);
        var notificationService = NotificationService.create(pool);
        context.registerService(NotificationService.class, notificationService);
        var notificationTemplateService = NotificationTemplateService.create(pool);
        context.registerService(NotificationTemplateService.class, notificationTemplateService);

        var channelConfigs = NotificationChannelConfigLoader.load(key -> resolveSetting(context, key));
        var smsSender = new SmsNotificationSender(vertx, pool, channelConfigs.sms());
        var emailSender = new EmailNotificationSender(vertx, channelConfigs.email());
        var webhookSender = new WebhookNotificationSender(vertx, channelConfigs.webhook());
        List<NotificationChannelSender> allNotificationSenders = List.of(
                inAppNotificationSender, smsSender, emailSender, webhookSender);
        boolean notifRetryEnabled = parseBooleanSetting(context, NOTIFICATION_RETRY_ENABLED_KEY, true);
        long notifRetryIntervalSeconds = parsePositiveLongSetting(
                context, NOTIFICATION_RETRY_INTERVAL_SECONDS_KEY, 30L);
        this.notificationDeliveryOpsService = new MallNotificationDeliveryOpsService(
                vertx, notificationTemplateService, allNotificationSenders,
                notifRetryEnabled, notifRetryIntervalSeconds);
        context.registerService(MallNotificationDeliveryOpsService.class, notificationDeliveryOpsService);

        var channelOpsService = new MallChannelOpsService(pool, paymentGatewayRegistry, ledgerPort, idGenerator);
        context.registerService(MallChannelOpsService.class, channelOpsService);

        MallCachePort cachePort = new RedisMallCachePort(redis, redisPrefix);
        context.registerService(MallCachePort.class, cachePort);

        var s3Config = new S3CompatibleObjectStorage.S3Config(
                resolveSetting(context, S3_ENDPOINT_KEY),
                resolveSetting(context, S3_BUCKET_KEY),
                resolveSetting(context, S3_REGION_KEY),
                resolveSetting(context, S3_ACCESS_KEY_KEY),
                resolveSetting(context, S3_SECRET_KEY_KEY),
                resolveSetting(context, S3_PUBLIC_BASE_URL_KEY),
                parseBooleanSetting(context, S3_PATH_STYLE_KEY, true));
        ObjectStoragePort objectStorage = s3Config.isConfigured()
                ? new S3CompatibleObjectStorage(vertx, s3Config)
                : new InMemoryObjectStorage();
        context.registerService(ObjectStoragePort.class, objectStorage);

        var mediaService = MediaService.create(pool, objectStorage, idGenerator);
        context.registerService(MediaService.class, mediaService);

        var regionService = RegionService.create(pool, cachePort);
        context.registerService(RegionService.class, regionService);

        var memberAddressService = MemberAddressService.create(pool);
        context.registerService(MemberAddressService.class, memberAddressService);

        var expressCarrierService = ExpressCarrierService.create(pool);
        context.registerService(ExpressCarrierService.class, expressCarrierService);

        var logisticsConfig = new WebClientLogisticsProvider.LogisticsConfig(
                resolveSetting(context, LOGISTICS_ENDPOINT_KEY),
                resolveSetting(context, LOGISTICS_API_KEY_KEY),
                resolveSetting(context, LOGISTICS_CUSTOMER_KEY));
        LogisticsTrackingPort logisticsTrackingPort = new WebClientLogisticsProvider(vertx, logisticsConfig);
        context.registerService(LogisticsTrackingPort.class, logisticsTrackingPort);

        long logisticsCacheTtl = parsePositiveLongSetting(context, LOGISTICS_CACHE_TTL_SECONDS_KEY, 1_800L);
        var logisticsService = LogisticsService.create(
                pool, scopePolicy, logisticsTrackingPort, cachePort, logisticsCacheTtl);
        context.registerService(LogisticsService.class, logisticsService);

        var favoriteService = FavoriteService.create(pool);
        context.registerService(FavoriteService.class, favoriteService);

        var guaranteeCatalogService = GuaranteeCatalogService.create(pool, scopePolicy, outboxPort);
        context.registerService(GuaranteeCatalogService.class, guaranteeCatalogService);

        var productReviewService = ProductReviewService.create(pool, scopePolicy, idGenerator, outboxPort);
        context.registerService(ProductReviewService.class, productReviewService);

        var searchRebuildService = new MallSearchRebuildService(
                vertx, pool, searchSupport, productSearchPort, idGenerator);
        context.registerService(MallSearchRebuildService.class, searchRebuildService);

        var analyticsService = MallAnalyticsService.create(pool, scopePolicy);
        context.registerService(MallAnalyticsService.class, analyticsService);

        var pickupService = PickupService.create(pool, orderService);
        context.registerService(PickupService.class, pickupService);

        var invoiceGateways = context.getService(ElectronicInvoiceGateway.class)
                .map(List::of)
                .orElseGet(List::of);
        var invoiceService = InvoiceService.create(pool, scopePolicy, outboxPort, idGenerator, invoiceGateways);
        context.registerService(InvoiceService.class, invoiceService);
    }

    @Override
    public void initialize(ExtensionContext context) {
        Vertx vertx = context.requireService(Vertx.class);
        Redis redis = context.requireService(Redis.class);
        String redisPrefix = context.setting(REDIS_PREFIX_KEY).orElse("admin-platform:");
        MallRealmAuthenticator authenticator = context.requireService(MallRealmAuthenticator.class);
        MerchantScopePolicy scopePolicy = context.requireService(MerchantScopePolicy.class);
        MemberService memberService = context.requireService(MemberService.class);
        CategoryService categoryService = context.requireService(CategoryService.class);
        ProductService productService = context.requireService(ProductService.class);
        InventoryService inventoryService = context.requireService(InventoryService.class);
        CartService cartService = context.requireService(CartService.class);
        CouponService couponService = context.requireService(CouponService.class);
        OrderService orderService = context.requireService(OrderService.class);
        ShippingTemplateService shippingTemplateService = context.requireService(ShippingTemplateService.class);
        ShipmentService shipmentService = context.requireService(ShipmentService.class);
        AfterSaleService afterSaleService = context.requireService(AfterSaleService.class);
        PaymentGatewayRegistry paymentGatewayRegistry = context.requireService(PaymentGatewayRegistry.class);
        AlipayConfig alipayConfig = context.requireService(AlipayConfig.class);
        MallChannelOpsService channelOpsService = context.requireService(MallChannelOpsService.class);
        RegionService regionService = context.requireService(RegionService.class);
        MemberAddressService memberAddressService = context.requireService(MemberAddressService.class);
        ExpressCarrierService expressCarrierService = context.requireService(ExpressCarrierService.class);
        LogisticsService logisticsService = context.requireService(LogisticsService.class);
        FavoriteService favoriteService = context.requireService(FavoriteService.class);
        GuaranteeCatalogService guaranteeCatalogService = context.requireService(GuaranteeCatalogService.class);
        ProductReviewService productReviewService = context.requireService(ProductReviewService.class);
        MallAnalyticsService analyticsService = context.requireService(MallAnalyticsService.class);
        PickupService pickupService = context.requireService(PickupService.class);
        SeckillService seckillService = context.requireService(SeckillService.class);
        GroupBuyService groupBuyService = context.requireService(GroupBuyService.class);
        DistributionService distributionService = context.requireService(DistributionService.class);
        OpsConfigService opsConfigService = context.requireService(OpsConfigService.class);
        MediaService mediaService = context.requireService(MediaService.class);
        ObjectStoragePort objectStorage = context.requireService(ObjectStoragePort.class);
        this.metricsService = context.requireService(MallMetricsService.class);
        MallOutboxOpsService outboxOpsService = context.requireService(MallOutboxOpsService.class);
        this.opsReconcileService = context.requireService(MallOpsReconcileService.class);

        context.registerOutboxHandler(DefaultOrderService.TOPIC_ORDER_TIMEOUT_CLOSE,
                new MallOrderTimeoutOutboxHandler(orderService));
        context.registerOutboxHandler(DefaultOrderService.TOPIC_ORDER_AUTO_CONFIRM,
                new MallOrderAutoConfirmOutboxHandler(orderService));
        context.registerOutboxHandler(DefaultOrderService.TOPIC_ORDER_AUTO_REVIEW,
                new MallOrderAutoReviewOutboxHandler(productReviewService));
        context.registerOutboxHandler(AfterSaleService.TOPIC_MERCHANT_TIMEOUT,
                new MallAfterSaleTimeoutOutboxHandler(afterSaleService));
        var groupBuyOutboxHandler = new MallGroupBuyOutboxHandler(groupBuyService);
        context.registerOutboxHandler(GroupBuyService.TOPIC_GROUP_BUY_EXPIRE, groupBuyOutboxHandler);
        context.registerOutboxHandler(GroupBuyService.TOPIC_GROUP_BUY_FAILED, groupBuyOutboxHandler);
        context.registerOutboxHandler(DistributionService.TOPIC_DISTRIBUTION_THAW,
                new MallDistributionThawOutboxHandler(distributionService));
        ProductSearchSupport searchSupport = context.requireService(ProductSearchSupport.class);
        ProductSearchPort productSearchPort = context.requireService(ProductSearchPort.class);
        context.registerOutboxHandler(ProductSearchSyncPublisher.TOPIC_PRODUCT_SEARCH_SYNC,
                new MallProductSearchSyncOutboxHandler(searchSupport, productSearchPort));
        productSearchPort.ensureIndex().onFailure(err ->
                LOG.warn("Non-fatal error ensuring search index on startup: {}", err.getMessage()));

        Pool pool = context.requireService(Pool.class);
        NotificationService notificationService = context.requireService(NotificationService.class);
        NotificationTemplateService notificationTemplateService =
                context.requireService(NotificationTemplateService.class);
        NotificationChannelSender inAppSender = context.requireService(NotificationChannelSender.class);
        var channelConfigs = NotificationChannelConfigLoader.load(key -> resolveSetting(context, key));
        List<NotificationChannelSender> allSenders = List.of(
                inAppSender,
                new SmsNotificationSender(vertx, pool, channelConfigs.sms()),
                new EmailNotificationSender(vertx, channelConfigs.email()),
                new WebhookNotificationSender(vertx, channelConfigs.webhook()));
        var notificationOutboxHandler = new MallNotificationOutboxHandler(
                pool, allSenders, notificationTemplateService);
        for (String topic : MallNotificationOutboxHandler.SUPPORTED_TOPICS) {
            context.registerOutboxHandler(topic, notificationOutboxHandler);
        }
        MallCachePort mallCachePort = context.requireService(MallCachePort.class);
        var wechatShippingClient = new WechatShippingClient(
                vertx, WechatShippingClient.loadConfig(key -> resolveSetting(context, key)), mallCachePort);
        context.registerOutboxHandler(
                io.ledgermall.core.internal.DefaultShipmentService.TOPIC_WECHAT_SHIPPING_UPLOAD,
                new MallWechatShippingOutboxHandler(pool, wechatShippingClient));
        if (notificationDeliveryOpsService != null) {
            notificationDeliveryOpsService.start();
        }

        opsReconcileService.start();

        PayoutCompensatorHook payoutCompensatorHook = context.getService(PayoutCompensatorHook.class)
                .orElse(PayoutCompensatorHook.NOOP);
        boolean compensateEnabled = parseBooleanSetting(context, PAYMENT_COMPENSATE_ENABLED_KEY, true);
        long compensateIntervalSeconds = parsePositiveLongSetting(
                context, PAYMENT_COMPENSATE_INTERVAL_SECONDS_KEY, 60L);
        this.compensatorService = new MallPaymentCompensatorService(
                vertx, redis, redisPrefix, orderService, afterSaleService, groupBuyService,
                payoutCompensatorHook, compensateEnabled, compensateIntervalSeconds);
        context.registerService(MallPaymentCompensatorService.class, compensatorService);
        compensatorService.start();

        this.webhookRoutes = new MallWebhookRoutes(
                paymentGatewayRegistry, alipayConfig, orderService, afterSaleService, channelOpsService);
        this.mediaRoutes = new MallMediaRoutes(context, mediaService, objectStorage);

        boolean rateLimitEnabled = parseBooleanSetting(context, RATE_LIMIT_ENABLED_KEY, true);
        MallRateLimiter rateLimiter = new MallRateLimiter(
                redis, redisPrefix, rateLimitEnabled, MallRateLimiter.defaultPolicies());
        MallCaptchaService captchaService = new MallCaptchaService(redis, redisPrefix);
        MallRiskService riskService = new MallRiskService(pool, redis, redisPrefix);
        context.registerService(MallRateLimiter.class, rateLimiter);
        context.registerService(MallCaptchaService.class, captchaService);
        context.registerService(MallRiskService.class, riskService);

        MallSearchRebuildService searchRebuildService = context.requireService(MallSearchRebuildService.class);
        InvoiceService invoiceService = context.requireService(InvoiceService.class);
        MemberOAuthService memberOAuthService = context.requireService(MemberOAuthService.class);
        var wechatOAuthClient = new WechatOAuthClient(
                vertx, WechatOAuthClient.loadConfig(key -> resolveSetting(context, key)));
        this.httpHandlers = new MallHttpHandlers(
                memberService, categoryService, productService, inventoryService,
                cartService, couponService, orderService,
                shippingTemplateService, shipmentService, afterSaleService,
                opsReconcileService, channelOpsService, compensatorService,
                regionService, memberAddressService, expressCarrierService,
                logisticsService, favoriteService, mediaService,
                guaranteeCatalogService, productReviewService, analyticsService,
                seckillService, groupBuyService, distributionService, opsConfigService,
                metricsService, outboxOpsService, notificationService,
                notificationTemplateService, notificationDeliveryOpsService,
                authenticator, rateLimiter, captchaService, riskService, searchRebuildService,
                invoiceService, memberOAuthService, wechatOAuthClient, pickupService, redis, redisPrefix, pool, vertx);
        LOG.info("MallExtension initialized with scopePolicy={} and {} contract handlers",
                scopePolicy.getClass().getSimpleName(), httpHandlers.handlers().size());
    }

    @Override
    public void registerRootRoutes(Router rootRouter, ExtensionContext ctx) {
        if (webhookRoutes != null) {
            webhookRoutes.register(rootRouter);
        }
        if (mediaRoutes != null) {
            mediaRoutes.register(rootRouter);
        }
        if (metricsService != null) {
            rootRouter.get("/metrics").handler(metricsService::serve);
        }
    }

    @Override
    public Future<Void> stop() {
        if (notificationDeliveryOpsService != null) {
            notificationDeliveryOpsService.stop();
        }
        if (compensatorService != null) {
            compensatorService.stop();
        }
        if (opsReconcileService != null) {
            opsReconcileService.stop();
        }
        return Future.succeededFuture();
    }

    @Override
    public Map<String, Function<RoutingContext, Future<?>>> contractHandlers() {
        return httpHandlers == null ? Map.of() : httpHandlers.handlers();
    }

    private static String resolveSetting(ExtensionContext context, String key) {
        return context.setting(key).orElseGet(() -> System.getenv(key));
    }

    private static String firstNonBlank(String primary, String secondary, String fallback) {
        if (primary != null && !primary.isBlank()) {
            return primary.strip();
        }
        if (secondary != null && !secondary.isBlank()) {
            return secondary.strip();
        }
        return fallback;
    }

    private static long parsePositiveLongSetting(ExtensionContext context, String key, long fallback) {
        String raw = resolveSetting(context, key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        long val = Long.parseLong(raw.strip());
        if (val <= 0L) {
            throw new IllegalArgumentException(key + " must be positive");
        }
        return val;
    }

    private static boolean parseBooleanSetting(ExtensionContext context, String key, boolean fallback) {
        String raw = resolveSetting(context, key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String norm = raw.strip().toLowerCase();
        if ("true".equals(norm)) {
            return true;
        }
        if ("false".equals(norm)) {
            return false;
        }
        throw new IllegalArgumentException(key + " must be true or false");
    }

    private static final class BCryptPasswordHasher implements PasswordHasher {
        private final Vertx vertx;
        private final int cost;

        private BCryptPasswordHasher(Vertx vertx, int cost) {
            this.vertx = vertx;
            this.cost = cost;
        }

        @Override
        public Future<String> hash(String rawPassword) {
            return vertx.executeBlocking(() -> BCrypt.hashpw(rawPassword, BCrypt.gensalt(cost)), false);
        }

        @Override
        public Future<Boolean> matches(String rawPassword, String encodedHash) {
            return vertx.executeBlocking(() -> {
                if (rawPassword == null || encodedHash == null) {
                    return false;
                }
                String normalized = encodedHash.startsWith("$2b$") || encodedHash.startsWith("$2y$")
                        ? "$2a$" + encodedHash.substring(4)
                        : encodedHash;
                return BCrypt.checkpw(rawPassword, normalized);
            }, false);
        }
    }
}
