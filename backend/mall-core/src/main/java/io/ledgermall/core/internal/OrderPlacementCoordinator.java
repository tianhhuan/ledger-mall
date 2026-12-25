package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.ConfirmInventoryCommand;
import io.ledgermall.core.command.PlaceOrderCommand;
import io.ledgermall.core.command.ReserveInventoryCommand;
import io.ledgermall.core.command.ReserveInventoryLine;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.internal.OrderSupport.AddressSnapshot;
import io.ledgermall.core.internal.OrderSupport.CheckoutPlan;
import io.ledgermall.core.internal.OrderSupport.SeckillCheckoutPlan;
import io.ledgermall.core.internal.OrderSupport.SeckillLinePlan;
import io.ledgermall.core.model.GroupBuyCheckoutPlan;
import io.ledgermall.core.model.FulfillmentType;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.PickupModels;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderPreviewGroup;
import io.ledgermall.core.model.OrderPreviewLine;
import io.ledgermall.core.model.OrderPreviewResult;
import io.ledgermall.core.model.OrderPromoAllocation;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.model.PayOrderStatus;
import io.ledgermall.core.model.PlaceOrderResult;
import io.ledgermall.core.model.SeckillItem;
import io.ledgermall.core.model.UserCoupon;
import io.ledgermall.core.service.GroupBuyService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallLedgerPort.LedgerHoldRequest;
import io.ledgermall.core.spi.MallMetricsPort;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.PaymentGateway;
import io.ledgermall.core.spi.PaymentGateway.CreatePaymentRequest;
import io.ledgermall.core.spi.PaymentGateway.PaymentInitiation;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
import io.ledgermall.core.spi.PointsDeductionPort;
import io.ledgermall.core.spi.PromoAllocationStrategy.StackedLayerAllocation;
import io.ledgermall.core.spi.SeckillLuaPort;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlConnection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static io.ledgermall.core.internal.MallSql.checked;
import static io.ledgermall.core.internal.MallSql.duplicateConstraint;
import static io.ledgermall.core.internal.MallSql.require;
import static io.ledgermall.core.internal.MallSql.requireNonBlank;
import static io.ledgermall.core.internal.OrderSupport.normalizeOptional;
import static io.ledgermall.core.internal.OrderSupport.normalizePayChannel;
import static io.ledgermall.core.internal.OrderSupport.normalizeRegionCode;
import static io.ledgermall.core.internal.OrderSupport.reconstructInitiation;

/**
 * Package-private order placement coordinator covering Phase A validation/Lua reserve,
 * Phase B transactional persistence, and Phase C gateway initiation or zero-amount capture.
 */
final class OrderPlacementCoordinator {

    private static final int DEFAULT_TTL_SECONDS = 900;
    private static final int MAX_TTL_SECONDS = 86_400;
    private static final long HOLD_EXPIRY_GRACE_SECONDS = 300L;

    private final Pool pool;
    private final InventoryService inventoryService;
    private final PaymentGatewayRegistry paymentGatewayRegistry;
    private final MallLedgerPort ledgerPort;
    private final MallOutboxPort outboxPort;
    private final BizIdGenerator idGenerator;
    private final PointsDeductionPort pointsDeductionPort;
    private final SeckillLuaPort seckillLuaPort;
    private final MallMetricsPort metricsPort;
    private final OrderRepository repository;
    private final SeckillRepository seckillRepository;
    private final GroupBuyRepository groupBuyRepository;
    private final OrderPricingPlanner pricingPlanner;
    private final OrderSupport support;

    OrderPlacementCoordinator(Pool pool,
                              InventoryService inventoryService,
                              PaymentGatewayRegistry paymentGatewayRegistry,
                              MallLedgerPort ledgerPort,
                              MallOutboxPort outboxPort,
                              BizIdGenerator idGenerator,
                              PointsDeductionPort pointsDeductionPort,
                              SeckillLuaPort seckillLuaPort,
                              MallMetricsPort metricsPort,
                              OrderRepository repository,
                              SeckillRepository seckillRepository,
                              GroupBuyRepository groupBuyRepository,
                              OrderPricingPlanner pricingPlanner,
                              OrderSupport support) {
        this.pool = pool;
        this.inventoryService = inventoryService;
        this.paymentGatewayRegistry = paymentGatewayRegistry;
        this.ledgerPort = ledgerPort;
        this.outboxPort = outboxPort;
        this.idGenerator = idGenerator;
        this.pointsDeductionPort = pointsDeductionPort;
        this.seckillLuaPort = seckillLuaPort;
        this.metricsPort = metricsPort;
        this.repository = repository;
        this.seckillRepository = seckillRepository;
        this.groupBuyRepository = groupBuyRepository;
        this.pricingPlanner = pricingPlanner;
        this.support = support;
    }

    Future<PlaceOrderResult> placeOrder(MallScope scope, long memberId, PlaceOrderCommand command) {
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
            FulfillmentType fulfillmentType = command.fulfillmentType() == null
                    ? FulfillmentType.DELIVERY : command.fulfillmentType();
            Long pickupStoreId = command.pickupStoreId();
            if (fulfillmentType == FulfillmentType.PICKUP) {
                require(pickupStoreId != null && pickupStoreId > 0L, "pickupStoreId",
                        "pickupStoreId is required for pickup fulfillment");
            } else {
                require(pickupStoreId == null, "pickupStoreId",
                        "pickupStoreId is only allowed for pickup fulfillment");
            }

            Future<Void> channelCheckFuture = Future.succeededFuture();
            if (!DefaultOrderService.LEDGER_BALANCE_CHANNEL.equals(payChannel)) {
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
                            return support.loadPayOrderDetails(scope.tenantId(), existing)
                                    .map(details -> new PlaceOrderResult(existing, details, null, true))
                                    .compose(res -> completePlaceOrderPhaseC(scope, res, openId, returnUrl));
                        }
                        Future<AddressSnapshot> addressFuture = fulfillmentType == FulfillmentType.PICKUP
                                ? Future.succeededFuture(null)
                                : support.resolveAddressSnapshot(
                                        scope.tenantId(), memberId, command.addressId(),
                                        command.receiverName(), command.receiverMobile(), command.receiverAddress(),
                                        command.receiverProvince(), command.receiverCity(), command.receiverDistrict(),
                                        explicitRegionCode, true);
                        return addressFuture
                                .compose(addressSnap -> pricingPlanner.buildCheckoutPlan(
                                                scope, memberId, command.items(),
                                                command.fromCart(), command.couponNo(), command.couponNos(),
                                                command.pointsToUse(), command.seckillActivityId(),
                                                command.groupBuyItemId(), command.groupBuyGroupId(),
                                                addressSnap == null ? List.of() : addressSnap.candidateRegionCodes(),
                                                fulfillmentType, pickupStoreId)
                                        .recover(cause -> repository.findPayOrderByIdempotencyKey(
                                                        pool, scope.tenantId(), memberId, idempotencyKey)
                                                .compose(replayed -> {
                                                    if (replayed != null) {
                                                        return Future.failedFuture(new EarlyIdemReplaySignal(replayed));
                                                    }
                                                    return Future.failedFuture(cause);
                                                }))
                                        .compose(plan -> {
                                            AddressSnapshot effectiveAddress = addressSnap;
                                            if (fulfillmentType == FulfillmentType.PICKUP) {
                                                PickupModels.StoreSnapshot pickup = plan.pickupStore();
                                                if (pickup == null) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.PICKUP_STORE_NOT_FOUND, "pickupStoreId",
                                                            "Pickup store snapshot is missing"));
                                                }
                                                if (plan.preview().groups().size() != 1) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.PICKUP_CROSS_STORE_NOT_SUPPORTED, "items",
                                                            "Pickup orders cannot combine products from multiple merchants"));
                                                }
                                                String fullAddress = String.join(" ",
                                                        pickup.provinceName(), pickup.cityName(),
                                                        pickup.districtName(), pickup.detailAddress()).strip();
                                                effectiveAddress = new AddressSnapshot(
                                                        null, pickup.contactName(), pickup.contactMobile(),
                                                        fullAddress, pickup.provinceName(), pickup.cityName(),
                                                        pickup.districtName(), pickup.regionCode(),
                                                        List.of(pickup.regionCode()));
                                            }
                                            AddressSnapshot finalAddress = effectiveAddress;
                                            boolean needsHold = DefaultOrderService.LEDGER_BALANCE_CHANNEL.equals(payChannel)
                                                    && plan.preview().payAmountCents() > 0L;
                                            Future<Map<String, String>> accountsFuture = needsHold
                                                    ? ledgerPort.ensureAccounts(scope, List.of(
                                                            new AccountSpec("BUYER_BALANCE", memberId,
                                                                    plan.preview().currency())))
                                                    : Future.succeededFuture(Map.of());
                                            return accountsFuture.compose(resolvedAccounts ->
                                                    reserveSeckillLuaIfNeeded(scope, memberId, plan)
                                                            .compose(reservedLua -> executePlaceOrderTx(
                                                                    scope, memberId, idempotencyKey, payChannel,
                                                                    tradeType, openId, returnUrl, ttlSeconds,
                                                                    finalAddress, buyerRemark,
                                                                    command.fromCart(), plan, resolvedAccounts)
                                                                    .recover(cause -> releaseSeckillLuaIfReserved(
                                                                                    scope, memberId, reservedLua)
                                                                            .transform(ignored ->
                                                                                    Future.failedFuture(cause)))));
                                        }))
                                .recover(cause -> {
                                    if (cause instanceof EarlyIdemReplaySignal sig) {
                                        return support.loadPayOrderDetails(scope.tenantId(), sig.payOrder())
                                                .map(details -> new PlaceOrderResult(sig.payOrder(), details, null, true))
                                                .compose(res -> completePlaceOrderPhaseC(scope, res, openId, returnUrl));
                                    }
                                    return Future.failedFuture(cause);
                                })
                                .onSuccess(res -> {
                                    if (!res.idempotentReplay()) {
                                        metricsPort.recordOrderCreated();
                                    }
                                });
                    });
        });
    }

    private Future<PlaceOrderResult> executePlaceOrderTx(MallScope scope, long memberId, String idempotencyKey,
                                                         String payChannel, String tradeType,
                                                         String openId, String returnUrl, int ttlSeconds,
                                                         AddressSnapshot addressSnap, String buyerRemark,
                                                         boolean fromCart, CheckoutPlan checkoutPlan,
                                                         Map<String, String> resolvedAccounts) {
        OrderPreviewResult preview = checkoutPlan.preview();
        List<UserCoupon> coupons = checkoutPlan.coupons();
        SeckillCheckoutPlan seckillPlan = checkoutPlan.seckillPlan();
        GroupBuyCheckoutPlan groupBuyPlan = checkoutPlan.groupBuyPlan();
        String orderType = groupBuyPlan != null ? "GROUP_BUY" : seckillPlan != null ? "SECKILL" : "NORMAL";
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

                                    // Step 3b: Group-buy slot + item stock reservation (after inventory to keep lock order)
                                    Future<GroupBuyRepository.GroupAllocation> groupReserveFuture =
                                            reserveFuture.map(ignored -> (GroupBuyRepository.GroupAllocation) null);
                                    if (groupBuyPlan != null) {
                                        String newGroupNo = groupBuyPlan.existingGroupId() == null
                                                ? idGenerator.nextId("GRP") : null;
                                        groupReserveFuture = reserveFuture.compose(ignored ->
                                                groupBuyRepository.reserveInOrderTx(
                                                        conn, scope.tenantId(), memberId, payOrderNo,
                                                        groupBuyPlan.item().id(), groupBuyPlan.activity().id(),
                                                        groupBuyPlan.existingGroupId(), groupBuyPlan.quantity(),
                                                        groupBuyPlan.unitPriceCents(), newGroupNo))
                                                .compose(allocation -> {
                                                    if (newGroupNo == null) {
                                                        return Future.succeededFuture(allocation);
                                                    }
                                                    String payloadJson = new JsonObject()
                                                            .put("tenantId", scope.tenantId())
                                                            .put("groupId", Long.toUnsignedString(
                                                                    allocation.group().id()))
                                                            .put("groupNo", allocation.group().groupNo())
                                                            .encode();
                                                    return outboxPort.publish(conn,
                                                                    GroupBuyService.TOPIC_GROUP_BUY_EXPIRE,
                                                                    "GROUP_BUY_EXPIRE:" + allocation.group().groupNo(),
                                                                    payloadJson, allocation.group().expiresAt())
                                                            .map(ignored -> allocation);
                                                });
                                    }

                                    // Step 4: Insert L2 mall_order -> L3 mall_order_item -> mall_order_promo_allocation
                                    Future<List<OrderDetail>> ordersFuture = groupReserveFuture.compose(ignored ->
                                            insertOrdersAndItems(conn, scope.tenantId(), memberId, payOrder, preview,
                                                    checkoutPlan.layerAllocationsBySku(), addressSnap, buyerRemark,
                                                    checkoutPlan.pickupStore()));

                                    return ordersFuture.compose(orderDetails -> {
                                        // Step 5: Ledger hold if LEDGER_BALANCE and payAmount > 0
                                        Future<PayOrder> holdFuture = Future.succeededFuture(payOrder);
                                        if (DefaultOrderService.LEDGER_BALANCE_CHANNEL.equals(payChannel)
                                                && preview.payAmountCents() > 0L) {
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
                                            return outboxPort.publish(conn, DefaultOrderService.TOPIC_ORDER_TIMEOUT_CLOSE,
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
            AddressSnapshot addressSnap, String buyerRemark,
            PickupModels.StoreSnapshot pickupStore) {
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
                            addressSnap.district(), addressSnap.regionCode(), buyerRemark,
                            FulfillmentType.valueOf(preview.fulfillmentType()), pickupStore)
                    .compose(order -> insertGroupItems(conn, tenantId, order, group, layerAllocationsBySku)
                            .map(detail -> {
                                details.add(detail);
                                return details;
                            })));
        }
        return chain;
    }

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
                    .onSuccess(ignored -> metricsPort.recordPaymentResult(true))
                    .compose(ignored -> support.loadPayOrderAndDetails(scope.tenantId(), payOrder.payOrderNo()))
                    .map(loaded -> new PlaceOrderResult(
                            loaded.payOrder(), loaded.details(), null, txResult.idempotentReplay()));
        }
        if (DefaultOrderService.LEDGER_BALANCE_CHANNEL.equals(payOrder.payChannel())
                || payOrder.status() != PayOrderStatus.UNPAID) {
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

    private Future<PlaceOrderResult> replayPlaceOrderAfterRollback(MallScope scope, long memberId,
                                                                   String idempotencyKey) {
        return repository.findPayOrderByIdempotencyKey(pool, scope.tenantId(), memberId, idempotencyKey)
                .compose(existing -> {
                    if (existing == null) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.CONFLICT, "idempotencyKey",
                                "Idempotent replay conflict for key: " + idempotencyKey));
                    }
                    return support.loadPayOrderDetails(scope.tenantId(), existing)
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
                            .compose(orders -> repository.markPayOrderPaid(conn, scope.tenantId(), payOrder.id(), null)
                                    .compose(ignored -> repository.markOrdersPaid(conn, scope.tenantId(), payOrderNo))
                                    .compose(ignored -> repository.recordOrderPaidAnalyticsEvents(
                                            conn, scope.tenantId(), payOrderNo, payOrder.memberId(), orders)))
                            .compose(ignored -> payOrder.couponNos().isEmpty()
                                    ? Future.succeededFuture()
                                    : repository.markCouponUsed(conn, scope.tenantId(), payOrderNo))
                            .compose(ignored -> "SECKILL".equals(payOrder.orderType())
                                    ? seckillRepository.confirmSeckillOrders(conn, scope.tenantId(), payOrderNo)
                                    : Future.succeededFuture())
                            .compose(ignored -> inventoryService.confirmWithConnection(
                                    conn, scope, new ConfirmInventoryCommand(payOrderNo, payOrderNo)))
                            .compose(ignored -> "GROUP_BUY".equals(payOrder.orderType())
                                    ? confirmGroupBuyZeroAmount(conn, scope, payOrderNo)
                                    : Future.succeededFuture())
                            .compose(ignored -> support.publishPaidOutbox(conn, scope.tenantId(), payOrder));
                }));
    }

    private Future<Void> confirmGroupBuyZeroAmount(SqlConnection conn, MallScope scope, String payOrderNo) {
        return groupBuyRepository.confirmParticipantPaid(conn, scope.tenantId(), payOrderNo)
                .compose(result -> {
                    if (result == null || result.participant() == null) {
                        return Future.succeededFuture();
                    }
                    Future<Void> chain = Future.succeededFuture();
                    var group = result.group();
                    if (result.groupFailedNow() || result.latePaidOnFailed()) {
                        String reason = group != null && group.failureReason() != null
                                ? group.failureReason() : "GROUP_BUY_EXPIRED";
                        String payloadJson = new JsonObject()
                                .put("tenantId", scope.tenantId())
                                .put("groupId", group == null ? null : Long.toUnsignedString(group.id()))
                                .put("groupNo", group == null ? null : group.groupNo())
                                .put("failureReason", reason)
                                .encode();
                        chain = chain.compose(ignored -> outboxPort.publish(conn,
                                        GroupBuyService.TOPIC_GROUP_BUY_FAILED,
                                        "GROUP_BUY_FAILED:" + (group == null ? payOrderNo : group.groupNo())
                                                + ":PAY:" + payOrderNo,
                                        payloadJson, Instant.now())
                                .mapEmpty());
                    }
                    if (result.groupSucceededNow()) {
                        String payloadJson = new JsonObject()
                                .put("tenantId", scope.tenantId())
                                .put("groupId", group == null ? null : Long.toUnsignedString(group.id()))
                                .put("groupNo", group == null ? null : group.groupNo())
                                .encode();
                        chain = chain.compose(ignored -> outboxPort.publish(conn,
                                        GroupBuyService.TOPIC_GROUP_BUY_SUCCESS,
                                        "GROUP_BUY_SUCCESS:" + (group == null ? payOrderNo : group.groupNo()),
                                        payloadJson, Instant.now())
                                .mapEmpty());
                    }
                    return chain;
                });
    }

    private Future<List<SeckillLinePlan>> reserveSeckillLuaIfNeeded(MallScope scope, long memberId, CheckoutPlan plan) {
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

    private Future<Void> releaseSeckillLuaIfReserved(MallScope scope, long memberId, List<SeckillLinePlan> reserved) {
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

    private record OrderItemPair(List<OrderItem> items, List<OrderPromoAllocation> allocations) {}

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
