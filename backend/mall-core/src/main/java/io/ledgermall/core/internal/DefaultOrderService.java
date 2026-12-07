package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.ConfirmInventoryCommand;
import io.ledgermall.core.command.ListOrdersQuery;
import io.ledgermall.core.command.OrderLineInput;
import io.ledgermall.core.command.PlaceOrderCommand;
import io.ledgermall.core.command.PreviewOrderCommand;
import io.ledgermall.core.command.ReleaseInventoryCommand;
import io.ledgermall.core.command.ReserveInventoryCommand;
import io.ledgermall.core.command.ReserveInventoryLine;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.internal.OrderRepository.SkuSnapshot;
import io.ledgermall.core.model.CouponDiscountType;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MemberAddress;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderPreviewGroup;
import io.ledgermall.core.model.OrderPreviewLine;
import io.ledgermall.core.model.OrderPreviewResult;
import io.ledgermall.core.model.OrderPromoAllocation;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.model.PayOrderDetail;
import io.ledgermall.core.model.PayOrderStatus;
import io.ledgermall.core.model.PaymentCallbackResult;
import io.ledgermall.core.model.PlaceOrderResult;
import io.ledgermall.core.model.SeckillActivity;
import io.ledgermall.core.model.SeckillActivityStatus;
import io.ledgermall.core.model.SeckillItem;
import io.ledgermall.core.model.SeckillItemStatus;
import io.ledgermall.core.model.ShippingTemplateDetail;
import io.ledgermall.core.model.TimeoutCloseResult;
import io.ledgermall.core.model.UserCoupon;
import io.ledgermall.core.model.UserCouponStatus;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.ShippingFeeCalculator;
import io.ledgermall.core.service.ShippingFeeCalculator.ShippingLine;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.DistributionHook;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.GovernancePolicy.MerchantOperationType;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallLedgerPort.LedgerHoldRequest;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantDebtHook;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.OrderLifecycleHook;
import io.ledgermall.core.spi.OrderLifecycleHook.OrderCompletionEvent;
import io.ledgermall.core.spi.OrderLifecycleHook.OrderCompletionItem;
import io.ledgermall.core.spi.OrderSplitStrategy;
import io.ledgermall.core.spi.OrderSplitStrategy.OrderLineSpec;
import io.ledgermall.core.spi.OrderSplitStrategy.OrderSplitGroup;
import io.ledgermall.core.spi.OrderSplitStrategy.OrderSplitPlan;
import io.ledgermall.core.spi.PaymentGateway;
import io.ledgermall.core.spi.PaymentGateway.CallbackPaymentStatus;
import io.ledgermall.core.spi.PaymentGateway.CreatePaymentRequest;
import io.ledgermall.core.spi.PaymentGateway.PaymentInitiation;
import io.ledgermall.core.spi.PaymentGateway.RawPaymentCallback;
import io.ledgermall.core.spi.PaymentGateway.VerifiedPaymentCallback;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
import io.ledgermall.core.spi.PointsDeductionPort;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import io.ledgermall.core.spi.PromoAllocationStrategy.FundingParty;
import io.ledgermall.core.spi.PromoAllocationStrategy.PromoTargetLine;
import io.ledgermall.core.spi.PromoAllocationStrategy.StackedLayerAllocation;
import io.ledgermall.core.spi.PromoAllocationStrategy.StackedLineSummary;
import io.ledgermall.core.spi.PromoAllocationStrategy.StackedPromoInput;
import io.ledgermall.core.spi.PromoAllocationStrategy.StackedPromoLayer;
import io.ledgermall.core.spi.PromoAllocationStrategy.StackedPromoResult;
import io.ledgermall.core.spi.ProportionalPromoAllocator;
import io.ledgermall.core.spi.SeckillLuaPort;
import io.ledgermall.core.spi.SettlementStrategy;
import io.ledgermall.core.spi.SettlementStrategy.SettlementEventType;
import io.ledgermall.core.spi.SettlementStrategy.SettlementLeg;
import io.ledgermall.core.spi.SettlementStrategy.SettlementLineItem;
import io.ledgermall.core.spi.SettlementStrategy.SettlementPlan;
import io.ledgermall.core.spi.SettlementStrategy.SettlementRequest;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlConnection;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.ledgermall.core.internal.MallSql.*;

/**
 * Default reactive implementation of {@link OrderService} enforcing SPI-driven checkout,
 * deterministic lock ordering, out-of-transaction account provisioning, and rollback-before-reread idempotency.
 */
public final class DefaultOrderService implements OrderService {
    private static final Logger LOG = LoggerFactory.getLogger(DefaultOrderService.class);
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

    private static final int DEFAULT_TTL_SECONDS = 900;
    private static final int MAX_TTL_SECONDS = 86_400;
    private static final long HOLD_EXPIRY_GRACE_SECONDS = 300L;
    private static final BigInteger BPS_SCALE = BigInteger.valueOf(10_000L);

    private final Pool pool;
    private final InventoryService inventoryService;
    private final SqlMerchantGuard merchantGuard;
    private final GovernancePolicy governancePolicy;
    private final OrderSplitStrategy orderSplitStrategy;
    private final PromoAllocationStrategy promoAllocationStrategy;
    private final SettlementStrategy settlementStrategy;
    private final PaymentGatewayRegistry paymentGatewayRegistry;
    private final MallLedgerPort ledgerPort;
    private final MallOutboxPort outboxPort;
    private final BizIdGenerator idGenerator;
    private final OrderLifecycleHook lifecycleHook;
    private final MerchantDebtHook merchantDebtHook;
    private final long autoReviewSeconds;
    private final PointsDeductionPort pointsDeductionPort;
    private final SeckillLuaPort seckillLuaPort;
    private final DistributionHook distributionHook;
    private final OrderRepository repository = new OrderRepository();
    private final CouponRepository couponRepository = new CouponRepository();
    private final ShippingTemplateRepository shippingTemplateRepository = new ShippingTemplateRepository();
    private final AfterSaleRepository afterSaleRepository = new AfterSaleRepository();
    private final MemberAddressRepository addressRepository = new MemberAddressRepository();
    private final SeckillRepository seckillRepository = new SeckillRepository();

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
        this.pool = Objects.requireNonNull(pool, "pool");
        this.inventoryService = Objects.requireNonNull(inventoryService, "inventoryService");
        this.merchantGuard = new SqlMerchantGuard(Objects.requireNonNull(scopePolicy, "scopePolicy"));
        this.governancePolicy = Objects.requireNonNull(governancePolicy, "governancePolicy");
        this.orderSplitStrategy = Objects.requireNonNull(orderSplitStrategy, "orderSplitStrategy");
        this.promoAllocationStrategy = Objects.requireNonNull(promoAllocationStrategy, "promoAllocationStrategy");
        this.settlementStrategy = Objects.requireNonNull(settlementStrategy, "settlementStrategy");
        this.paymentGatewayRegistry = Objects.requireNonNull(paymentGatewayRegistry, "paymentGatewayRegistry");
        this.ledgerPort = Objects.requireNonNull(ledgerPort, "ledgerPort");
        this.outboxPort = Objects.requireNonNull(outboxPort, "outboxPort");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
        this.lifecycleHook = lifecycleHook == null ? OrderLifecycleHook.NOOP : lifecycleHook;
        this.merchantDebtHook = merchantDebtHook == null ? MerchantDebtHook.NOOP : merchantDebtHook;
        this.autoReviewSeconds = autoReviewSeconds > 0L ? autoReviewSeconds : DEFAULT_AUTO_REVIEW_SECONDS;
        this.pointsDeductionPort = pointsDeductionPort == null ? PointsDeductionPort.NOOP : pointsDeductionPort;
        this.seckillLuaPort = seckillLuaPort == null ? SeckillLuaPort.NOOP : seckillLuaPort;
        this.distributionHook = distributionHook == null ? DistributionHook.NOOP : distributionHook;
    }

    @Override
    public Future<OrderPreviewResult> previewOrder(MallScope scope, long memberId, PreviewOrderCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(command != null, "command", "command is required");
            String explicitRegionCode = normalizeRegionCode(command.receiverRegionCode());
            return resolveAddressSnapshot(scope.tenantId(), memberId, command.addressId(),
                    null, null, null, null, null, null, explicitRegionCode, false)
                    .compose(snap -> buildCheckoutPlan(scope, memberId, command.items(), command.fromCart(),
                            command.couponNo(), command.couponNos(), command.pointsToUse(),
                            command.seckillActivityId(), snap.candidateRegionCodes()).map(CheckoutPlan::preview));
        });
    }

    @Override
    public Future<PlaceOrderResult> placeOrder(MallScope scope, long memberId, PlaceOrderCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(command != null, "command", "command is required");
            String idempotencyKey = requireNonBlank(command.idempotencyKey(), "idempotencyKey", 128);
            String buyerRemark = normalizeOptional(command.buyerRemark(), "buyerRemark", 255);
            String explicitRegionCode = normalizeRegionCode(command.receiverRegionCode());
            String payChannel = normalizePayChannel(command.payChannel());
            String tradeType = normalizeOptional(command.tradeType(), "tradeType", 24);
            String openId = normalizeOptional(command.openId(), "openId", 128);
            String returnUrl = normalizeOptional(command.returnUrl(), "returnUrl", 512);
            int ttlSeconds = command.ttlSeconds() == null ? DEFAULT_TTL_SECONDS : command.ttlSeconds();
            require(ttlSeconds >= 1 && ttlSeconds <= MAX_TTL_SECONDS, "ttlSeconds",
                    "ttlSeconds must be between 1 and " + MAX_TTL_SECONDS);

            Future<Void> channelCheckFuture = Future.succeededFuture();
            if (!LEDGER_BALANCE_CHANNEL.equals(payChannel)) {
                PaymentGateway gateway = paymentGatewayRegistry.require(payChannel);
                if (!gateway.isConfigured()) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel",
                            "Payment channel is not configured: " + payChannel));
                }
                channelCheckFuture = repository.isPaymentChannelEnabled(pool, scope.tenantId(), payChannel)
                        .compose(enabled -> Boolean.TRUE.equals(enabled)
                                ? Future.succeededFuture()
                                : Future.failedFuture(new MallException(
                                        MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel",
                                        "Payment channel is disabled: " + payChannel)));
            }

            // Phase A (outside transaction): fast-path idempotency check, then address/pricing/split/promo and account setup.
            return channelCheckFuture.compose(ignored ->
                    repository.findPayOrderByIdempotencyKey(pool, scope.tenantId(), memberId, idempotencyKey))
                    .compose(existing -> {
                        if (existing != null) {
                            return loadPayOrderDetails(scope.tenantId(), existing)
                                    .map(details -> new PlaceOrderResult(existing, details, null, true))
                                    .compose(res -> completePlaceOrderPhaseC(scope, res, openId, returnUrl));
                        }
                        return resolveAddressSnapshot(scope.tenantId(), memberId, command.addressId(),
                                        command.receiverName(), command.receiverMobile(), command.receiverAddress(),
                                        command.receiverProvince(), command.receiverCity(), command.receiverDistrict(),
                                        explicitRegionCode, true)
                                .compose(addressSnap -> buildCheckoutPlan(scope, memberId, command.items(),
                                                command.fromCart(), command.couponNo(), command.couponNos(),
                                                command.pointsToUse(), command.seckillActivityId(),
                                                addressSnap.candidateRegionCodes())
                                        .recover(cause -> repository.findPayOrderByIdempotencyKey(
                                                        pool, scope.tenantId(), memberId, idempotencyKey)
                                                .compose(replayed -> {
                                                    if (replayed != null) {
                                                        return Future.failedFuture(new EarlyIdemReplaySignal(replayed));
                                                    }
                                                    return Future.failedFuture(cause);
                                                }))
                                        .compose(plan -> {
                                            boolean needsHold = LEDGER_BALANCE_CHANNEL.equals(payChannel)
                                                    && plan.preview().payAmountCents() > 0L;
                                            Future<Map<String, String>> accountsFuture = needsHold
                                                    ? ledgerPort.ensureAccounts(scope, List.of(
                                                            new AccountSpec("BUYER_BALANCE", memberId,
                                                                    plan.preview().currency())))
                                                    : Future.succeededFuture(Map.of());
                                            return accountsFuture.compose(resolvedAccounts -> reserveSeckillLuaIfNeeded(
                                                    scope, memberId, plan).compose(reservedLua ->
                                                    executePlaceOrderTx(
                                                            scope, memberId, idempotencyKey, payChannel, tradeType,
                                                            openId, returnUrl, ttlSeconds,
                                                            addressSnap, buyerRemark,
                                                            command.fromCart(), plan, resolvedAccounts)
                                                            .recover(cause -> releaseSeckillLuaIfReserved(
                                                                    scope, memberId, reservedLua)
                                                                    .transform(ignored -> Future.failedFuture(cause)))));
                                        }))
                                .recover(cause -> {
                                    if (cause instanceof EarlyIdemReplaySignal sig) {
                                        return loadPayOrderDetails(scope.tenantId(), sig.payOrder())
                                                .map(details -> new PlaceOrderResult(sig.payOrder(), details, null, true))
                                                .compose(res -> completePlaceOrderPhaseC(scope, res, openId, returnUrl));
                                    }
                                    return Future.failedFuture(cause);
                                });
                    });
        });
    }

    @Override
    public Future<PaymentCallbackResult> handlePaymentCallback(MallScope scope, String channel,
                                                               RawPaymentCallback rawCallback) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(rawCallback != null, "rawCallback", "rawCallback is required");
            String channelCode = requireNonBlank(channel, "channel", 32);
            PaymentGateway gateway = paymentGatewayRegistry.require(channelCode);
            return gateway.verifyAndParseCallback(scope, rawCallback)
                    .compose(verified -> captureVerifiedPayment(scope, channelCode, verified));
        });
    }

    @Override
    public Future<PaymentCallbackResult> captureVerifiedPayment(MallScope scope, String channel,
                                                                VerifiedPaymentCallback verified) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(verified != null, "verified", "verified callback is required");
            String channelCode = requireNonBlank(channel, "channel", 32);
            if (verified.status() != CallbackPaymentStatus.SUCCEEDED) {
                return loadPayOrderAndOrders(scope.tenantId(), verified.payOrderNo())
                        .map(loaded -> new PaymentCallbackResult(loaded.payOrder(), loaded.orders(), false));
            }
            return capturePayment(scope, verified.payOrderNo(), channelCode,
                    verified.gatewayTradeNo(), verified.paidAmountCents(), null);
        });
    }

    @Override
    public Future<PayOrderDetail> getMemberPayOrder(MallScope scope, long memberId, String payOrderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedPayOrderNo = requireNonBlank(payOrderNo, "payOrderNo", 64);
            return loadPayOrderAndOrders(scope.tenantId(), normalizedPayOrderNo).map(loaded -> {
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
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            int safeLimit = Math.max(1, Math.min(200, limit));
            return repository.listExpiredUnpaidExternalPayOrders(pool, scope.tenantId(), safeLimit);
        });
    }

    @Override
    public Future<Void> touchPayOrderLastQueried(MallScope scope, long payOrderId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            return repository.touchPayOrderLastQueried(pool, scope.tenantId(), payOrderId);
        });
    }

    @Override
    public Future<PaymentCallbackResult> confirmBalancePayment(MallScope scope, long memberId, String payOrderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedPayOrderNo = requireNonBlank(payOrderNo, "payOrderNo", 64);
            return loadPayOrderAndOrders(scope.tenantId(), normalizedPayOrderNo).compose(loaded -> {
                PayOrder payOrder = loaded.payOrder();
                if (payOrder.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo",
                            "PayOrder not found: " + normalizedPayOrderNo));
                }
                if (!LEDGER_BALANCE_CHANNEL.equals(payOrder.payChannel())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_STATE_CONFLICT, "payChannel",
                            "PayOrder channel is not LEDGER_BALANCE: " + payOrder.payChannel()));
                }
                return capturePayment(scope, normalizedPayOrderNo, LEDGER_BALANCE_CHANNEL,
                        null, payOrder.payAmountCents(), memberId);
            });
        });
    }

    @Override
    public Future<PayOrder> cancelPayOrder(MallScope scope, long memberId, String payOrderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedPayOrderNo = requireNonBlank(payOrderNo, "payOrderNo", 64);
            return closePayOrderInternal(scope, memberId, normalizedPayOrderNo, "BUYER_CANCELLED", false)
                    .compose(ignored -> repository.findPayOrderByNo(pool, scope.tenantId(), normalizedPayOrderNo));
        });
    }

    @Override
    public Future<TimeoutCloseResult> timeoutClosePayOrder(MallScope scope, String payOrderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedPayOrderNo = requireNonBlank(payOrderNo, "payOrderNo", 64);
            return repository.findPayOrderByNo(pool, scope.tenantId(), normalizedPayOrderNo).compose(payOrder -> {
                if (payOrder == null || payOrder.status() != PayOrderStatus.UNPAID) {
                    return closePayOrderInternal(scope, null, normalizedPayOrderNo, "PAYMENT_TIMEOUT", true);
                }
                if (LEDGER_BALANCE_CHANNEL.equals(payOrder.payChannel())
                        || DEFAULT_PAY_CHANNEL.equals(payOrder.payChannel())) {
                    return closePayOrderInternal(scope, null, normalizedPayOrderNo, "PAYMENT_TIMEOUT", true);
                }
                PaymentGateway gateway = paymentGatewayRegistry.find(payOrder.payChannel()).orElse(null);
                if (gateway == null || !gateway.isConfigured()) {
                    return closePayOrderInternal(scope, null, normalizedPayOrderNo, "PAYMENT_TIMEOUT", true);
                }
                // Paid-wins invariant: query upstream before closing expired external PayOrder
                return gateway.queryOrder(scope, new PaymentGateway.GatewayOrderQueryRequest(
                                payOrder.payOrderNo(), payOrder.gatewayTradeNo()))
                        .compose(queryRes -> {
                            if (queryRes.status() == CallbackPaymentStatus.SUCCEEDED) {
                                return capturePayment(scope, payOrder.payOrderNo(), payOrder.payChannel(),
                                                queryRes.gatewayTradeNo(), queryRes.paidAmountCents(), null)
                                        .map(ignored -> new TimeoutCloseResult(
                                                payOrder.payOrderNo(), false, PayOrderStatus.PAID));
                            }
                            return gateway.closeOrder(scope, new PaymentGateway.GatewayCloseRequest(
                                            payOrder.payOrderNo(), payOrder.gatewayTradeNo()))
                                    .recover(ignored -> Future.succeededFuture(new PaymentGateway.GatewayCloseResult(
                                            payOrder.payOrderNo(), false, "close_error")))
                                    .compose(closeRes -> {
                                        if (!closeRes.closed()) {
                                            return gateway.queryOrder(scope, new PaymentGateway.GatewayOrderQueryRequest(
                                                            payOrder.payOrderNo(), payOrder.gatewayTradeNo()))
                                                    .compose(recheck -> {
                                                        if (recheck.status() == CallbackPaymentStatus.SUCCEEDED) {
                                                            return capturePayment(scope, payOrder.payOrderNo(),
                                                                            payOrder.payChannel(),
                                                                            recheck.gatewayTradeNo(),
                                                                            recheck.paidAmountCents(), null)
                                                                    .map(ignored -> new TimeoutCloseResult(
                                                                            payOrder.payOrderNo(), false,
                                                                            PayOrderStatus.PAID));
                                                        }
                                                        return closePayOrderInternal(scope, null, normalizedPayOrderNo,
                                                                "PAYMENT_TIMEOUT", true);
                                                    });
                                        }
                                        return closePayOrderInternal(scope, null, normalizedPayOrderNo,
                                                "PAYMENT_TIMEOUT", true);
                                    });
                        })
                        .recover(cause -> {
                            LOG.warn("Upstream queryOrder failed during timeout close for {}; leaving UNPAID for compensator",
                                    normalizedPayOrderNo, cause);
                            return Future.succeededFuture(new TimeoutCloseResult(
                                    normalizedPayOrderNo, false, PayOrderStatus.UNPAID));
                        });
            });
        });
    }

    @Override
    public Future<OrderDetail> completeOrder(MallScope scope, long memberId, String orderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);

            // Phase A (outside transaction): validate ownership/state, compute settlement plan, ensure ledger accounts.
            return repository.findOrderByNo(pool, scope.tenantId(), normalizedOrderNo).compose(order -> {
                if (order == null || order.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + normalizedOrderNo));
                }
                if (order.status() == OrderStatus.COMPLETED) {
                    return loadOrderDetail(scope.tenantId(), order);
                }
                return prepareOrderCompletion(scope, order)
                        .compose(prep -> executeCompleteOrderTx(scope, memberId, normalizedOrderNo, prep, false));
            });
        });
    }

    @Override
    public Future<Void> autoConfirmOrder(MallScope scope, String orderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);
            return repository.findOrderByNo(pool, scope.tenantId(), normalizedOrderNo).compose(order -> {
                if (order == null || order.status() != OrderStatus.SHIPPED) {
                    return Future.succeededFuture();
                }
                return afterSaleRepository.countInFlightByOrderId(pool, scope.tenantId(), order.id())
                        .compose(inFlightCount -> {
                            if (inFlightCount > 0L) {
                                LOG.info("Skipping auto-confirm for order {} due to {} in-flight after-sale(s)",
                                        normalizedOrderNo, inFlightCount);
                                return Future.succeededFuture();
                            }
                            long remainingPay = order.payableAmountCents() - order.refundedAmountCents();
                            if (remainingPay <= 0L) {
                                return Future.succeededFuture();
                            }
                            return prepareOrderCompletion(scope, order)
                                    .compose(prep -> executeCompleteOrderTx(
                                            scope, order.memberId(), normalizedOrderNo, prep, true))
                                    .mapEmpty();
                        });
            });
        });
    }

    private Future<PreparedSettlement> prepareOrderCompletion(MallScope scope, MallOrder order) {
        long remainingPay = order.payableAmountCents() - order.refundedAmountCents();
        if (remainingPay <= 0L) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.ORDER_STATE_CONFLICT, "status",
                    "Fully refunded order cannot be completed"));
        }
        if (order.status() != OrderStatus.PAID && order.status() != OrderStatus.SHIPPED) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.ORDER_STATE_CONFLICT, "status",
                    "Order cannot be completed in status " + order.status()));
        }
        return repository.findItemsByOrderId(pool, scope.tenantId(), order.id()).compose(items -> {
            if (order.status() == OrderStatus.PAID
                    && items.stream().anyMatch(i -> i.itemType() == ItemType.PHYSICAL)) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.ORDER_STATE_CONFLICT, "status",
                        "Physical order must be shipped before completion"));
            }
            long remainingPlatformPromo = Math.max(0L,
                    order.platformDiscountCents() - order.refundedPlatformPromoCents());
            long remainingMerchantPromo = Math.max(0L,
                    order.merchantDiscountCents() - sumRefundedMerchantDiscount(items));
            List<Long> spuIds = items.stream().map(OrderItem::spuId).distinct().toList();
            return Future.all(
                            repository.findSpuCategoryIds(pool, scope.tenantId(), spuIds),
                            repository.findPayOrderByNo(pool, scope.tenantId(), order.payOrderNo()))
                    .compose(all -> {
                        Map<Long, Long> categoriesBySpu = all.resultAt(0);
                        PayOrder payOrder = all.resultAt(1);
                        String currency = payOrder != null ? payOrder.currency() : DEFAULT_CURRENCY;
                        var lineItems = new ArrayList<SettlementLineItem>(items.size());
                        for (OrderItem item : items) {
                            Long categoryId = categoriesBySpu.get(item.spuId());
                            if (categoryId == null || categoryId <= 0L) {
                                continue;
                            }
                            long lineRemainingPay = Math.max(0L,
                                    item.payableAmountCents() - item.refundedAmountCents());
                            long lineRemainingPromo = Math.max(0L,
                                    item.platformDiscountCents() - item.refundedPlatformDiscountCents());
                            long lineGrossBase = Math.addExact(lineRemainingPay, lineRemainingPromo);
                            lineItems.add(new SettlementLineItem(
                                    item.id(), item.spuId(), categoryId, lineGrossBase));
                        }
                        return settlementStrategy.planSettlement(scope, new SettlementRequest(
                                        SettlementEventType.ORDER_COMPLETED,
                                        order.orderNo(),
                                        order.merchantId(),
                                        remainingPay,
                                        remainingPlatformPromo,
                                        remainingMerchantPromo,
                                        null,
                                        true,
                                        null,
                                        null,
                                        null,
                                        null,
                                        lineItems))
                                .compose(plan -> {
                                    List<AccountSpec> specs = collectOrderCompletionAccountSpecs(
                                            plan, currency, order.merchantId());
                                    return Future.all(
                                                    ledgerPort.ensureAccounts(scope, specs),
                                                    distributionHook.prepareOrderCompletionAccounts(
                                                            scope, order, payOrder, items))
                                            .compose(accAll -> {
                                                Map<String, String> baseAccounts = accAll.resultAt(0);
                                                List<AccountSpec> distSpecs = accAll.resultAt(1);
                                                if (distSpecs == null || distSpecs.isEmpty()) {
                                                    return Future.succeededFuture(new PreparedSettlement(
                                                            order.merchantId(), currency, payOrder, plan,
                                                            baseAccounts, remainingPay, remainingPlatformPromo));
                                                }
                                                return ledgerPort.ensureAccounts(scope, distSpecs)
                                                        .map(distAccounts -> {
                                                            var merged = new LinkedHashMap<String, String>(baseAccounts);
                                                            merged.putAll(distAccounts);
                                                            return new PreparedSettlement(
                                                                    order.merchantId(), currency, payOrder, plan,
                                                                    Map.copyOf(merged), remainingPay,
                                                                    remainingPlatformPromo);
                                                        });
                                            });
                                });
                    });
        });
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
                return loadOrderDetail(scope.tenantId(), order);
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
                        return loadOrderDetail(scope.tenantId(), order);
                    }));
        });
    }

    // ---- Checkout planning (Phase A pure read) ----

    private Future<CheckoutPlan> buildCheckoutPlan(MallScope scope, long memberId, List<OrderLineInput> rawItems,
                                                   boolean fromCart, String rawCouponNo, List<String> rawCouponNos,
                                                   long pointsToUse, Long seckillActivityId,
                                                   List<String> regionCodes) {
        if (pointsToUse < 0L) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "pointsToUse", "pointsToUse must be >= 0"));
        }
        return repository.findMemberStatus(pool, scope.tenantId(), memberId).compose(memberStatus -> {
            if (memberStatus == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.MEMBER_NOT_FOUND, "memberId", "Member not found: " + memberId));
            }
            if (!"ACTIVE".equals(memberStatus)) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.MEMBER_FROZEN, "memberId", "Member account is " + memberStatus));
            }
            Future<List<OrderLineInput>> linesFuture = fromCart
                    ? repository.findSelectedCartLines(pool, scope.tenantId(), memberId)
                    : Future.succeededFuture(rawItems);
            return linesFuture.compose(inputLines -> {
                if (inputLines == null || inputLines.isEmpty()) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.INVALID_ARGUMENT, fromCart ? "fromCart" : "items",
                            fromCart ? "No selected items in cart" : "Order items must not be empty"));
                }
                List<OrderLineInput> sortedInputs = validateAndSortInputs(inputLines);
                List<Long> skuIds = sortedInputs.stream().map(OrderLineInput::skuId).toList();
                return repository.findSkuSnapshots(pool, scope.tenantId(), skuIds)
                        .compose(snapshots -> evaluateAndPrice(
                                scope, memberId, sortedInputs, snapshots, rawCouponNo, rawCouponNos,
                                pointsToUse, seckillActivityId, regionCodes));
            });
        });
    }

    private Future<CheckoutPlan> evaluateAndPrice(MallScope scope, long memberId, List<OrderLineInput> sortedInputs,
                                                  Map<Long, SkuSnapshot> snapshots, String rawCouponNo,
                                                  List<String> rawCouponNos, long pointsToUse,
                                                  Long seckillActivityId, List<String> regionCodes) {
        if (seckillActivityId != null) {
            return evaluateSeckillAndPrice(scope, memberId, sortedInputs, snapshots,
                    rawCouponNo, rawCouponNos, pointsToUse, seckillActivityId, regionCodes);
        }

        var lineSpecs = new ArrayList<OrderLineSpec>(sortedInputs.size());
        var merchantIds = new TreeSet<Long>();
        var shippingTemplateIds = new TreeSet<Long>();
        for (OrderLineInput input : sortedInputs) {
            SkuSnapshot snap = snapshots.get(input.skuId());
            if (snap == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.SKU_NOT_FOUND, "skuId", "SKU not found: " + input.skuId()));
            }
            if (!"ACTIVE".equals(snap.skuStatus())
                    || !"ON_SALE".equals(snap.saleStatus())
                    || !"APPROVED".equals(snap.auditStatus())) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PRODUCT_NOT_AVAILABLE, "skuId",
                        "SKU is not available for purchase: " + input.skuId()));
            }
            long subtotal = Math.multiplyExact(snap.salePriceCents(), (long) input.quantity());
            lineSpecs.add(new OrderLineSpec(snap.skuId(), snap.merchantId(), snap.salePriceCents(),
                    input.quantity(), subtotal));
            merchantIds.add(snap.merchantId());
            if (snap.itemType() == ItemType.PHYSICAL && snap.shippingTemplateId() != null) {
                shippingTemplateIds.add(snap.shippingTemplateId());
            }
        }

        Future<Void> govChain = evaluateMerchantsGovernance(scope, merchantIds);
        Future<Map<Long, ShippingTemplateDetail>> templatesFuture = shippingTemplateIds.isEmpty()
                ? Future.succeededFuture(Map.of())
                : shippingTemplateRepository.findDetailsByIds(pool, scope.tenantId(), shippingTemplateIds);

        List<String> normalizedCouponNos = mergeCouponNos(rawCouponNo, rawCouponNos);

        return govChain.compose(ignored -> templatesFuture)
                .compose(templatesById -> orderSplitStrategy.split(scope, lineSpecs).compose(splitPlan -> {
                    Future<List<UserCoupon>> couponsFuture = normalizedCouponNos.isEmpty()
                            ? Future.succeededFuture(List.of())
                            : loadAndValidateCoupons(scope.tenantId(), memberId, normalizedCouponNos, splitPlan);
                    return couponsFuture.compose(coupons ->
                            planStackedPromos(scope, memberId, splitPlan, coupons, pointsToUse)
                                    .map(stacked -> assembleCheckoutPlan(
                                            splitPlan, snapshots, coupons, stacked.result(),
                                            stacked.pointsUsed(), stacked.pointsDiscountCents(),
                                            null, templatesById, regionCodes)));
                }));
    }

    private Future<CheckoutPlan> evaluateSeckillAndPrice(MallScope scope, long memberId,
                                                         List<OrderLineInput> sortedInputs,
                                                         Map<Long, SkuSnapshot> snapshots,
                                                         String rawCouponNo, List<String> rawCouponNos,
                                                         long pointsToUse, long seckillActivityId,
                                                         List<String> regionCodes) {
        if (seckillActivityId <= 0L) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "seckillActivityId", "seckillActivityId must be positive"));
        }
        if ((rawCouponNo != null && !rawCouponNo.isBlank())
                || (rawCouponNos != null && rawCouponNos.stream().anyMatch(c -> c != null && !c.isBlank()))
                || pointsToUse > 0L) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.SECKILL_PROMO_NOT_ALLOWED, "couponNo",
                    "Seckill orders cannot stack coupons or points"));
        }
        String tenantId = scope.tenantId();
        return Future.all(
                        seckillRepository.findActivityById(pool, tenantId, seckillActivityId),
                        seckillRepository.findItemsByActivityId(pool, tenantId, seckillActivityId, true))
                .compose(all -> {
                    SeckillActivity activity = all.resultAt(0);
                    List<SeckillItem> actItems = all.resultAt(1);
                    if (activity == null) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.SECKILL_ACTIVITY_NOT_FOUND, "seckillActivityId",
                                "Seckill activity not found: " + seckillActivityId));
                    }
                    Instant now = Instant.now();
                    if (activity.status() != SeckillActivityStatus.ACTIVE
                            || now.isBefore(activity.startAt())
                            || !now.isBefore(activity.endAt())) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.SECKILL_NOT_ACTIVE, "seckillActivityId",
                                "Seckill activity is not active: " + seckillActivityId));
                    }
                    var bySku = new LinkedHashMap<Long, SeckillItem>();
                    for (SeckillItem item : actItems) {
                        bySku.put(item.skuId(), item);
                    }
                    var lineSpecs = new ArrayList<OrderLineSpec>(sortedInputs.size());
                    var merchantIds = new TreeSet<Long>();
                    var shippingTemplateIds = new TreeSet<Long>();
                    var reservedSeckillSpecs = new ArrayList<SeckillLinePlan>(sortedInputs.size());
                    for (OrderLineInput input : sortedInputs) {
                        SkuSnapshot snap = snapshots.get(input.skuId());
                        if (snap == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.SKU_NOT_FOUND, "skuId", "SKU not found: " + input.skuId()));
                        }
                        if (!"ACTIVE".equals(snap.skuStatus())
                                || !"ON_SALE".equals(snap.saleStatus())
                                || !"APPROVED".equals(snap.auditStatus())) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.PRODUCT_NOT_AVAILABLE, "skuId",
                                    "SKU is not available for purchase: " + input.skuId()));
                        }
                        SeckillItem sItem = bySku.get(input.skuId());
                        if (sItem == null || sItem.status() != SeckillItemStatus.ACTIVE) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.SECKILL_ITEM_NOT_FOUND, "skuId",
                                    "SKU is not part of active seckill activity: " + input.skuId()));
                        }
                        if (input.quantity() > sItem.onceLimit()) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.SECKILL_ONCE_LIMIT_EXCEEDED, "quantity",
                                    "Quantity " + input.quantity() + " exceeds onceLimit " + sItem.onceLimit()));
                        }
                        long unitPrice = sItem.seckillPriceCents();
                        long subtotal = Math.multiplyExact(unitPrice, (long) input.quantity());
                        lineSpecs.add(new OrderLineSpec(snap.skuId(), snap.merchantId(), unitPrice,
                                input.quantity(), subtotal));
                        merchantIds.add(snap.merchantId());
                        if (snap.itemType() == ItemType.PHYSICAL && snap.shippingTemplateId() != null) {
                            shippingTemplateIds.add(snap.shippingTemplateId());
                        }
                        reservedSeckillSpecs.add(new SeckillLinePlan(activity, sItem, input.quantity()));
                    }
                    Future<Void> govChain = evaluateMerchantsGovernance(scope, merchantIds);
                    Future<Map<Long, ShippingTemplateDetail>> templatesFuture = shippingTemplateIds.isEmpty()
                            ? Future.succeededFuture(Map.of())
                            : shippingTemplateRepository.findDetailsByIds(pool, tenantId, shippingTemplateIds);
                    return govChain.compose(ignored -> templatesFuture)
                            .compose(templatesById -> orderSplitStrategy.split(scope, lineSpecs)
                                    .map(splitPlan -> assembleCheckoutPlan(
                                            splitPlan, snapshots, List.of(), null, 0L, 0L,
                                            new SeckillCheckoutPlan(activity, reservedSeckillSpecs),
                                            templatesById, regionCodes)));
                });
    }

    private Future<Void> evaluateMerchantsGovernance(MallScope scope, TreeSet<Long> merchantIds) {
        Future<Void> govChain = Future.succeededFuture();
        for (Long merchantId : merchantIds) {
            govChain = govChain.compose(ignored -> governancePolicy.evaluateMerchantOperation(
                    scope, merchantId, MerchantOperationType.ACCEPT_ORDER).compose(decision -> {
                if (!decision.allowed()) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId", decision.reason()));
                }
                return Future.succeededFuture();
            }));
        }
        return govChain;
    }

    private static List<String> mergeCouponNos(String rawCouponNo, List<String> rawCouponNos) {
        var set = new LinkedHashSet<String>();
        String single = normalizeOptional(rawCouponNo, "couponNo", 64);
        if (single != null) {
            set.add(single);
        }
        if (rawCouponNos != null) {
            for (String raw : rawCouponNos) {
                String norm = normalizeOptional(raw, "couponNos", 64);
                if (norm != null) {
                    set.add(norm);
                }
            }
        }
        return List.copyOf(set);
    }

    private Future<List<UserCoupon>> loadAndValidateCoupons(String tenantId, long memberId,
                                                            List<String> couponNos, OrderSplitPlan splitPlan) {
        return couponRepository.findUserCouponsByNos(pool, tenantId, couponNos).map(found -> {
            var byNo = new LinkedHashMap<String, UserCoupon>();
            for (UserCoupon uc : found) {
                byNo.put(uc.couponNo(), uc);
            }
            var involvedMerchants = new HashSet<Long>();
            for (OrderSplitGroup g : splitPlan.groups()) {
                involvedMerchants.add(g.merchantId());
            }
            Instant now = Instant.now();
            UserCoupon platformCoupon = null;
            var storeCouponsByMerchant = new LinkedHashMap<Long, UserCoupon>();
            for (String no : couponNos) {
                UserCoupon uc = byNo.get(no);
                if (uc == null || uc.memberId() != memberId) {
                    throw new MallException(MallErrorCode.COUPON_NOT_FOUND, "couponNo", "Coupon not found: " + no);
                }
                if (uc.status() != UserCouponStatus.AVAILABLE
                        || now.isBefore(uc.validFrom())
                        || now.isAfter(uc.validTo())) {
                    throw new MallException(MallErrorCode.COUPON_NOT_AVAILABLE, "couponNo",
                            "Coupon is not available: " + no);
                }
                if (uc.merchantId() == 0L) {
                    if (platformCoupon != null) {
                        throw new MallException(MallErrorCode.COUPON_STACK_CONFLICT, "couponNos",
                                "At most 1 platform coupon can be applied per order");
                    }
                    platformCoupon = uc;
                } else {
                    if (!involvedMerchants.contains(uc.merchantId())) {
                        throw new MallException(MallErrorCode.COUPON_MERCHANT_MISMATCH, "couponNo",
                                "Coupon does not apply to any selected merchant: " + no);
                    }
                    if (storeCouponsByMerchant.containsKey(uc.merchantId())) {
                        throw new MallException(MallErrorCode.COUPON_STACK_CONFLICT, "couponNos",
                                "At most 1 store coupon per merchant can be applied: merchantId="
                                        + uc.merchantId());
                    }
                    storeCouponsByMerchant.put(uc.merchantId(), uc);
                }
            }
            // Strict stacking order: platform coupon first, then store coupons sorted by merchantId ASC
            var ordered = new ArrayList<UserCoupon>(couponNos.size());
            if (platformCoupon != null) {
                ordered.add(platformCoupon);
            }
            storeCouponsByMerchant.keySet().stream().sorted()
                    .forEach(mId -> ordered.add(storeCouponsByMerchant.get(mId)));
            return List.copyOf(ordered);
        });
    }

    private Future<StackedPromoBundle> planStackedPromos(MallScope scope, long memberId, OrderSplitPlan splitPlan,
                                                         List<UserCoupon> orderedCoupons, long pointsToUse) {
        if (orderedCoupons.isEmpty() && pointsToUse == 0L) {
            return Future.succeededFuture(new StackedPromoBundle(null, 0L, 0L));
        }
        var baseLines = new ArrayList<PromoTargetLine>();
        for (OrderSplitGroup group : splitPlan.groups()) {
            for (OrderLineSpec line : group.lines()) {
                baseLines.add(new PromoTargetLine(line.skuId(), group.merchantId(), line.subtotalCents(), true));
            }
        }
        int n = baseLines.size();
        long[] remaining = new long[n];
        for (int i = 0; i < n; i++) {
            remaining[i] = baseLines.get(i).subtotalCents();
        }

        var layers = new ArrayList<StackedPromoLayer>();
        // Layer 1 (platform coupon) then Layer 2 (store coupons sorted by merchantId ASC)
        for (UserCoupon coupon : orderedCoupons) {
            long eligibleRemaining = 0L;
            var layerLines = new ArrayList<PromoTargetLine>(n);
            for (int i = 0; i < n; i++) {
                PromoTargetLine base = baseLines.get(i);
                boolean eligible = coupon.merchantId() == 0L || coupon.merchantId() == base.merchantId();
                if (eligible) {
                    eligibleRemaining = Math.addExact(eligibleRemaining, remaining[i]);
                }
                layerLines.add(new PromoTargetLine(base.lineId(), base.merchantId(), remaining[i], eligible));
            }
            if (eligibleRemaining < coupon.thresholdCents()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.COUPON_THRESHOLD_NOT_MET, "couponNo",
                        "Eligible amount " + eligibleRemaining + " does not meet coupon threshold "
                                + coupon.thresholdCents() + " for " + coupon.couponNo()));
            }
            long rawDiscount = computeCouponDiscount(coupon, eligibleRemaining);
            long layerDiscount = Math.min(rawDiscount, eligibleRemaining);
            if (layerDiscount > 0L) {
                long[] stepDiscounts = ProportionalPromoAllocator.allocateBySubtotal(layerDiscount, layerLines);
                for (int i = 0; i < n; i++) {
                    remaining[i] = Math.subtractExact(remaining[i], stepDiscounts[i]);
                }
            }
            String promoType = coupon.merchantId() == 0L ? "PLATFORM_COUPON" : "MERCHANT_COUPON";
            layers.add(new StackedPromoLayer(
                    promoType,
                    coupon.templateId(),
                    coupon.couponNo(),
                    coupon.merchantId(),
                    layerDiscount,
                    coupon.fundingParty(),
                    coupon.platformShareBps()));
        }

        // Layer 3: Points deduction based on remaining payable goods subtotal
        long totalRemaining = 0L;
        for (int i = 0; i < n; i++) {
            totalRemaining = Math.addExact(totalRemaining, remaining[i]);
        }
        Future<Long> pointsFuture = pointsToUse > 0L
                ? pointsDeductionPort.previewDeduction(pool, scope, memberId, pointsToUse, totalRemaining)
                : Future.succeededFuture(0L);

        return pointsFuture.compose(actualPointsUsed -> {
            long pointsDiscountCents = Math.max(0L, actualPointsUsed);
            if (pointsDiscountCents > 0L) {
                layers.add(new StackedPromoLayer(
                        "POINTS_DEDUCT",
                        0L,
                        null,
                        0L,
                        pointsDiscountCents,
                        FundingParty.PLATFORM,
                        10_000));
            }
            if (layers.isEmpty()) {
                return Future.succeededFuture(new StackedPromoBundle(null, 0L, 0L));
            }
            return promoAllocationStrategy.allocateStacked(scope, new StackedPromoInput(baseLines, layers))
                    .map(res -> new StackedPromoBundle(res, pointsDiscountCents, pointsDiscountCents));
        });
    }

    private static long computeCouponDiscount(UserCoupon coupon, long eligibleSubtotal) {
        long raw = switch (coupon.discountType()) {
            case FIXED_AMOUNT -> coupon.discountValue();
            case PERCENTAGE -> BigInteger.valueOf(eligibleSubtotal)
                    .multiply(BigInteger.valueOf(coupon.discountValue()))
                    .divide(BPS_SCALE)
                    .longValueExact();
        };
        if (coupon.maxDiscountCents() > 0L) {
            raw = Math.min(raw, coupon.maxDiscountCents());
        }
        return Math.max(0L, raw);
    }

    private static CheckoutPlan assembleCheckoutPlan(OrderSplitPlan splitPlan, Map<Long, SkuSnapshot> snapshots,
                                                     List<UserCoupon> coupons, StackedPromoResult promoResult,
                                                     long pointsUsed, long pointsDiscountCents,
                                                     SeckillCheckoutPlan seckillPlan,
                                                     Map<Long, ShippingTemplateDetail> templatesById,
                                                     List<String> regionCodes) {
        var summaryBySku = new LinkedHashMap<Long, StackedLineSummary>();
        var layerAllocsBySku = new LinkedHashMap<Long, List<StackedLayerAllocation>>();
        if (promoResult != null) {
            for (StackedLineSummary summary : promoResult.lineSummaries()) {
                summaryBySku.put(summary.lineId(), summary);
            }
            for (StackedLayerAllocation alloc : promoResult.layerAllocations()) {
                layerAllocsBySku.computeIfAbsent(alloc.lineId(), ignored -> new ArrayList<>()).add(alloc);
            }
        }

        var previewGroups = new ArrayList<OrderPreviewGroup>(splitPlan.groups().size());
        long totalGoods = 0L;
        long totalShipping = 0L;
        long totalDiscount = 0L;
        long totalPlatformDiscount = 0L;
        long totalMerchantDiscount = 0L;

        for (OrderSplitGroup group : splitPlan.groups()) {
            var previewLines = new ArrayList<OrderPreviewLine>(group.lines().size());
            var shippingLines = new ArrayList<ShippingLine>(group.lines().size());
            long groupGoods = 0L;
            long groupDiscount = 0L;
            long groupPlatformDiscount = 0L;
            long groupMerchantDiscount = 0L;

            for (OrderLineSpec line : group.lines()) {
                SkuSnapshot snap = snapshots.get(line.skuId());
                StackedLineSummary summary = summaryBySku.get(line.skuId());
                long lineDiscount = summary != null ? summary.totalDiscountCents() : 0L;
                long linePlatform = summary != null ? summary.platformBearCents() : 0L;
                long lineMerchant = summary != null ? summary.merchantBearCents() : 0L;
                long linePayable = line.subtotalCents() - lineDiscount;

                groupGoods = Math.addExact(groupGoods, line.subtotalCents());
                groupDiscount = Math.addExact(groupDiscount, lineDiscount);
                groupPlatformDiscount = Math.addExact(groupPlatformDiscount, linePlatform);
                groupMerchantDiscount = Math.addExact(groupMerchantDiscount, lineMerchant);

                shippingLines.add(new ShippingLine(
                        snap.itemType(), snap.shippingTemplateId(), line.subtotalCents(),
                        line.quantity(), snap.weightGrams()));

                previewLines.add(new OrderPreviewLine(
                        line.skuId(), snap.spuId(), group.merchantId(), snap.spuTitle(), snap.skuName(),
                        snap.spec(), snap.itemType(), snap.warehouseCode(), line.unitPriceCents(),
                        line.quantity(), line.subtotalCents(), lineDiscount, linePlatform, lineMerchant,
                        linePayable));
            }
            long groupShipping = ShippingFeeCalculator.calculateWithCandidates(
                    shippingLines, templatesById, regionCodes);
            long groupPayable = Math.addExact(groupGoods - groupDiscount, groupShipping);
            totalGoods = Math.addExact(totalGoods, groupGoods);
            totalShipping = Math.addExact(totalShipping, groupShipping);
            totalDiscount = Math.addExact(totalDiscount, groupDiscount);
            totalPlatformDiscount = Math.addExact(totalPlatformDiscount, groupPlatformDiscount);
            totalMerchantDiscount = Math.addExact(totalMerchantDiscount, groupMerchantDiscount);

            previewGroups.add(new OrderPreviewGroup(
                    group.merchantId(), groupGoods, groupShipping, groupDiscount, groupPlatformDiscount,
                    groupMerchantDiscount, groupPayable, previewLines));
        }

        long payAmount = Math.addExact(totalGoods - totalDiscount, totalShipping);
        List<String> couponNos = coupons.stream().map(UserCoupon::couponNo).toList();
        String primaryCouponNo = couponNos.isEmpty() ? null : couponNos.getFirst();
        var preview = new OrderPreviewResult(
                DEFAULT_CURRENCY, totalGoods, totalShipping, totalDiscount, totalPlatformDiscount,
                totalMerchantDiscount, payAmount, primaryCouponNo, couponNos,
                pointsUsed, pointsDiscountCents, previewGroups);
        return new CheckoutPlan(preview, coupons, layerAllocsBySku, seckillPlan);
    }

    private Future<List<SeckillLinePlan>> reserveSeckillLuaIfNeeded(MallScope scope, long memberId,
                                                                    CheckoutPlan plan) {
        SeckillCheckoutPlan seckill = plan.seckillPlan();
        if (seckill == null || seckill.lines().isEmpty()) {
            return Future.succeededFuture(List.of());
        }
        String tenantId = scope.tenantId();
        long ttl = Math.max(3600L,
                Duration.between(Instant.now(), seckill.activity().endAt()).getSeconds() + 86_400L);
        var reserved = new ArrayList<SeckillLinePlan>(seckill.lines().size());
        Future<Void> chain = Future.succeededFuture();
        for (SeckillLinePlan line : seckill.lines()) {
            SeckillItem sItem = line.item();
            chain = chain.compose(ignored -> reserveOneSeckillLine(
                            tenantId, seckill.activity().id(), sItem, memberId, line.quantity(), ttl)
                    .map(v -> {
                        reserved.add(line);
                        return null;
                    }));
        }
        return chain.<List<SeckillLinePlan>>map(reserved)
                .recover(cause -> releaseSeckillLuaIfReserved(scope, memberId, reserved)
                        .transform(ignored -> Future.failedFuture(cause)));
    }

    private Future<Void> reserveOneSeckillLine(String tenantId, long activityId, SeckillItem sItem,
                                               long memberId, int quantity, long ttl) {
        return seckillLuaPort.reserve(tenantId, activityId, sItem.skuId(), memberId,
                        quantity, sItem.onceLimit(), sItem.userTotalLimit(), ttl)
                .compose(code -> {
                    if (code != -5L) {
                        return Future.succeededFuture();
                    }
                    // Cache miss: warm stock from DB remaining_stock via SET NX and retry once
                    return seckillRepository.findItemById(pool, tenantId, sItem.id())
                            .compose(fresh -> {
                                int dbStock = fresh != null ? fresh.remainingStock() : sItem.remainingStock();
                                return seckillLuaPort.warmStockIfAbsent(
                                        tenantId, activityId, sItem.skuId(), dbStock, ttl);
                            })
                            .compose(ignored -> seckillLuaPort.reserve(
                                    tenantId, activityId, sItem.skuId(), memberId,
                                    quantity, sItem.onceLimit(), sItem.userTotalLimit(), ttl))
                            .compose(retryCode -> retryCode == -5L
                                    ? Future.failedFuture(new MallException(
                                            MallErrorCode.SECKILL_NOT_ACTIVE, "skuId",
                                            "Failed to initialize seckill stock in Redis"))
                                    : Future.succeededFuture());
                });
    }

    private Future<Void> releaseSeckillLuaIfReserved(MallScope scope, long memberId,
                                                     List<SeckillLinePlan> reserved) {
        if (reserved == null || reserved.isEmpty()) {
            return Future.succeededFuture();
        }
        String rollbackTag = "ROLLBACK:" + idGenerator.nextId("SKR");
        Future<Void> chain = Future.succeededFuture();
        for (SeckillLinePlan line : reserved) {
            long ttl = Math.max(3600L,
                    Duration.between(Instant.now(), line.activity().endAt()).getSeconds() + 86_400L);
            chain = chain.compose(v -> seckillLuaPort.release(
                    scope.tenantId(), rollbackTag, line.activity().id(),
                    line.item().skuId(), memberId, line.quantity(), ttl));
        }
        return chain;
    }

    // ---- Place order Phase B + Phase C ----

    private Future<PlaceOrderResult> executePlaceOrderTx(MallScope scope, long memberId, String idempotencyKey,
                                                         String payChannel, String tradeType,
                                                         String openId, String returnUrl, int ttlSeconds,
                                                         AddressSnapshot addressSnap, String buyerRemark,
                                                         boolean fromCart, CheckoutPlan checkoutPlan,
                                                         Map<String, String> resolvedAccounts) {
        OrderPreviewResult preview = checkoutPlan.preview();
        List<UserCoupon> coupons = checkoutPlan.coupons();
        SeckillCheckoutPlan seckillPlan = checkoutPlan.seckillPlan();
        String orderType = seckillPlan != null ? "SECKILL" : "NORMAL";
        Long seckillActivityId = seckillPlan != null ? seckillPlan.activity().id() : null;
        String payOrderNo = idGenerator.nextId("PAY");
        Instant expiresAt = Instant.now().plusSeconds(ttlSeconds);

        return pool.withTransaction(conn ->
                // Step 1: Insert L1 mall_pay_order (rollback immediately on 1062 uk_mall_pay_order_idem)
                repository.insertPayOrder(conn, scope.tenantId(), payOrderNo, idempotencyKey, memberId,
                                orderType, seckillActivityId,
                                preview.currency(), preview.goodsAmountCents(), preview.shippingAmountCents(),
                                preview.totalDiscountCents(), preview.platformDiscountCents(),
                                preview.merchantDiscountCents(), preview.payAmountCents(),
                                payChannel, tradeType, preview.couponNo(), preview.couponNos(),
                                preview.pointsUsed(), preview.pointsDiscountCents(), expiresAt)
                        .recover(cause -> {
                            if (duplicateConstraint(cause, "uk_mall_pay_order_idem")) {
                                return Future.failedFuture(new DuplicateIdemKeySignal());
                            }
                            return Future.failedFuture(cause);
                        })
                        .compose(payOrder -> {
                            // Step 2: Atomic conditional coupon lock (id ASC)
                            Future<Void> lockCouponFuture = Future.succeededFuture();
                            List<UserCoupon> sortedCoupons = coupons.stream()
                                    .sorted(Comparator.comparingLong(UserCoupon::id))
                                    .toList();
                            for (UserCoupon uc : sortedCoupons) {
                                lockCouponFuture = lockCouponFuture.compose(ignored -> repository.lockUserCoupon(
                                                conn, scope.tenantId(), memberId, uc.id(), payOrderNo)
                                        .compose(rows -> rows > 0
                                                ? Future.succeededFuture()
                                                : Future.failedFuture(new MallException(
                                                        MallErrorCode.COUPON_NOT_AVAILABLE, "couponNo",
                                                        "Coupon is no longer available: " + uc.couponNo()))));
                            }

                            // Step 2b: Points deduction (Path A only)
                            Future<Void> pointsFuture = lockCouponFuture.compose(ignored ->
                                    preview.pointsUsed() <= 0L
                                            ? Future.succeededFuture()
                                            : pointsDeductionPort.deductInOrderTx(
                                                    conn, scope, memberId, payOrderNo, preview.pointsUsed()));

                            // Step 2c: Seckill DB remaining stock & order record
                            Future<Void> seckillDbFuture = pointsFuture;
                            if (seckillPlan != null) {
                                for (SeckillLinePlan sLine : seckillPlan.lines()) {
                                    SeckillItem sItem = sLine.item();
                                    seckillDbFuture = seckillDbFuture.compose(ignored ->
                                            seckillRepository.decrementRemainingStock(
                                                            conn, scope.tenantId(), sItem.id(), sLine.quantity())
                                                    .compose(rows -> rows > 0
                                                            ? seckillRepository.insertSeckillOrder(
                                                                    conn, scope.tenantId(), payOrderNo,
                                                                    seckillPlan.activity().id(), sItem.id(),
                                                                    memberId, sItem.skuId(), sLine.quantity(),
                                                                    sItem.seckillPriceCents())
                                                            : Future.failedFuture(new MallException(
                                                                    MallErrorCode.SECKILL_OUT_OF_STOCK, "skuId",
                                                                    "Seckill stock exhausted for sku "
                                                                            + sItem.skuId()))));
                                }
                            }

                            // Step 3: Reserve inventory (sku_id ASC inside InventoryService)
                            List<ReserveInventoryLine> reserveLines = preview.groups().stream()
                                    .flatMap(g -> g.lines().stream())
                                    .map(l -> new ReserveInventoryLine(l.skuId(), l.quantity()))
                                    .toList();
                            Future<Void> reserveFuture = seckillDbFuture.compose(ignored ->
                                    inventoryService.reserveWithConnection(conn, scope, new ReserveInventoryCommand(
                                                    payOrderNo, "MALL_PAY_ORDER", payOrderNo, expiresAt, reserveLines))
                                            .mapEmpty());

                            // Step 4: Insert L2 mall_order -> L3 mall_order_item -> mall_order_promo_allocation
                            Future<List<OrderDetail>> ordersFuture = reserveFuture.compose(ignored ->
                                    insertOrdersAndItems(conn, scope.tenantId(), memberId, payOrder, preview,
                                            checkoutPlan.layerAllocationsBySku(), addressSnap, buyerRemark));

                            return ordersFuture.compose(orderDetails -> {
                                // Step 5: Ledger hold if LEDGER_BALANCE and payAmount > 0
                                Future<PayOrder> holdFuture = Future.succeededFuture(payOrder);
                                if (LEDGER_BALANCE_CHANNEL.equals(payChannel) && preview.payAmountCents() > 0L) {
                                    holdFuture = ledgerPort.holdWithConnection(conn, scope,
                                                    new LedgerHoldRequest(
                                                            "HOLD:" + payOrderNo,
                                                            memberId,
                                                            preview.currency(),
                                                            preview.payAmountCents(),
                                                            expiresAt.plusSeconds(HOLD_EXPIRY_GRACE_SECONDS),
                                                            "MALL_PAY_ORDER",
                                                            payOrderNo,
                                                            "Order hold for " + payOrderNo),
                                                    resolvedAccounts)
                                            .compose(holdId -> repository.updatePayOrderLedgerHold(
                                                            conn, scope.tenantId(), payOrder.id(), holdId)
                                                    .compose(v -> repository.findPayOrderById(
                                                            conn, scope.tenantId(), payOrder.id())));
                                }

                                // Step 6: Delete checked-out cart items if fromCart
                                Future<PayOrder> cartFuture = holdFuture;
                                if (fromCart) {
                                    List<Long> skuIds = reserveLines.stream().map(ReserveInventoryLine::skuId).toList();
                                    cartFuture = cartFuture.compose(updatedPay ->
                                            repository.deleteCartItems(conn, scope.tenantId(), memberId, skuIds)
                                                    .map(updatedPay));
                                }

                                // Step 7: Publish delayed timeout-close outbox event if payAmount > 0
                                return cartFuture.compose(updatedPay -> {
                                    if (updatedPay.payAmountCents() <= 0L) {
                                        return Future.succeededFuture(
                                                new PlaceOrderResult(updatedPay, orderDetails, null, false));
                                    }
                                    String payloadJson = new JsonObject()
                                            .put("tenantId", scope.tenantId())
                                            .put("payOrderNo", payOrderNo)
                                            .encode();
                                    return outboxPort.publish(conn, TOPIC_ORDER_TIMEOUT_CLOSE,
                                                    "ORDER_TIMEOUT:" + payOrderNo, payloadJson, expiresAt)
                                            .map(ignoredOutbox -> new PlaceOrderResult(
                                                    updatedPay, orderDetails, null, false));
                                });
                            });
                        }))
                .recover(cause -> {
                    if (cause instanceof DuplicateIdemKeySignal) {
                        // Fresh read-only query AFTER transaction rollback (Constraint 3: 遇1062必回滚后重查)
                        return releaseSeckillLuaIfReserved(scope, memberId,
                                        seckillPlan == null ? List.of() : seckillPlan.lines())
                                .compose(ignored -> replayPlaceOrderAfterRollback(scope, memberId, idempotencyKey));
                    }
                    return Future.failedFuture(cause);
                })
                .compose(result -> completePlaceOrderPhaseC(scope, result, openId, returnUrl));
    }

    private Future<List<OrderDetail>> insertOrdersAndItems(
            SqlConnection conn, String tenantId, long memberId,
            PayOrder payOrder, OrderPreviewResult preview,
            Map<Long, List<StackedLayerAllocation>> layerAllocationsBySku,
            AddressSnapshot addressSnap, String buyerRemark) {
        Future<List<OrderDetail>> chain = Future.succeededFuture(new ArrayList<>(preview.groups().size()));
        for (OrderPreviewGroup group : preview.groups()) {
            String orderNo = idGenerator.nextId("ORD");
            chain = chain.compose(details -> repository.insertOrder(
                            conn, tenantId, orderNo, payOrder.id(), payOrder.payOrderNo(), memberId,
                            group.merchantId(), group.goodsAmountCents(), group.shippingAmountCents(),
                            group.totalDiscountCents(), group.platformDiscountCents(),
                            group.merchantDiscountCents(), group.payableAmountCents(),
                            addressSnap.receiverName(), addressSnap.receiverMobile(), addressSnap.receiverAddress(),
                            addressSnap.addressId(), addressSnap.province(), addressSnap.city(),
                            addressSnap.district(), addressSnap.regionCode(), buyerRemark)
                    .compose(order -> insertGroupItems(conn, tenantId, order, group, layerAllocationsBySku)
                            .map(detail -> {
                                details.add(detail);
                                return details;
                            })));
        }
        return chain;
    }

    private Future<AddressSnapshot> resolveAddressSnapshot(String tenantId, long memberId, Long addressId,
                                                           String rawName, String rawMobile, String rawAddress,
                                                           String rawProvince, String rawCity, String rawDistrict,
                                                           String explicitRegionCode, boolean requireAddressFields) {
        if (addressId != null) {
            if (addressId <= 0L) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "addressId", "addressId must be positive"));
            }
            return addressRepository.findActiveById(pool, tenantId, memberId, addressId).map(addr -> {
                if (addr == null) {
                    throw new MallException(MallErrorCode.ADDRESS_NOT_FOUND, "addressId",
                            "Shipping address not found: " + addressId);
                }
                var candidates = new ArrayList<String>();
                if (explicitRegionCode != null) {
                    candidates.add(explicitRegionCode);
                }
                if (!addr.districtCode().isBlank()) candidates.add(addr.districtCode());
                if (!addr.cityCode().isBlank()) candidates.add(addr.cityCode());
                if (!addr.provinceCode().isBlank()) candidates.add(addr.provinceCode());
                String effectiveRegion = explicitRegionCode != null
                        ? explicitRegionCode
                        : addr.preferredRegionCode();
                return new AddressSnapshot(
                        addr.id(),
                        addr.receiverName(),
                        addr.receiverMobile(),
                        addr.fullAddress(),
                        addr.provinceName(),
                        addr.cityName(),
                        addr.districtName(),
                        effectiveRegion,
                        List.copyOf(candidates));
            });
        }
        List<String> candidates = explicitRegionCode == null ? List.of() : List.of(explicitRegionCode);
        if (!requireAddressFields) {
            return Future.succeededFuture(new AddressSnapshot(
                    null, null, null, null, null, null, null, explicitRegionCode, candidates));
        }
        String receiverName = requireNonBlank(rawName, "receiverName", 64);
        String receiverMobile = requireNonBlank(rawMobile, "receiverMobile", 32);
        String receiverAddress = requireNonBlank(rawAddress, "receiverAddress", 512);
        String province = normalizeOptional(rawProvince, "receiverProvince", 100);
        String city = normalizeOptional(rawCity, "receiverCity", 100);
        String district = normalizeOptional(rawDistrict, "receiverDistrict", 100);
        return Future.succeededFuture(new AddressSnapshot(
                null, receiverName, receiverMobile, receiverAddress,
                province, city, district, explicitRegionCode, candidates));
    }

    private record AddressSnapshot(
            Long addressId,
            String receiverName,
            String receiverMobile,
            String receiverAddress,
            String province,
            String city,
            String district,
            String regionCode,
            List<String> candidateRegionCodes) {}

    private Future<OrderDetail> insertGroupItems(SqlConnection conn, String tenantId, MallOrder order,
                                                 OrderPreviewGroup group,
                                                 Map<Long, List<StackedLayerAllocation>> layerAllocationsBySku) {
        Future<OrderItemPair> chain = Future.succeededFuture(
                new OrderItemPair(new ArrayList<>(group.lines().size()), new ArrayList<>()));
        for (OrderPreviewLine line : group.lines()) {
            chain = chain.compose(pair -> repository.insertOrderItem(
                            conn, tenantId, order.id(), order.orderNo(), order.payOrderNo(),
                            order.merchantId(), line.spuId(), line.skuId(), line.spuTitle(), line.skuName(),
                            line.spec(), line.itemType(), line.warehouseCode(), line.unitPriceCents(),
                            line.quantity(), line.lineSubtotalCents(), line.totalDiscountCents(),
                            line.platformDiscountCents(), line.merchantDiscountCents(),
                            line.payableAmountCents())
                    .compose(item -> {
                        pair.items().add(item);
                        List<StackedLayerAllocation> layerAllocs = layerAllocationsBySku == null
                                ? List.of()
                                : layerAllocationsBySku.getOrDefault(line.skuId(), List.of());
                        Future<OrderItemPair> allocChain = Future.succeededFuture(pair);
                        for (StackedLayerAllocation layer : layerAllocs) {
                            if (layer.discountCents() <= 0L) {
                                continue;
                            }
                            allocChain = allocChain.compose(p -> repository.insertPromoAllocation(
                                            conn, tenantId, order.payOrderNo(), order.orderNo(), item.id(),
                                            order.merchantId(), layer.promoType(), layer.promoId(),
                                            layer.couponNo(), layer.fundingParty(), layer.platformShareBps(),
                                            layer.discountCents(), layer.platformBearCents(),
                                            layer.merchantBearCents())
                                    .map(alloc -> {
                                        p.allocations().add(alloc);
                                        return p;
                                    }));
                        }
                        return allocChain;
                    }));
        }
        return chain.map(pair -> new OrderDetail(order, pair.items(), pair.allocations()));
    }

    private Future<PlaceOrderResult> completePlaceOrderPhaseC(MallScope scope, PlaceOrderResult txResult,
                                                              String openId, String returnUrl) {
        PayOrder payOrder = txResult.payOrder();
        if (payOrder.payAmountCents() == 0L) {
            if (payOrder.status() == PayOrderStatus.PAID) {
                return Future.succeededFuture(txResult);
            }
            return completeZeroAmountPayOrder(scope, payOrder.payOrderNo())
                    .compose(ignored -> loadPayOrderAndDetails(scope.tenantId(), payOrder.payOrderNo()))
                    .map(loaded -> new PlaceOrderResult(
                            loaded.payOrder(), loaded.details(), null, txResult.idempotentReplay()));
        }
        if (LEDGER_BALANCE_CHANNEL.equals(payOrder.payChannel()) || payOrder.status() != PayOrderStatus.UNPAID) {
            return Future.succeededFuture(txResult);
        }
        PaymentInitiation existingInitiation = reconstructInitiation(payOrder);
        if (existingInitiation != null) {
            return Future.succeededFuture(new PlaceOrderResult(
                    payOrder, txResult.orders(), existingInitiation, txResult.idempotentReplay()));
        }
        PaymentGateway gateway = paymentGatewayRegistry.require(payOrder.payChannel());
        return gateway.createPayment(scope, new CreatePaymentRequest(
                        payOrder.payOrderNo(),
                        payOrder.payAmountCents(),
                        payOrder.currency(),
                        "LedgerMall Order " + payOrder.payOrderNo(),
                        payOrder.expiresAt(),
                        payOrder.tradeType(),
                        openId,
                        null,
                        returnUrl))
                .compose(initiation -> repository.updatePayOrderInitiation(
                                pool, scope.tenantId(), payOrder.id(),
                                initiation.gatewayOrderNo(), initiation.payUrl(), initiation.extraParams())
                        .compose(ignored -> repository.findPayOrderById(pool, scope.tenantId(), payOrder.id()))
                        .map(updated -> new PlaceOrderResult(
                                updated != null ? updated : payOrder,
                                txResult.orders(), initiation, txResult.idempotentReplay())));
    }

    private static PaymentInitiation reconstructInitiation(PayOrder payOrder) {
        if (payOrder.status() != PayOrderStatus.UNPAID) {
            return null;
        }
        if (payOrder.payUrl() == null && payOrder.paymentParams() == null) {
            return null;
        }
        String gwOrderNo = (payOrder.gatewayOrderNo() != null && !payOrder.gatewayOrderNo().isBlank())
                ? payOrder.gatewayOrderNo()
                : payOrder.payOrderNo();
        String payUrl = payOrder.payUrl() != null ? payOrder.payUrl() : "";
        return new PaymentInitiation(payOrder.payChannel(), gwOrderNo, payUrl, payOrder.paymentParams());
    }

    private Future<PlaceOrderResult> replayPlaceOrderAfterRollback(MallScope scope, long memberId,
                                                                   String idempotencyKey) {
        return repository.findPayOrderByIdempotencyKey(pool, scope.tenantId(), memberId, idempotencyKey)
                .compose(existing -> {
                    if (existing == null) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.CONFLICT, "idempotencyKey",
                                "Idempotent replay conflict for key: " + idempotencyKey));
                    }
                    return loadPayOrderDetails(scope.tenantId(), existing)
                            .map(details -> new PlaceOrderResult(existing, details, null, true));
                });
    }

    private Future<Void> completeZeroAmountPayOrder(MallScope scope, String payOrderNo) {
        return pool.withTransaction(conn -> repository.lockPayOrderByNo(conn, scope.tenantId(), payOrderNo)
                .compose(payOrder -> {
                    if (payOrder == null) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo", "PayOrder not found: " + payOrderNo));
                    }
                    if (payOrder.status() == PayOrderStatus.PAID) {
                        return Future.succeededFuture();
                    }
                    if (payOrder.status() == PayOrderStatus.CLOSED) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.PAY_ORDER_ALREADY_CLOSED, "payOrderNo",
                                "PayOrder is already closed: " + payOrderNo));
                    }
                    return repository.lockOrdersByPayOrderNo(conn, scope.tenantId(), payOrderNo)
                            .compose(ignoredOrders -> repository.markPayOrderPaid(conn, scope.tenantId(), payOrder.id(), null))
                            .compose(ignored -> repository.markOrdersPaid(conn, scope.tenantId(), payOrderNo))
                            .compose(ignored -> payOrder.couponNos().isEmpty()
                                    ? Future.succeededFuture()
                                    : repository.markCouponUsed(conn, scope.tenantId(), payOrderNo))
                            .compose(ignored -> "SECKILL".equals(payOrder.orderType())
                                    ? seckillRepository.confirmSeckillOrders(conn, scope.tenantId(), payOrderNo)
                                    : Future.succeededFuture())
                            .compose(ignored -> inventoryService.confirmWithConnection(
                                    conn, scope, new ConfirmInventoryCommand(payOrderNo, payOrderNo)))
                            .compose(ignored -> publishPaidOutbox(conn, scope.tenantId(), payOrder));
                }));
    }

    // ---- Payment capture (callback & balance confirmation) ----

    private Future<PaymentCallbackResult> capturePayment(MallScope scope, String payOrderNo, String channelCode,
                                                         String gatewayTradeNo, long paidAmountCents,
                                                         Long expectedMemberId) {
        // Phase A (outside transaction): load orders, validate state/amount, plan settlements, ensure accounts.
        return loadPayOrderAndOrders(scope.tenantId(), payOrderNo).compose(loaded -> {
            PayOrder payOrder = loaded.payOrder();
            if (expectedMemberId != null && payOrder.memberId() != expectedMemberId) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo", "PayOrder not found: " + payOrderNo));
            }
            if (payOrder.status() == PayOrderStatus.PAID) {
                if (gatewayTradeNo != null && payOrder.gatewayTradeNo() != null
                        && !gatewayTradeNo.equals(payOrder.gatewayTradeNo())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_STATE_CONFLICT, "gatewayTradeNo",
                            "PayOrder already paid with a different gatewayTradeNo"));
                }
                return Future.succeededFuture(new PaymentCallbackResult(payOrder, loaded.orders(), true));
            }
            if (payOrder.status() == PayOrderStatus.CLOSED) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PAY_ORDER_ALREADY_CLOSED, "payOrderNo",
                        "PayOrder is already closed: " + payOrderNo));
            }
            if (!channelCode.equals(payOrder.payChannel())) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.ORDER_STATE_CONFLICT, "payChannel",
                        "PayOrder channel mismatch: expected " + payOrder.payChannel() + ", got " + channelCode));
            }
            if (paidAmountCents != payOrder.payAmountCents()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PAYMENT_AMOUNT_MISMATCH, "paidAmountCents",
                        "Paid amount (" + paidAmountCents + ") does not match pay order amount ("
                                + payOrder.payAmountCents() + ")"));
            }

            return planCaptureSettlements(scope, loaded.orders()).compose(plansByOrderNo -> {
                List<AccountSpec> specs = collectAccountSpecs(
                        List.copyOf(plansByOrderNo.values()), payOrder.currency(),
                        payOrder.ledgerHoldId() != null ? payOrder.memberId() : null);
                Future<Map<String, String>> accountsFuture = specs.isEmpty()
                        ? Future.succeededFuture(Map.of())
                        : ledgerPort.ensureAccounts(scope, specs);
                return accountsFuture.compose(resolvedAccounts -> executeCaptureTx(
                        scope, payOrderNo, gatewayTradeNo, paidAmountCents, plansByOrderNo, resolvedAccounts));
            });
        });
    }

    private Future<Map<String, SettlementPlan>> planCaptureSettlements(MallScope scope, List<MallOrder> orders) {
        Future<Map<String, SettlementPlan>> chain = Future.succeededFuture(new LinkedHashMap<>());
        for (MallOrder order : orders) {
            if (order.payableAmountCents() <= 0L) {
                continue;
            }
            chain = chain.compose(map -> settlementStrategy.planSettlement(scope, new SettlementRequest(
                            SettlementEventType.PAY_CAPTURED,
                            order.orderNo(),
                            order.merchantId(),
                            order.payableAmountCents(),
                            order.platformDiscountCents(),
                            order.merchantDiscountCents(),
                            null))
                    .map(plan -> {
                        map.put(order.orderNo(), plan);
                        return map;
                    }));
        }
        return chain;
    }

    private Future<PaymentCallbackResult> executeCaptureTx(MallScope scope, String payOrderNo, String gatewayTradeNo,
                                                           long paidAmountCents,
                                                           Map<String, SettlementPlan> plansByOrderNo,
                                                           Map<String, String> resolvedAccounts) {
        return pool.withTransaction(conn ->
                // Global lock order 1: mall_pay_order FOR UPDATE
                repository.lockPayOrderByNo(conn, scope.tenantId(), payOrderNo).compose(payOrder -> {
                    if (payOrder == null) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo", "PayOrder not found: " + payOrderNo));
                    }
                    if (payOrder.status() == PayOrderStatus.PAID) {
                        if (gatewayTradeNo != null && payOrder.gatewayTradeNo() != null
                                && !gatewayTradeNo.equals(payOrder.gatewayTradeNo())) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_STATE_CONFLICT, "gatewayTradeNo",
                                    "PayOrder already paid with a different gatewayTradeNo"));
                        }
                        return repository.findOrdersByPayOrderNo(conn, scope.tenantId(), payOrderNo)
                                .map(orders -> new PaymentCallbackResult(payOrder, orders, true));
                    }
                    if (payOrder.status() == PayOrderStatus.CLOSED) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.PAY_ORDER_ALREADY_CLOSED, "payOrderNo",
                                "PayOrder is already closed: " + payOrderNo));
                    }
                    if (paidAmountCents != payOrder.payAmountCents()) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.PAYMENT_AMOUNT_MISMATCH, "paidAmountCents",
                                "Paid amount does not match pay order amount"));
                    }

                    // Global lock order 2: mall_order ORDER BY id ASC FOR UPDATE
                    return repository.lockOrdersByPayOrderNo(conn, scope.tenantId(), payOrderNo).compose(orders ->
                            // Update pay order & sub-orders
                            repository.markPayOrderPaid(conn, scope.tenantId(), payOrder.id(), gatewayTradeNo)
                                    .recover(cause -> {
                                        if (duplicateConstraint(cause, "uk_mall_pay_order_gw_trade")) {
                                            return Future.failedFuture(new MallException(
                                                    MallErrorCode.CONFLICT, "gatewayTradeNo",
                                                    "Duplicate gatewayTradeNo: " + gatewayTradeNo));
                                        }
                                        return Future.failedFuture(cause);
                                    })
                                    .compose(ignored -> repository.markOrdersPaid(conn, scope.tenantId(), payOrderNo))
                                    // Global lock order 3: InventoryService.confirmWithConnection
                                    .compose(ignored -> inventoryService.confirmWithConnection(
                                            conn, scope, new ConfirmInventoryCommand(payOrderNo, payOrderNo)))
                                    // Global lock order 4: mall_user_coupon LOCKED -> USED & seckill confirm
                                    .compose(ignored -> payOrder.couponNos().isEmpty()
                                            ? Future.succeededFuture()
                                            : repository.markCouponUsed(conn, scope.tenantId(), payOrderNo))
                                    .compose(ignored -> "SECKILL".equals(payOrder.orderType())
                                            ? seckillRepository.confirmSeckillOrders(conn, scope.tenantId(), payOrderNo)
                                            : Future.succeededFuture())
                                    // Global lock order 5: MallLedgerPort.postSettlementWithConnection
                                    .compose(ignored -> postCaptureSettlements(
                                            conn, scope, payOrder, orders, plansByOrderNo, resolvedAccounts))
                                    // Global lock order 6: MallOutboxPort
                                    .compose(ignored -> publishPaidOutbox(conn, scope.tenantId(), payOrder))
                                    .compose(ignored -> repository.findPayOrderById(conn, scope.tenantId(), payOrder.id())
                                            .compose(updatedPay -> repository.findOrdersByPayOrderNo(
                                                            conn, scope.tenantId(), payOrderNo)
                                                    .map(updatedOrders -> new PaymentCallbackResult(
                                                            updatedPay, updatedOrders, false)))));
                }));
    }

    private Future<Void> postCaptureSettlements(SqlConnection conn, MallScope scope, PayOrder payOrder,
                                                List<MallOrder> orders, Map<String, SettlementPlan> plansByOrderNo,
                                                Map<String, String> resolvedAccounts) {
        Future<Long> chain = Future.succeededFuture(null);
        boolean holdPending = payOrder.ledgerHoldId() != null;
        for (MallOrder order : orders) {
            SettlementPlan plan = plansByOrderNo.get(order.orderNo());
            if (plan == null) {
                continue;
            }
            String captureHoldId = holdPending ? payOrder.ledgerHoldId() : null;
            holdPending = false;
            chain = chain.compose(firstTxId -> ledgerPort.postSettlementWithConnection(
                            conn, scope, plan, resolvedAccounts, captureHoldId)
                    .compose(txId -> repository.updateOrderPayLedgerTx(conn, scope.tenantId(), order.id(), txId)
                            .map(ignored -> firstTxId == null ? txId : firstTxId)));
        }
        return chain.compose(firstTxId -> firstTxId == null
                ? Future.succeededFuture()
                : repository.updatePayOrderLedgerTx(conn, scope.tenantId(), payOrder.id(), firstTxId));
    }

    private Future<Void> publishPaidOutbox(SqlConnection conn, String tenantId, PayOrder payOrder) {
        String payloadJson = new JsonObject()
                .put("tenantId", tenantId)
                .put("payOrderNo", payOrder.payOrderNo())
                .put("payChannel", payOrder.payChannel())
                .put("payAmountCents", payOrder.payAmountCents())
                .encode();
        return outboxPort.publish(conn, TOPIC_ORDER_PAID, "ORDER_PAID:" + payOrder.payOrderNo(),
                payloadJson, Instant.now()).mapEmpty();
    }

    // ---- Cancellation & timeout close (shared global lock order) ----

    private Future<TimeoutCloseResult> closePayOrderInternal(MallScope scope, Long memberId, String payOrderNo,
                                                             String closeReason, boolean timeoutMode) {
        return pool.withTransaction(conn ->
                // Global lock order 1: mall_pay_order FOR UPDATE
                repository.lockPayOrderByNo(conn, scope.tenantId(), payOrderNo).compose(payOrder -> {
                    if (payOrder == null || (memberId != null && payOrder.memberId() != memberId)) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo", "PayOrder not found: " + payOrderNo));
                    }
                    if (payOrder.status() == PayOrderStatus.CLOSED) {
                        return Future.succeededFuture(new CloseTxOutcome(
                                new TimeoutCloseResult(payOrderNo, false, PayOrderStatus.CLOSED), List.of()));
                    }
                    if (payOrder.status() == PayOrderStatus.PAID) {
                        if (timeoutMode) {
                            return Future.succeededFuture(new CloseTxOutcome(
                                    new TimeoutCloseResult(payOrderNo, false, PayOrderStatus.PAID), List.of()));
                        }
                        return Future.failedFuture(new MallException(
                                MallErrorCode.ORDER_STATE_CONFLICT, "status",
                                "Cannot cancel already paid order: " + payOrderNo));
                    }

                    // Global lock order 2: mall_order ORDER BY id ASC FOR UPDATE
                    return repository.lockOrdersByPayOrderNo(conn, scope.tenantId(), payOrderNo)
                            .compose(ignoredOrders -> repository.markPayOrderClosed(
                                    conn, scope.tenantId(), payOrder.id(), closeReason))
                            .compose(ignored -> repository.markOrdersClosed(
                                    conn, scope.tenantId(), payOrderNo, closeReason))
                            // Global lock order 3: InventoryService.releaseWithConnection
                            .compose(ignored -> inventoryService.releaseWithConnection(
                                    conn, scope, new ReleaseInventoryCommand(payOrderNo, payOrderNo, closeReason)))
                            // Global lock order 3b: Seckill DB release (RESERVED -> RELEASED)
                            .compose(ignored -> "SECKILL".equals(payOrder.orderType())
                                    ? seckillRepository.releaseSeckillOrders(conn, scope.tenantId(), payOrderNo)
                                    : Future.succeededFuture(List.<SeckillRepository.SeckillOrderRec>of()))
                            // Global lock order 4: mall_user_coupon LOCKED -> AVAILABLE/EXPIRED
                            .compose(releasedSeckill -> (payOrder.couponNos().isEmpty()
                                            ? Future.<Void>succeededFuture()
                                            : repository.releaseLockedCoupon(conn, scope.tenantId(), payOrderNo))
                                    // Global lock order 4b: Refund deducted points on unpaid cancel
                                    .compose(ignored -> payOrder.pointsUsed() <= 0L
                                            ? Future.succeededFuture()
                                            : pointsDeductionPort.refundInOrderTx(
                                                    conn, scope, payOrder.memberId(), payOrderNo,
                                                    payOrder.pointsUsed(), closeReason))
                                    // Global lock order 5: MallLedgerPort.releaseHoldWithConnection
                                    .compose(ignored -> payOrder.ledgerHoldId() == null
                                            ? Future.succeededFuture()
                                            : ledgerPort.releaseHoldWithConnection(
                                                    conn, scope, payOrder.ledgerHoldId(),
                                                    "RELEASE_HOLD:" + payOrderNo, closeReason))
                                    // Global lock order 6: MallOutboxPort
                                    .compose(ignored -> {
                                        String payloadJson = new JsonObject()
                                                .put("tenantId", scope.tenantId())
                                                .put("payOrderNo", payOrderNo)
                                                .put("closeReason", closeReason)
                                                .encode();
                                        return outboxPort.publish(conn, TOPIC_ORDER_CLOSED,
                                                "ORDER_CLOSED:" + payOrderNo, payloadJson, Instant.now());
                                    })
                                    .map(ignored -> new CloseTxOutcome(
                                            new TimeoutCloseResult(payOrderNo, true, PayOrderStatus.CLOSED),
                                            releasedSeckill)));
                }))
                .compose(outcome -> {
                    if (outcome.releasedSeckill().isEmpty()) {
                        return Future.succeededFuture(outcome.result());
                    }
                    Future<Void> luaChain = Future.succeededFuture();
                    for (SeckillRepository.SeckillOrderRec rec : outcome.releasedSeckill()) {
                        luaChain = luaChain.compose(v -> seckillLuaPort.release(
                                scope.tenantId(), payOrderNo, rec.activityId(), rec.skuId(),
                                rec.memberId(), rec.quantity(), 604_800L));
                    }
                    return luaChain.map(outcome.result());
                });
    }

    // ---- Complete order (Phase B) ----

    private Future<OrderDetail> executeCompleteOrderTx(MallScope scope, long memberId, String orderNo,
                                                       PreparedSettlement prep, boolean autoConfirmMode) {
        return pool.withTransaction(conn -> {
            Future<Void> merchantLock = prep.merchantId() == 1L
                    ? Future.succeededFuture()
                    : first(conn, "SELECT id FROM mall_merchant WHERE id = ? FOR UPDATE", prep.merchantId()).mapEmpty();
            return merchantLock.compose(ignoredLock -> repository.lockOrderByNo(conn, scope.tenantId(), orderNo).compose(order -> {
            if (autoConfirmMode) {
                if (order == null || order.status() != OrderStatus.SHIPPED) {
                    return Future.succeededFuture(null);
                }
            } else {
                if (order == null || order.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + orderNo));
                }
                if (order.status() == OrderStatus.COMPLETED) {
                    return loadOrderDetail(conn, scope.tenantId(), order);
                }
            }
            long remainingPay = order.payableAmountCents() - order.refundedAmountCents();
            if (remainingPay <= 0L) {
                if (autoConfirmMode) {
                    return Future.succeededFuture(null);
                }
                return Future.failedFuture(new MallException(
                        MallErrorCode.ORDER_STATE_CONFLICT, "status",
                        "Fully refunded order cannot be completed"));
            }
            if (order.status() != OrderStatus.PAID && order.status() != OrderStatus.SHIPPED) {
                if (autoConfirmMode) {
                    return Future.succeededFuture(null);
                }
                return Future.failedFuture(new MallException(
                        MallErrorCode.ORDER_STATE_CONFLICT, "status",
                        "Order cannot be completed in status " + order.status()));
            }
            long remainingPlatformPromo = Math.max(0L,
                    order.platformDiscountCents() - order.refundedPlatformPromoCents());
            if (remainingPay != prep.expectedRemainingPay()
                    || remainingPlatformPromo != prep.expectedRemainingPlatformPromo()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.ORDER_STATE_CONFLICT, "status",
                        "Order refundable amounts changed concurrently; please retry"));
            }
            Future<Boolean> blockedByAfterSale = autoConfirmMode
                    ? afterSaleRepository.countInFlightByOrderId(conn, scope.tenantId(), order.id())
                            .map(cnt -> cnt > 0L)
                    : Future.succeededFuture(false);
            return blockedByAfterSale.compose(blocked -> {
                if (Boolean.TRUE.equals(blocked)) {
                    LOG.info("Skipping auto-confirm in transaction for order {} due to in-flight after-sale",
                            orderNo);
                    return Future.succeededFuture(null);
                }
                return repository.lockItemsByOrderId(conn, scope.tenantId(), order.id()).compose(items -> {
                    if (order.status() == OrderStatus.PAID
                            && items.stream().anyMatch(i -> i.itemType() == ItemType.PHYSICAL)) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.ORDER_STATE_CONFLICT, "status",
                                "Physical order must be shipped before completion"));
                    }
                    Future<Long> ledgerFuture = prep.plan() == null
                            ? Future.succeededFuture(null)
                            : ledgerPort.postSettlementWithConnection(
                                    conn, scope, prep.plan(), prep.resolvedAccounts(), null);
                    long settledCommission = prep.plan() == null ? 0L : prep.plan().platformCommissionCents();
                    var completionItems = items.stream()
                            .map(i -> new OrderCompletionItem(
                                    i.id(), i.spuId(), i.skuId(), i.quantity(), i.refundedQty(),
                                    i.payableAmountCents(), i.refundedAmountCents()))
                            .toList();
                    var completionEvent = new OrderCompletionEvent(
                            scope.tenantId(), order.id(), order.orderNo(), order.memberId(),
                            order.merchantId(), remainingPay, settledCommission, completionItems);
                    return ledgerFuture.compose(txId -> repository.markOrderCompleted(
                                    conn, scope.tenantId(), order.id(), txId,
                                    remainingPlatformPromo, settledCommission))
                            .compose(ignored -> {
                                String payloadJson = new JsonObject()
                                        .put("tenantId", scope.tenantId())
                                        .put("orderNo", order.orderNo())
                                        .put("merchantId", order.merchantId())
                                        .encode();
                                return outboxPort.publish(conn, TOPIC_ORDER_COMPLETED,
                                        "ORDER_COMPLETED:" + order.orderNo(), payloadJson, Instant.now())
                                        .compose(ignored2 -> outboxPort.publish(
                                                conn,
                                                TOPIC_ORDER_AUTO_REVIEW,
                                                "ORDER_AUTO_REVIEW:" + order.orderNo(),
                                                payloadJson,
                                                Instant.now().plusSeconds(autoReviewSeconds)));
                            })
                            .compose(ignored -> {
                                long merchantNetPayableCents = prep.plan() == null
                                        ? 0L : prep.plan().merchantNetCents();
                                if (order.merchantId() == 1L || merchantNetPayableCents <= 0L) {
                                    return Future.succeededFuture(0L);
                                }
                                return merchantDebtHook.offsetDebtOnOrderSettled(conn,
                                        new MerchantDebtHook.OrderSettledDebtEvent(
                                                scope, scope.tenantId(), order.merchantId(),
                                                order.id(), order.orderNo(), merchantNetPayableCents,
                                                prep.currency(), prep.resolvedAccounts()));
                            })
                            .compose(ignored -> lifecycleHook.onOrderCompleted(conn, completionEvent))
                            .compose(ignored -> distributionHook.onOrderCompleted(
                                    conn, scope, order, prep.payOrder(), items, prep.resolvedAccounts()))
                            .compose(ignored -> repository.findOrderById(conn, scope.tenantId(), order.id()))
                            .compose(updated -> loadOrderDetail(conn, scope.tenantId(), updated));
                });
            });
        }));
        });
    }

    // ---- Shared loaders & helpers ----

    private Future<PayOrderAndOrders> loadPayOrderAndOrders(String tenantId, String payOrderNo) {
        return repository.findPayOrderByNo(pool, tenantId, payOrderNo).compose(payOrder -> {
            if (payOrder == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo", "PayOrder not found: " + payOrderNo));
            }
            return repository.findOrdersByPayOrderNo(pool, tenantId, payOrderNo)
                    .map(orders -> new PayOrderAndOrders(payOrder, orders));
        });
    }

    private Future<PayOrderAndDetails> loadPayOrderAndDetails(String tenantId, String payOrderNo) {
        return repository.findPayOrderByNo(pool, tenantId, payOrderNo).compose(payOrder -> {
            if (payOrder == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo", "PayOrder not found: " + payOrderNo));
            }
            return loadPayOrderDetails(tenantId, payOrder)
                    .map(details -> new PayOrderAndDetails(payOrder, details));
        });
    }

    private Future<List<OrderDetail>> loadPayOrderDetails(String tenantId, PayOrder payOrder) {
        return repository.findOrdersByPayOrderNo(pool, tenantId, payOrder.payOrderNo()).compose(orders -> {
            if (orders.isEmpty()) {
                return Future.succeededFuture(List.of());
            }
            List<Long> orderIds = orders.stream().map(MallOrder::id).toList();
            return Future.all(
                            repository.findItemsByOrderIds(pool, tenantId, orderIds),
                            repository.findPromosByPayOrderNo(pool, tenantId, payOrder.payOrderNo()))
                    .map(all -> {
                        Map<Long, List<OrderItem>> itemsByOrder = all.resultAt(0);
                        Map<String, List<OrderPromoAllocation>> promosByOrderNo = all.resultAt(1);
                        var details = new ArrayList<OrderDetail>(orders.size());
                        for (MallOrder order : orders) {
                            details.add(new OrderDetail(
                                    order,
                                    itemsByOrder.getOrDefault(order.id(), List.of()),
                                    promosByOrderNo.getOrDefault(order.orderNo(), List.of())));
                        }
                        return details;
                    });
        });
    }

    private Future<OrderDetail> loadOrderDetail(String tenantId, MallOrder order) {
        return loadOrderDetail(pool, tenantId, order);
    }

    private Future<OrderDetail> loadOrderDetail(io.vertx.sqlclient.SqlClient client, String tenantId, MallOrder order) {
        return Future.all(
                        repository.findItemsByOrderId(client, tenantId, order.id()),
                        repository.findPromosByOrderNo(client, tenantId, order.orderNo()))
                .map(all -> new OrderDetail(order, all.resultAt(0), all.resultAt(1)));
    }

    private static List<AccountSpec> collectOrderCompletionAccountSpecs(SettlementPlan plan, String currency,
                                                                        long merchantId) {
        var unique = new LinkedHashMap<String, AccountSpec>();
        for (AccountSpec spec : collectAccountSpecs(List.of(plan), currency, null)) {
            unique.putIfAbsent(spec.key(), spec);
        }
        if (merchantId != 1L) {
            var payable = new AccountSpec("MERCHANT_SETTLEMENT_PAYABLE", merchantId, currency);
            var receivable = new AccountSpec("MERCHANT_CLAWBACK_RECEIVABLE", merchantId, currency);
            unique.putIfAbsent(payable.key(), payable);
            unique.putIfAbsent(receivable.key(), receivable);
        }
        return List.copyOf(unique.values());
    }

    private static List<AccountSpec> collectAccountSpecs(List<SettlementPlan> plans, String currency,
                                                         Long buyerMemberIdForHold) {
        var unique = new LinkedHashMap<String, AccountSpec>();
        if (buyerMemberIdForHold != null) {
            var buyerSpec = new AccountSpec("BUYER_BALANCE", buyerMemberIdForHold, currency);
            unique.put(buyerSpec.key(), buyerSpec);
        }
        for (SettlementPlan plan : plans) {
            for (SettlementLeg leg : plan.legs()) {
                var spec = new AccountSpec(leg.accountRole(), leg.ledgerOwnerId(), currency);
                unique.putIfAbsent(spec.key(), spec);
            }
        }
        return List.copyOf(unique.values());
    }

    private static long sumRefundedMerchantDiscount(List<OrderItem> items) {
        long total = 0L;
        for (OrderItem item : items) {
            total = Math.addExact(total, item.refundedMerchantDiscountCents());
        }
        return total;
    }

    private static String normalizeRegionCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return ShippingFeeCalculator.DEFAULT_REGION;
        }
        String trimmed = raw.strip();
        require(trimmed.codePointCount(0, trimmed.length()) <= 32,
                "receiverRegionCode", "receiverRegionCode exceeds 32 characters");
        return trimmed;
    }

    private static List<OrderLineInput> validateAndSortInputs(List<OrderLineInput> inputs) {
        var seen = new HashSet<Long>();
        var list = new ArrayList<OrderLineInput>(inputs.size());
        for (OrderLineInput input : inputs) {
            require(input != null, "items", "Order item must not be null");
            require(input.skuId() > 0, "skuId", "skuId must be positive");
            require(input.quantity() > 0, "quantity", "quantity must be positive");
            require(seen.add(input.skuId()), "skuId", "Duplicate skuId in checkout items: " + input.skuId());
            list.add(input);
        }
        list.sort(Comparator.comparingLong(OrderLineInput::skuId));
        return list;
    }

    private static String normalizePayChannel(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_PAY_CHANNEL;
        }
        String trimmed = raw.strip();
        require(trimmed.length() <= 32, "payChannel", "payChannel exceeds 32 characters");
        return trimmed;
    }

    private static String normalizeOptional(String value, String field, int maxLength) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        require(trimmed.codePointCount(0, trimmed.length()) <= maxLength,
                field, field + " exceeds " + maxLength + " characters");
        return trimmed;
    }

    private record SeckillLinePlan(SeckillActivity activity, SeckillItem item, int quantity) {}

    private record SeckillCheckoutPlan(SeckillActivity activity, List<SeckillLinePlan> lines) {}

    private record StackedPromoBundle(StackedPromoResult result, long pointsUsed, long pointsDiscountCents) {}

    private record CheckoutPlan(OrderPreviewResult preview, List<UserCoupon> coupons,
                                Map<Long, List<StackedLayerAllocation>> layerAllocationsBySku,
                                SeckillCheckoutPlan seckillPlan) {}

    private record CloseTxOutcome(TimeoutCloseResult result, List<SeckillRepository.SeckillOrderRec> releasedSeckill) {}

    private record OrderItemPair(List<OrderItem> items, List<OrderPromoAllocation> allocations) {}

    private record PreparedSettlement(long merchantId, String currency, PayOrder payOrder, SettlementPlan plan,
                                      Map<String, String> resolvedAccounts,
                                      long expectedRemainingPay, long expectedRemainingPlatformPromo) {}

    private record PayOrderAndOrders(PayOrder payOrder, List<MallOrder> orders) {}

    private record PayOrderAndDetails(PayOrder payOrder, List<OrderDetail> details) {}

    private static final class DuplicateIdemKeySignal extends RuntimeException {
        DuplicateIdemKeySignal() {
            super(null, null, false, false);
        }
    }

    private static final class EarlyIdemReplaySignal extends RuntimeException {
        private final PayOrder payOrder;

        EarlyIdemReplaySignal(PayOrder payOrder) {
            super(null, null, false, false);
            this.payOrder = payOrder;
        }

        PayOrder payOrder() {
            return payOrder;
        }
    }
}
