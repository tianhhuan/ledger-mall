package io.ledgermall.b2b2c;

import io.adminplatform.api.AdminExtension;
import io.adminplatform.api.ApiException;
import io.adminplatform.api.ExtensionContext;
import io.adminplatform.api.ModuleDescriptor;
import io.adminplatform.api.RealmAuthenticator;
import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.channels.AlipayTransferClient;
import io.ledgermall.channels.PaymentChannelConfigLoader;
import io.ledgermall.channels.PaymentChannelConfigLoader.AlipayConfig;
import io.ledgermall.channels.PaymentChannelConfigLoader.WechatPayConfig;
import io.ledgermall.channels.WechatTransferClient;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MediaOwnerType;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.CouponService;
import io.ledgermall.core.service.GuaranteeCatalogService;
import io.ledgermall.core.service.GroupBuyService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.InvoiceService;
import io.ledgermall.core.service.LogisticsService;
import io.ledgermall.core.service.MallAnalyticsService;
import io.ledgermall.core.service.MallCoreJson;
import io.ledgermall.core.service.MediaMagicValidator;
import io.ledgermall.core.service.MediaService;
import io.ledgermall.core.service.MediaStreamReader;
import io.ledgermall.core.service.NotificationService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.PickupService;
import io.ledgermall.core.service.ProductReviewService;
import io.ledgermall.core.service.ProductService;
import io.ledgermall.core.service.SeckillService;
import io.ledgermall.core.service.ShipmentService;
import io.ledgermall.core.service.ShippingTemplateService;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantDebtHook;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.OrderSplitStrategy;
import io.ledgermall.core.spi.PasswordHasher;
import io.ledgermall.core.spi.PayoutCompensatorHook;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Tuple;
import io.vertx.redis.client.Redis;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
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
    private static final String SETTLEMENT_DELAY_DAYS_KEY =
            "APP_MODULE_MALL_B2B2C_SETTLEMENT_DELAY_DAYS";

    private B2b2cHttpHandlers httpHandlers;
    private B2b2cSettlementBatchService settlementBatchService;
    private final AtomicReference<MerchantWithdrawalService> withdrawalServiceRef = new AtomicReference<>();
    private final AtomicReference<WechatTransferClient> wechatTransferClientRef = new AtomicReference<>();
    private final AtomicReference<Pool> poolRef = new AtomicReference<>();
    private final AtomicReference<BizIdGenerator> idGeneratorRef = new AtomicReference<>();
    private final AtomicReference<MediaService> mediaServiceRef = new AtomicReference<>();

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
        context.registerExclusiveService(PayoutCompensatorHook.class, scope -> {
            MerchantWithdrawalService svc = withdrawalServiceRef.get();
            return svc == null
                    ? Future.succeededFuture(new PayoutCompensatorHook.CompensateCounts(0, 0))
                    : svc.compensatePendingPayouts(scope);
        });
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
        LogisticsService logisticsService = context.requireService(LogisticsService.class);
        MediaService mediaService = context.requireService(MediaService.class);
        GuaranteeCatalogService guaranteeCatalogService = context.requireService(GuaranteeCatalogService.class);
        ProductReviewService productReviewService = context.requireService(ProductReviewService.class);
        MallAnalyticsService analyticsService = context.requireService(MallAnalyticsService.class);
        PickupService pickupService = context.requireService(PickupService.class);
        SeckillService seckillService = context.requireService(SeckillService.class);
        GroupBuyService groupBuyService = context.requireService(GroupBuyService.class);
        mediaServiceRef.set(mediaService);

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

        PayoutGateway defaultGateway = context.getService(PayoutGateway.class)
                .orElseGet(() -> {
                    var mock = new MockPayoutGateway();
                    context.registerService(PayoutGateway.class, mock);
                    return mock;
                });

        WechatPayConfig wechatConfig = PaymentChannelConfigLoader.loadWechatConfig(key -> resolveSetting(context, key));
        AlipayConfig alipayConfig = PaymentChannelConfigLoader.loadAlipayConfig(key -> resolveSetting(context, key));
        var wechatTransferClient = new WechatTransferClient(vertx, wechatConfig);
        var alipayTransferClient = new AlipayTransferClient(vertx, alipayConfig);
        PayoutGatewayRegistry payoutRegistry = context.getService(PayoutGatewayRegistry.class)
                .orElseGet(() -> {
                    var reg = new PayoutGatewayRegistry(
                            defaultGateway.channelCode(),
                            defaultGateway,
                            new WechatTransferPayoutGateway(wechatTransferClient),
                            new AlipayTransferPayoutGateway(alipayTransferClient));
                    context.registerService(PayoutGatewayRegistry.class, reg);
                    return reg;
                });

        var payoutAccountService = new MerchantPayoutAccountService(pool, bankAccountCipher, idGenerator);
        context.registerService(MerchantPayoutAccountService.class, payoutAccountService);

        var onboardingService = new MerchantOnboardingService(
                pool, passwordHasher, bankAccountCipher, ledgerPort, outboxPort, authenticator, idGenerator);
        context.registerService(MerchantOnboardingService.class, onboardingService);

        var portalAuthService = new MerchantPortalAuthService(
                pool, passwordHasher, authenticator, ledgerPort, idGenerator);
        context.registerService(MerchantPortalAuthService.class, portalAuthService);

        int defaultSettlementDelayDays = context.setting(SETTLEMENT_DELAY_DAYS_KEY)
                .map(Integer::parseInt)
                .orElse(0);
        var settlementService = new MerchantSettlementService(
                pool, ledgerPort, idGenerator, defaultSettlementDelayDays);
        context.registerService(MerchantSettlementService.class, settlementService);

        var depositService = new MerchantDepositService(pool, ledgerPort, idGenerator);
        context.registerService(MerchantDepositService.class, depositService);

        var shopCategoryService = new MerchantShopCategoryService(pool, guaranteeCatalogService);
        context.registerService(MerchantShopCategoryService.class, shopCategoryService);

        var withdrawalService = new MerchantWithdrawalService(
                pool, governancePolicy, ledgerPort, outboxPort, bankAccountCipher,
                payoutRegistry, payoutAccountService, idGenerator);
        context.registerService(MerchantWithdrawalService.class, withdrawalService);
        withdrawalServiceRef.set(withdrawalService);
        wechatTransferClientRef.set(wechatTransferClient);
        poolRef.set(pool);
        idGeneratorRef.set(idGenerator);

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

        NotificationService notificationService = context.requireService(NotificationService.class);
        InvoiceService invoiceService = context.requireService(InvoiceService.class);

        B2b2cLayoutHandlers layoutHandlers = new B2b2cLayoutHandlers(pool, redis, redisPrefix);
        this.httpHandlers = new B2b2cHttpHandlers(
                onboardingService, portalAuthService, settlementService, withdrawalService,
                payoutAccountService, categoryCommissionService, settlementBatchService, debtService,
                depositService, shopCategoryService,
                governancePolicy, productService, inventoryService, shippingTemplateService,
                couponService, orderService, shipmentService, afterSaleService,
                logisticsService, mediaService, guaranteeCatalogService, productReviewService,
                analyticsService, seckillService, groupBuyService,
                notificationService, invoiceService, layoutHandlers, pickupService);
        LOG.info("MallB2b2cExtension initialized with {} contract handlers", httpHandlers.handlers().size());
    }

    @Override
    public void registerRootRoutes(Router rootRouter, ExtensionContext context) {
        BodyHandler rawBodyHandler = BodyHandler.create(false).setBodyLimit(1024 * 1024);
        rootRouter.post("/api/v1/mall/webhooks/wechat/transfer")
                .handler(rawBodyHandler)
                .handler(this::handleWechatTransferWebhook);
        rootRouter.post("/api/v1/mall/merchant/media/stream-upload")
                .handler(ctx -> handleMerchantStreamUpload(ctx, context));
    }

    private void handleMerchantStreamUpload(RoutingContext ctx, ExtensionContext context) {
        ctx.request().pause();
        MediaService mediaService = mediaServiceRef.get();
        if (mediaService == null) {
            replyJson(ctx, 503, new JsonObject().put("code", "SERVICE_UNAVAILABLE").put("message", "MediaService unavailable"));
            return;
        }
        RealmAuthenticator authenticator = context.getAuthenticator(MerchantRealmAuthenticator.SCHEME).orElse(null);
        if (authenticator == null) {
            replyJson(ctx, 500, new JsonObject().put("code", "INTERNAL_ERROR").put("message", "Merchant authenticator unavailable"));
            return;
        }
        List<String> headers = ctx.request().headers().getAll("Authorization");
        if (headers.size() != 1 || !headers.getFirst().matches("(?i:Bearer) [A-Za-z0-9_.-]+")) {
            replyJson(ctx, 401, new JsonObject().put("code", "UNAUTHORIZED").put("message", "Unauthorized"));
            return;
        }
        authenticator.authenticate(ctx, headers.getFirst().substring(7)).compose(authPrincipal -> {
            if (!(authPrincipal instanceof MerchantPrincipal principal)) {
                return Future.failedFuture(ApiException.unauthorized());
            }
            if (principal.roleCode() != MerchantRole.OWNER && principal.roleCode() != MerchantRole.OPERATOR) {
                return Future.failedFuture(new ApiException(403, "FORBIDDEN", "Merchant role lacks media upload permission"));
            }
            MallScope scope = MallScope.merchant(
                    principal.tenantId(), principal.merchantId(), MallChannel.MERCHANT_PORTAL, principal.operatorId());
            String fileName = ctx.request().getHeader("X-File-Name");
            if (fileName == null || fileName.isBlank()) {
                fileName = ctx.request().getParam("fileName");
            }
            String effectiveName = (fileName == null || fileName.isBlank()) ? "upload.bin" : fileName.strip();
            return MediaStreamReader.readIntoMemory(ctx.request(), MediaMagicValidator.DEFAULT_MAX_SIZE_BYTES)
                    .compose(data -> mediaService.streamUpload(
                            scope,
                            MediaOwnerType.MERCHANT,
                            principal.merchantId(),
                            effectiveName,
                            ctx.request().getHeader("Content-Type"),
                            data,
                            ctx.request().getParam("bizFolder")));
        }).onSuccess(asset -> replyJson(ctx, 201, MallCoreJson.mediaAsset(asset)))
          .onFailure(err -> {
              if (err instanceof ApiException apiEx) {
                  replyJson(ctx, apiEx.status(), new JsonObject().put("code", apiEx.code()).put("message", apiEx.getMessage()));
                  return;
              }
              if (err instanceof MallException mall) {
                  int status = switch (mall.code()) {
                      case MEDIA_SIZE_EXCEEDED -> 413;
                      case MEDIA_TYPE_UNSUPPORTED -> 415;
                      case INVALID_ARGUMENT -> 400;
                      case MEDIA_STORAGE_ERROR -> 502;
                      default -> 409;
                  };
                  replyJson(ctx, status, new JsonObject().put("code", "MALL_" + mall.code().name()).put("message", mall.getMessage()));
                  return;
              }
              replyJson(ctx, 500, new JsonObject().put("code", "INTERNAL_ERROR").put("message",
                      err.getMessage() == null ? "Internal error" : err.getMessage()));
          });
    }

    private static void replyJson(RoutingContext ctx, int status, JsonObject body) {
        if (!ctx.response().ended() && !ctx.response().headWritten()) {
            ctx.response()
                    .setStatusCode(status)
                    .putHeader("Content-Type", "application/json;charset=UTF-8")
                    .end(body.encode());
        }
    }

    private void handleWechatTransferWebhook(RoutingContext ctx) {
        WechatTransferClient client = wechatTransferClientRef.get();
        MerchantWithdrawalService wdService = withdrawalServiceRef.get();
        if (client == null || wdService == null || !client.isConfigured()) {
            replyWechat(ctx, 503, "FAIL", "WECHAT_TRANSFER is not configured");
            return;
        }
        String rawBody = ctx.body() == null ? "" : ctx.body().asString();
        Map<String, String> headers = extractHeaders(ctx);
        String tenantId = MallScope.resolveTenantId(ctx.get("mallTenantId"), ctx.request().getHeader("X-Tenant-Id"), 0L);
        MallScope scope = MallScope.system(tenantId);
        client.verifyAndParseCallback(headers, rawBody)
                .compose(verified -> recordTransferCallback(
                        scope.tenantId(), verified.eventId(), verified.outBillNo(),
                        verified.transferBillNo(), headers, rawBody, verified.rawPayload())
                        .compose(rec -> {
                            if (rec.duplicate()) {
                                return Future.succeededFuture();
                            }
                            return wdService.handleWechatTransferCallback(scope, verified)
                                    .compose(ignored -> markTransferCallback(
                                            scope.tenantId(), rec.id(), "PROCESSED", null))
                                    .recover(err -> markTransferCallback(
                                                    scope.tenantId(), rec.id(), "FAILED", err.getMessage())
                                            .compose(v -> Future.failedFuture(err)));
                        }))
                .onSuccess(ignored -> replyWechat(ctx, 200, "SUCCESS", "成功"))
                .onFailure(err -> {
                    LOG.warn("WeChat transfer webhook processing failed: {}", err.getMessage());
                    replyWechat(ctx, 400, "FAIL", err.getMessage());
                    recordFailedTransferCallback(scope.tenantId(), headers, rawBody, err.getMessage());
                });
    }

    private Future<TransferCbRec> recordTransferCallback(String tenantId, String eventId,
                                                         String outBillNo, String transferBillNo,
                                                         Map<String, String> headers,
                                                         String rawBody, String decrypted) {
        Pool p = poolRef.get();
        BizIdGenerator idGen = idGeneratorRef.get();
        String cbNo = idGen.nextId("CB");
        String normEventId = (eventId == null || eventId.isBlank()) ? null : eventId.strip();
        String headersJson = encodeHeaders(headers);
        return p.preparedQuery("""
                        INSERT INTO mall_payment_callback_log
                            (tenant_id, callback_no, channel_code, event_type, event_id,
                             biz_no, gateway_trade_no, verify_status, process_status,
                             raw_headers_json, raw_body, decrypted_payload,
                             received_at, created_at)
                        VALUES (?, ?, 'WECHAT_TRANSFER', 'PAYOUT', ?, ?, ?, 'VERIFIED', 'RECEIVED',
                                ?, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                        """)
                .execute(Tuple.of(tenantId, cbNo, normEventId, outBillNo, transferBillNo,
                        headersJson, rawBody, decrypted))
                .map(res -> new TransferCbRec(res.property(io.vertx.mysqlclient.MySQLClient.LAST_INSERTED_ID), false))
                .recover(cause -> {
                    if (B2b2cSql.duplicateConstraint(cause, "uk_mall_pay_cb_event")) {
                        return p.preparedQuery("""
                                        INSERT INTO mall_payment_callback_log
                                            (tenant_id, callback_no, channel_code, event_type, event_id,
                                             biz_no, gateway_trade_no, verify_status, process_status,
                                             raw_headers_json, raw_body, decrypted_payload, error_message,
                                             received_at, processed_at, created_at)
                                        VALUES (?, ?, 'WECHAT_TRANSFER', 'PAYOUT', NULL, ?, ?,
                                                'VERIFIED', 'DUPLICATE_IGNORED', ?, ?, ?, ?,
                                                UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                                        """)
                                .execute(Tuple.of(tenantId, idGen.nextId("CB"), outBillNo, transferBillNo,
                                        headersJson, rawBody, decrypted, "Duplicate eventId ignored: " + normEventId))
                                .map(res -> new TransferCbRec(
                                        res.property(io.vertx.mysqlclient.MySQLClient.LAST_INSERTED_ID), true));
                    }
                    return Future.failedFuture(cause);
                });
    }

    private Future<Void> markTransferCallback(String tenantId, long logId, String status, String errMsg) {
        String safe = errMsg == null || errMsg.length() <= 500 ? errMsg : errMsg.substring(0, 500);
        return poolRef.get().preparedQuery("""
                        UPDATE mall_payment_callback_log
                        SET process_status = ?, error_message = ?, processed_at = UTC_TIMESTAMP(3)
                        WHERE tenant_id = ? AND id = ?
                        """)
                .execute(Tuple.of(status, safe, tenantId, logId))
                .mapEmpty();
    }

    private void recordFailedTransferCallback(String tenantId, Map<String, String> headers,
                                              String rawBody, String errorMsg) {
        Pool p = poolRef.get();
        BizIdGenerator idGen = idGeneratorRef.get();
        if (p == null || idGen == null) {
            return;
        }
        String safe = errorMsg == null || errorMsg.length() <= 500 ? errorMsg : errorMsg.substring(0, 500);
        p.preparedQuery("""
                        INSERT INTO mall_payment_callback_log
                            (tenant_id, callback_no, channel_code, event_type, event_id,
                             verify_status, process_status, raw_headers_json, raw_body, error_message,
                             received_at, processed_at, created_at)
                        VALUES (?, ?, 'WECHAT_TRANSFER', 'PAYOUT', NULL, 'SIGNATURE_FAILED', 'FAILED',
                                ?, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                        """)
                .execute(Tuple.of(tenantId, idGen.nextId("CB"),
                        encodeHeaders(headers), rawBody, safe));
    }

    private static String encodeHeaders(Map<String, String> headers) {
        var json = new JsonObject();
        if (headers != null) {
            headers.forEach(json::put);
        }
        return json.encode();
    }

    private static Map<String, String> extractHeaders(RoutingContext ctx) {
        var map = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> entry : ctx.request().headers()) {
            map.put(entry.getKey(), entry.getValue());
        }
        return map;
    }

    private static void replyWechat(RoutingContext ctx, int statusCode, String code, String message) {
        if (ctx.response().ended()) {
            return;
        }
        ctx.response()
                .setStatusCode(statusCode)
                .putHeader("Content-Type", "application/json; charset=utf-8")
                .end(new JsonObject().put("code", code).put("message", message).encode());
    }

    private record TransferCbRec(long id, boolean duplicate) {}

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
