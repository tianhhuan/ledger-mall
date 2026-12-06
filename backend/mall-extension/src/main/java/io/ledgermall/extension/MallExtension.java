package io.ledgermall.extension;

import io.adminplatform.api.AdminExtension;
import io.adminplatform.api.ExtensionContext;
import io.adminplatform.api.ModuleDescriptor;
import io.adminplatform.api.OutboxPublishRequest;
import io.adminplatform.infra.BizIdGenerator;
import io.adminplatform.persistence.OutboxRepository;
import io.ledger.core.LedgerFacade;
import io.ledgermall.core.internal.DefaultOrderService;
import io.ledgermall.core.internal.DefaultShipmentService;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.CartService;
import io.ledgermall.core.service.CategoryService;
import io.ledgermall.core.service.CouponService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.MemberService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.ProductService;
import io.ledgermall.core.service.ShipmentService;
import io.ledgermall.core.service.ShippingTemplateService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantDebtHook;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.OrderLifecycleHook;
import io.ledgermall.core.spi.OrderSplitStrategy;
import io.ledgermall.core.spi.PasswordHasher;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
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
    private static final String OPS_RECONCILE_ENABLED_KEY = "APP_MODULE_MALL_OPS_RECONCILE_ENABLED";
    private static final String OPS_RECONCILE_INTERVAL_SECONDS_KEY =
            "APP_MODULE_MALL_OPS_RECONCILE_INTERVAL_SECONDS";

    private MallHttpHandlers httpHandlers;
    private MallOpsReconcileService opsReconcileService;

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
        PaymentGatewayRegistry paymentGatewayRegistry = PaymentGatewayRegistry.of(List.of(mockGateway));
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

        var categoryService = CategoryService.create(pool);
        context.registerService(CategoryService.class, categoryService);

        var productService = ProductService.create(pool, scopePolicy, governancePolicy);
        context.registerService(ProductService.class, productService);

        var inventoryService = InventoryService.create(pool, scopePolicy);
        context.registerService(InventoryService.class, inventoryService);

        var cartService = CartService.create(pool);
        context.registerService(CartService.class, cartService);

        var couponService = CouponService.create(pool, scopePolicy, idGenerator);
        context.registerService(CouponService.class, couponService);

        var orderService = OrderService.create(
                pool, inventoryService, scopePolicy, governancePolicy,
                orderSplitStrategy, promoAllocationStrategy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator, lifecycleHook, merchantDebtHook);
        context.registerService(OrderService.class, orderService);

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
                afterSaleTimeoutOverrideSeconds, lifecycleHook, autoConfirmSeconds, merchantDebtHook);
        context.registerService(AfterSaleService.class, afterSaleService);

        boolean reconcileEnabled = parseBooleanSetting(context, OPS_RECONCILE_ENABLED_KEY, true);
        long reconcileIntervalSeconds = parsePositiveLongSetting(
                context, OPS_RECONCILE_INTERVAL_SECONDS_KEY, 3_600L);
        String effectiveLedgerCode = (ledgerCodeOverride == null || ledgerCodeOverride.isBlank())
                ? "mall-default" : ledgerCodeOverride.strip();
        var reconcileService = new MallOpsReconcileService(
                vertx, pool, redis, redisPrefix, ledgerPort, idGenerator,
                effectiveLedgerCode, reconcileEnabled, reconcileIntervalSeconds);
        context.registerService(MallOpsReconcileService.class, reconcileService);
    }

    @Override
    public void initialize(ExtensionContext context) {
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
        this.opsReconcileService = context.requireService(MallOpsReconcileService.class);

        context.registerOutboxHandler(DefaultOrderService.TOPIC_ORDER_TIMEOUT_CLOSE,
                new MallOrderTimeoutOutboxHandler(orderService));
        context.registerOutboxHandler(DefaultOrderService.TOPIC_ORDER_AUTO_CONFIRM,
                new MallOrderAutoConfirmOutboxHandler(orderService));
        context.registerOutboxHandler(AfterSaleService.TOPIC_MERCHANT_TIMEOUT,
                new MallAfterSaleTimeoutOutboxHandler(afterSaleService));

        opsReconcileService.start();

        this.httpHandlers = new MallHttpHandlers(
                memberService, categoryService, productService, inventoryService,
                cartService, couponService, orderService,
                shippingTemplateService, shipmentService, afterSaleService,
                opsReconcileService, authenticator);
        LOG.info("MallExtension initialized with scopePolicy={} and {} contract handlers",
                scopePolicy.getClass().getSimpleName(), httpHandlers.handlers().size());
    }

    @Override
    public Future<Void> stop() {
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
