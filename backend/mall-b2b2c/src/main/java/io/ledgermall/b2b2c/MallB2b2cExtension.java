package io.ledgermall.b2b2c;

import io.adminplatform.api.AdminExtension;
import io.adminplatform.api.ExtensionContext;
import io.adminplatform.api.ModuleDescriptor;
import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.CouponService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.ProductService;
import io.ledgermall.core.service.ShipmentService;
import io.ledgermall.core.service.ShippingTemplateService;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantDebtHook;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.OrderSplitStrategy;
import io.ledgermall.core.spi.PasswordHasher;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.ext.web.RoutingContext;
import io.vertx.redis.client.Redis;
import io.vertx.sqlclient.Pool;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * AdminExtension registering exclusive B2B2C strategies, MERCHANT_PORTAL authenticator,
 * onboarding/settlement/withdrawal services, and 28 contract HTTP handlers.
 */
public final class MallB2b2cExtension implements AdminExtension {
    private static final Logger LOG = LoggerFactory.getLogger(MallB2b2cExtension.class);
    private static final String DEFAULT_COMMISSION_BPS_KEY = "APP_MODULE_MALL_DEFAULT_COMMISSION_BPS";
    private static final String MERCHANT_JWT_SECRET_KEY = "APP_MODULE_MALL_MERCHANT_JWT_SECRET";
    private static final String MERCHANT_CRYPTO_KEY = "APP_MODULE_MALL_MERCHANT_CRYPTO_KEY";
    private static final String MERCHANT_JWT_TTL_SECONDS_KEY = "APP_MODULE_MALL_MERCHANT_JWT_TTL_SECONDS";
    private static final String BASE_JWT_SECRET_KEY = "APP_JWT_SECRET";
    private static final String MALL_JWT_SECRET_KEY = "APP_MODULE_MALL_JWT_SECRET";
    private static final String REDIS_PREFIX_KEY = "REDIS_KEY_PREFIX";
    private static final String AUTO_SETTLE_ENABLED_KEY = "APP_MODULE_MALL_B2B2C_AUTO_SETTLE_ENABLED";
    private static final String AUTO_SETTLE_INTERVAL_SECONDS_KEY =
            "APP_MODULE_MALL_B2B2C_AUTO_SETTLE_INTERVAL_SECONDS";
    private static final String AUTO_SETTLE_WINDOW_HOURS_KEY =
            "APP_MODULE_MALL_B2B2C_AUTO_SETTLE_WINDOW_HOURS";

    private B2b2cHttpHandlers httpHandlers;
    private B2b2cSettlementBatchService settlementBatchService;

    @Override
    public ModuleDescriptor descriptor() {
        return new ModuleDescriptor("mall-b2b2c", "Mall B2B2C Strategy", "0.1.0",
                "Multi-merchant B2B2C marketplace strategies, onboarding, settlement and payout",
                List.of("core", "ledger"));
    }

    @Override
    public int order() {
        return 180;
    }

    @Override
    public List<String> contractResources() {
        return List.of("META-INF/contracts/mall-b2b2c.json");
    }

    @Override
    public void registerServices(ExtensionContext context) {
        Pool pool = context.requireService(Pool.class);
        BizIdGenerator idGenerator = context.getService(BizIdGenerator.class).orElseGet(BizIdGenerator::new);
        int commissionBps = context.setting(DEFAULT_COMMISSION_BPS_KEY)
                .map(Integer::parseInt)
                .orElse(B2b2cSettlementStrategy.DEFAULT_COMMISSION_BPS);
        var debtService = new B2b2cMerchantDebtService(pool, idGenerator);
        context.registerExclusiveService(MerchantScopePolicy.class, new B2b2cMerchantScopePolicy());
        context.registerExclusiveService(OrderSplitStrategy.class, new B2b2cOrderSplitStrategy());
        context.registerExclusiveService(PromoAllocationStrategy.class, new B2b2cPromoAllocationStrategy());
        context.registerExclusiveService(SettlementStrategy.class, new B2b2cSettlementStrategy(pool, commissionBps));
        context.registerExclusiveService(GovernancePolicy.class, new B2b2cGovernancePolicy(pool));
        context.registerExclusiveService(MerchantDebtHook.class, debtService);
        context.registerService(B2b2cMerchantDebtService.class, debtService);
    }

    @Override
    public void initialize(ExtensionContext context) {
        Vertx vertx = context.requireService(Vertx.class);
        Pool pool = context.requireService(Pool.class);
        Redis redis = context.requireService(Redis.class);
        GovernancePolicy governancePolicy = context.requireService(GovernancePolicy.class);
        PasswordHasher passwordHasher = context.requireService(PasswordHasher.class);
        MallLedgerPort ledgerPort = context.requireService(MallLedgerPort.class);
        MallOutboxPort outboxPort = context.requireService(MallOutboxPort.class);
        BizIdGenerator idGenerator = context.requireService(BizIdGenerator.class);
        ProductService productService = context.requireService(ProductService.class);
        InventoryService inventoryService = context.requireService(InventoryService.class);
        ShippingTemplateService shippingTemplateService = context.requireService(ShippingTemplateService.class);
        CouponService couponService = context.requireService(CouponService.class);
        OrderService orderService = context.requireService(OrderService.class);
        ShipmentService shipmentService = context.requireService(ShipmentService.class);
        AfterSaleService afterSaleService = context.requireService(AfterSaleService.class);

        String merchantJwtSecret = resolveSetting(context, MERCHANT_JWT_SECRET_KEY);
        String baseJwtSecret = resolveSetting(context, BASE_JWT_SECRET_KEY);
        String mallJwtSecret = resolveSetting(context, MALL_JWT_SECRET_KEY);
        String redisPrefix = context.setting(REDIS_PREFIX_KEY).orElse("admin-platform:");
        int merchantJwtTtl = context.setting(MERCHANT_JWT_TTL_SECONDS_KEY)
                .map(Integer::parseInt)
                .orElse(86_400);

        var authenticator = new MerchantRealmAuthenticator(
                redis, redisPrefix, merchantJwtSecret, baseJwtSecret, mallJwtSecret, merchantJwtTtl);
        context.registerAuthenticator(authenticator);
        context.registerService(MerchantRealmAuthenticator.class, authenticator);

        String cryptoKey = resolveSetting(context, MERCHANT_CRYPTO_KEY);
        if (cryptoKey == null || cryptoKey.isBlank()) {
            throw new IllegalArgumentException(MERCHANT_CRYPTO_KEY + " is required");
        }
        var bankAccountCipher = new BankAccountCipher(cryptoKey);
        context.registerService(BankAccountCipher.class, bankAccountCipher);

        PayoutGateway payoutGateway = context.getService(PayoutGateway.class)
                .orElseGet(() -> {
                    var mock = new MockPayoutGateway();
                    context.registerService(PayoutGateway.class, mock);
                    return mock;
                });

        var onboardingService = new MerchantOnboardingService(
                pool, passwordHasher, bankAccountCipher, ledgerPort, outboxPort, authenticator, idGenerator);
        context.registerService(MerchantOnboardingService.class, onboardingService);

        var portalAuthService = new MerchantPortalAuthService(
                pool, passwordHasher, authenticator, ledgerPort, idGenerator);
        context.registerService(MerchantPortalAuthService.class, portalAuthService);

        var settlementService = new MerchantSettlementService(pool, ledgerPort, idGenerator);
        context.registerService(MerchantSettlementService.class, settlementService);

        var withdrawalService = new MerchantWithdrawalService(
                pool, governancePolicy, ledgerPort, outboxPort, bankAccountCipher, payoutGateway, idGenerator);
        context.registerService(MerchantWithdrawalService.class, withdrawalService);

        var categoryCommissionService = new MerchantCategoryCommissionService(pool);
        context.registerService(MerchantCategoryCommissionService.class, categoryCommissionService);

        B2b2cMerchantDebtService debtService = context.requireService(B2b2cMerchantDebtService.class);
        debtService.bindLedgerPort(ledgerPort);

        boolean autoSettleEnabled = parseBooleanSetting(context, AUTO_SETTLE_ENABLED_KEY, false);
        long autoSettleIntervalSeconds = parsePositiveLongSetting(
                context, AUTO_SETTLE_INTERVAL_SECONDS_KEY, 86_400L);
        long autoSettleWindowHours = parsePositiveLongSetting(
                context, AUTO_SETTLE_WINDOW_HOURS_KEY, 24L);
        this.settlementBatchService = new B2b2cSettlementBatchService(
                vertx, pool, redis, redisPrefix, settlementService, idGenerator,
                autoSettleEnabled, autoSettleIntervalSeconds, autoSettleWindowHours);
        context.registerService(B2b2cSettlementBatchService.class, settlementBatchService);
        settlementBatchService.start();

        this.httpHandlers = new B2b2cHttpHandlers(
                onboardingService, portalAuthService, settlementService, withdrawalService,
                categoryCommissionService, settlementBatchService, debtService,
                governancePolicy, productService, inventoryService, shippingTemplateService,
                couponService, orderService, shipmentService, afterSaleService);
        LOG.info("MallB2b2cExtension initialized with {} contract handlers", httpHandlers.handlers().size());
    }

    @Override
    public Future<Void> stop() {
        if (settlementBatchService != null) {
            settlementBatchService.stop();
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
}
