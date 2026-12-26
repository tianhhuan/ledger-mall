package io.ledgermall.core.internal;

import io.ledgermall.core.command.OrderLineInput;
import io.ledgermall.core.command.PreviewOrderCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.internal.OrderRepository.SkuSnapshot;
import io.ledgermall.core.internal.OrderSupport.CheckoutPlan;
import io.ledgermall.core.model.FulfillmentType;
import io.ledgermall.core.model.GroupBuyActivity;
import io.ledgermall.core.internal.OrderSupport.SeckillCheckoutPlan;
import io.ledgermall.core.internal.OrderSupport.SeckillLinePlan;
import io.ledgermall.core.model.GroupBuyActivityStatus;
import io.ledgermall.core.model.GroupBuyCheckoutPlan;
import io.ledgermall.core.model.GroupBuyItem;
import io.ledgermall.core.model.GroupBuyItemStatus;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderPreviewGroup;
import io.ledgermall.core.model.OrderPreviewLine;
import io.ledgermall.core.model.OrderPreviewResult;
import io.ledgermall.core.model.PickupModels;
import io.ledgermall.core.model.SeckillActivity;
import io.ledgermall.core.model.SeckillActivityStatus;
import io.ledgermall.core.model.SeckillItem;
import io.ledgermall.core.model.SeckillItemStatus;
import io.ledgermall.core.model.ShippingTemplateDetail;
import io.ledgermall.core.model.UserCoupon;
import io.ledgermall.core.model.UserCouponStatus;
import io.ledgermall.core.service.ShippingFeeCalculator;
import io.ledgermall.core.service.ShippingFeeCalculator.ShippingLine;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.GovernancePolicy.MerchantOperationType;
import io.ledgermall.core.spi.OrderSplitStrategy;
import io.ledgermall.core.spi.OrderSplitStrategy.OrderLineSpec;
import io.ledgermall.core.spi.OrderSplitStrategy.OrderSplitGroup;
import io.ledgermall.core.spi.OrderSplitStrategy.OrderSplitPlan;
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
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import static io.ledgermall.core.internal.MallSql.checked;
import static io.ledgermall.core.internal.MallSql.require;
import static io.ledgermall.core.internal.OrderSupport.normalizeOptional;
import static io.ledgermall.core.internal.OrderSupport.normalizeRegionCode;

/**
 * Package-private checkout pricing, seckill validation, coupon stacking, and preview planner.
 */
final class OrderPricingPlanner {

    private static final BigInteger BPS_SCALE = BigInteger.valueOf(10_000L);

    private final Pool pool;
    private final GovernancePolicy governancePolicy;
    private final OrderSplitStrategy orderSplitStrategy;
    private final PromoAllocationStrategy promoAllocationStrategy;
    private final PointsDeductionPort pointsDeductionPort;
    private final OrderRepository repository;
    private final CouponRepository couponRepository;
    private final ShippingTemplateRepository shippingTemplateRepository;
    private final SeckillRepository seckillRepository;
    private final GroupBuyRepository groupBuyRepository;
    private final PickupRepository pickupRepository = new PickupRepository();
    private final OrderSupport support;

    OrderPricingPlanner(Pool pool,
                        GovernancePolicy governancePolicy,
                        OrderSplitStrategy orderSplitStrategy,
                        PromoAllocationStrategy promoAllocationStrategy,
                        PointsDeductionPort pointsDeductionPort,
                        OrderRepository repository,
                        CouponRepository couponRepository,
                        ShippingTemplateRepository shippingTemplateRepository,
                        SeckillRepository seckillRepository,
                        GroupBuyRepository groupBuyRepository,
                        OrderSupport support) {
        this.pool = pool;
        this.governancePolicy = governancePolicy;
        this.orderSplitStrategy = orderSplitStrategy;
        this.promoAllocationStrategy = promoAllocationStrategy;
        this.pointsDeductionPort = pointsDeductionPort;
        this.repository = repository;
        this.couponRepository = couponRepository;
        this.shippingTemplateRepository = shippingTemplateRepository;
        this.seckillRepository = seckillRepository;
        this.groupBuyRepository = groupBuyRepository;
        this.support = support;
    }

    Future<OrderPreviewResult> previewOrder(MallScope scope, long memberId, PreviewOrderCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(command != null, "command", "command is required");
            String explicitRegionCode = normalizeRegionCode(command.receiverRegionCode());
            FulfillmentType fulfillmentType = command.fulfillmentType() == null
                    ? FulfillmentType.DELIVERY : command.fulfillmentType();
            Long pickupStoreId = command.pickupStoreId();
            if (fulfillmentType == FulfillmentType.PICKUP) {
                if (pickupStoreId == null || pickupStoreId <= 0L) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.INVALID_ARGUMENT, "pickupStoreId",
                            "pickupStoreId is required for pickup fulfillment"));
                }
                return buildCheckoutPlan(scope, memberId, command.items(), command.fromCart(),
                        command.couponNo(), command.couponNos(), command.pointsToUse(),
                        command.seckillActivityId(), null, null,
                        List.of(), fulfillmentType, pickupStoreId).map(CheckoutPlan::preview);
            }
            if (pickupStoreId != null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "pickupStoreId",
                        "pickupStoreId is only allowed for pickup fulfillment"));
            }
            return support.resolveAddressSnapshot(scope.tenantId(), memberId, command.addressId(),
                    null, null, null, null, null, null, explicitRegionCode, false)
                    .compose(snap -> buildCheckoutPlan(scope, memberId, command.items(), command.fromCart(),
                            command.couponNo(), command.couponNos(), command.pointsToUse(),
                            command.seckillActivityId(), null, null,
                            snap.candidateRegionCodes(), fulfillmentType, null).map(CheckoutPlan::preview));
        });
    }

    Future<CheckoutPlan> buildCheckoutPlan(MallScope scope, long memberId, List<OrderLineInput> rawItems,
                                           boolean fromCart, String rawCouponNo, List<String> rawCouponNos,
                                           long pointsToUse, Long seckillActivityId,
                                           Long groupBuyItemId, Long groupBuyGroupId,
                                           List<String> regionCodes,
                                           FulfillmentType fulfillmentType, Long pickupStoreId) {
        if (pointsToUse < 0L) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "pointsToUse", "pointsToUse must be >= 0"));
        }
        FulfillmentType effectiveFulfillment = fulfillmentType == null
                ? FulfillmentType.DELIVERY : fulfillmentType;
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
                                pointsToUse, seckillActivityId, groupBuyItemId, groupBuyGroupId,
                                regionCodes, effectiveFulfillment, pickupStoreId));
            });
        });
    }

    private Future<CheckoutPlan> evaluateAndPrice(MallScope scope, long memberId, List<OrderLineInput> sortedInputs,
                                                  Map<Long, SkuSnapshot> snapshots, String rawCouponNo,
                                                  List<String> rawCouponNos, long pointsToUse,
                                                  Long seckillActivityId, Long groupBuyItemId,
                                                  Long groupBuyGroupId, List<String> regionCodes,
                                                  FulfillmentType fulfillmentType, Long pickupStoreId) {
        if (seckillActivityId != null && groupBuyItemId != null) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "groupBuyItemId",
                    "Seckill and group-buy checkout modes cannot be combined"));
        }
        if (groupBuyItemId == null && groupBuyGroupId != null) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "groupBuyItemId",
                    "groupBuyItemId is required when joining a group-buy group"));
        }
        if (fulfillmentType == FulfillmentType.PICKUP) {
            if (seckillActivityId != null || groupBuyItemId != null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PICKUP_NOT_SUPPORTED, "fulfillmentType",
                        "Pickup fulfillment is not supported for seckill or group-buy orders"));
            }
            if (pickupStoreId == null || pickupStoreId <= 0L) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "pickupStoreId",
                        "pickupStoreId is required for pickup fulfillment"));
            }
            return resolvePickupStoreSnapshot(scope, pickupStoreId, sortedInputs, snapshots)
                    .compose(pickupStore -> priceRegular(scope, memberId, sortedInputs, snapshots,
                            rawCouponNo, rawCouponNos, pointsToUse, regionCodes, pickupStore));
        }
        if (pickupStoreId != null) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "pickupStoreId",
                    "pickupStoreId is only allowed for pickup fulfillment"));
        }
        if (seckillActivityId != null) {
            return evaluateSeckillAndPrice(scope, memberId, sortedInputs, snapshots,
                    rawCouponNo, rawCouponNos, pointsToUse, seckillActivityId, regionCodes);
        }
        if (groupBuyItemId != null) {
            return evaluateGroupBuyAndPrice(scope, memberId, sortedInputs, snapshots,
                    rawCouponNo, rawCouponNos, pointsToUse, groupBuyItemId, groupBuyGroupId, regionCodes);
        }
        return priceRegular(scope, memberId, sortedInputs, snapshots, rawCouponNo, rawCouponNos,
                pointsToUse, regionCodes, null);
    }

    private Future<PickupModels.StoreSnapshot> resolvePickupStoreSnapshot(
            MallScope scope, long pickupStoreId, List<OrderLineInput> sortedInputs,
            Map<Long, SkuSnapshot> snapshots) {
        String tenantId = scope.tenantId();
        return pickupRepository.findSetting(pool, tenantId).compose(setting -> {
            if (!setting.enabled()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PICKUP_DISABLED, "fulfillmentType",
                        "Pickup fulfillment is disabled"));
            }
            return pickupRepository.findStoreById(pool, tenantId, pickupStoreId, true).compose(store -> {
                if (store == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PICKUP_STORE_NOT_FOUND, "pickupStoreId",
                            "Pickup store not found: " + pickupStoreId));
                }
                if (store.status() != PickupModels.StoreStatus.ACTIVE) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PICKUP_STORE_UNAVAILABLE, "pickupStoreId",
                            "Pickup store is disabled: " + pickupStoreId));
                }
                var merchantIds = new TreeSet<Long>();
                var spuIds = new TreeSet<Long>();
                for (OrderLineInput input : sortedInputs) {
                    SkuSnapshot snap = snapshots.get(input.skuId());
                    if (snap == null) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.SKU_NOT_FOUND, "skuId", "SKU not found: " + input.skuId()));
                    }
                    if (snap.itemType() != ItemType.PHYSICAL) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.PICKUP_ITEM_NOT_SUPPORTED, "items",
                                "Virtual items are not supported for pickup: " + input.skuId()));
                    }
                    merchantIds.add(snap.merchantId());
                    spuIds.add(snap.spuId());
                }
                if (merchantIds.size() != 1) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PICKUP_CROSS_STORE_NOT_SUPPORTED, "items",
                            "Pickup orders cannot combine products from multiple merchants"));
                }
                long merchantId = merchantIds.iterator().next();
                if (PickupRepository.productMerchant(store.merchantId()) != merchantId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PICKUP_STORE_UNAVAILABLE, "pickupStoreId",
                            "Pickup store does not belong to the order merchant"));
                }
                if (!store.productSpuIds().containsAll(spuIds)) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PICKUP_ITEM_NOT_SUPPORTED, "items",
                            "Order items are not supported by pickup store " + pickupStoreId));
                }
                return Future.succeededFuture(PickupRepository.snapshotOf(store));
            });
        });
    }

    private Future<CheckoutPlan> priceRegular(MallScope scope, long memberId, List<OrderLineInput> sortedInputs,
                                              Map<Long, SkuSnapshot> snapshots, String rawCouponNo,
                                              List<String> rawCouponNos, long pointsToUse,
                                              List<String> regionCodes,
                                              PickupModels.StoreSnapshot pickupStore) {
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
                                            null, null, templatesById, regionCodes, pickupStore)));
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
                                            new SeckillCheckoutPlan(activity, reservedSeckillSpecs), null,
                                            templatesById, regionCodes, null)));
                });
    }

    private Future<CheckoutPlan> evaluateGroupBuyAndPrice(MallScope scope, long memberId,
                                                          List<OrderLineInput> sortedInputs,
                                                          Map<Long, SkuSnapshot> snapshots,
                                                          String rawCouponNo, List<String> rawCouponNos,
                                                          long pointsToUse, long groupBuyItemId,
                                                          Long groupBuyGroupId,
                                                          List<String> regionCodes) {
        if (groupBuyItemId <= 0L) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "groupBuyItemId", "groupBuyItemId must be positive"));
        }
        if (sortedInputs.size() != 1) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "items",
                    "Group-buy orders must contain exactly one SKU line"));
        }
        if ((rawCouponNo != null && !rawCouponNo.isBlank())
                || (rawCouponNos != null && rawCouponNos.stream().anyMatch(c -> c != null && !c.isBlank()))
                || pointsToUse > 0L) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.GROUP_BUY_PROMO_NOT_ALLOWED, "couponNo",
                    "Group-buy orders cannot stack coupons or points"));
        }
        OrderLineInput input = sortedInputs.getFirst();
        String tenantId = scope.tenantId();
        return groupBuyRepository.findItemById(pool, tenantId, groupBuyItemId).compose(item -> {
            if (item == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.GROUP_BUY_ITEM_NOT_FOUND, "groupBuyItemId",
                        "Group-buy item not found: " + groupBuyItemId));
            }
            if (item.status() != GroupBuyItemStatus.ACTIVE) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.GROUP_BUY_ITEM_NOT_FOUND, "groupBuyItemId",
                        "Group-buy item is not active: " + groupBuyItemId));
            }
            return groupBuyRepository.findActivityById(pool, tenantId, item.activityId()).compose(activity -> {
                if (activity == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_ACTIVITY_NOT_FOUND, "groupBuyItemId",
                            "Group-buy activity not found for item: " + groupBuyItemId));
                }
                if (!activity.buyerEntryEnabled()) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_ENTRY_DISABLED, "groupBuyItemId",
                            "Group-buy buyer entry is disabled"));
                }
                Instant now = Instant.now();
                if (activity.status() != GroupBuyActivityStatus.ACTIVE
                        || now.isBefore(activity.startAt())
                        || !now.isBefore(activity.endAt())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_NOT_ACTIVE, "groupBuyItemId",
                            "Group-buy activity is not active: " + activity.id()));
                }
                if (input.skuId() != item.skuId()) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.INVALID_ARGUMENT, "items",
                            "SKU does not match group-buy item: " + input.skuId()));
                }
                if (input.quantity() > item.purchaseLimit()) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_LIMIT_EXCEEDED, "quantity",
                            "Quantity " + input.quantity() + " exceeds purchaseLimit "
                                    + item.purchaseLimit()));
                }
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
                if (snap.merchantId() != item.merchantId()) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.INVALID_ARGUMENT, "groupBuyItemId",
                            "Group-buy item SKU does not belong to the configured merchant"));
                }
                long unitPrice = item.groupPriceCents();
                long subtotal = Math.multiplyExact(unitPrice, (long) input.quantity());
                var lineSpecs = List.of(new OrderLineSpec(
                        snap.skuId(), snap.merchantId(), unitPrice, input.quantity(), subtotal));
                var merchantIds = new TreeSet<Long>();
                merchantIds.add(snap.merchantId());
                var shippingTemplateIds = new TreeSet<Long>();
                if (snap.itemType() == ItemType.PHYSICAL && snap.shippingTemplateId() != null) {
                    shippingTemplateIds.add(snap.shippingTemplateId());
                }
                Future<Void> govChain = evaluateMerchantsGovernance(scope, merchantIds);
                Future<Map<Long, ShippingTemplateDetail>> templatesFuture = shippingTemplateIds.isEmpty()
                        ? Future.succeededFuture(Map.of())
                        : shippingTemplateRepository.findDetailsByIds(pool, tenantId, shippingTemplateIds);
                return govChain.compose(ignored -> templatesFuture)
                        .compose(templatesById -> orderSplitStrategy.split(scope, lineSpecs)
                                .map(splitPlan -> assembleCheckoutPlan(
                                        splitPlan, snapshots, List.of(), null, 0L, 0L,
                                        null, new GroupBuyCheckoutPlan(activity, item,
                                                groupBuyGroupId, input.quantity(), unitPrice),
                                        templatesById, regionCodes, null)));
            });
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
                                                     GroupBuyCheckoutPlan groupBuyPlan,
                                                     Map<Long, ShippingTemplateDetail> templatesById,
                                                     List<String> regionCodes,
                                                     PickupModels.StoreSnapshot pickupStore) {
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
            long groupShipping = pickupStore != null ? 0L
                    : ShippingFeeCalculator.calculateWithCandidates(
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
                DefaultOrderService.DEFAULT_CURRENCY, totalGoods, totalShipping, totalDiscount,
                totalPlatformDiscount, totalMerchantDiscount, payAmount, primaryCouponNo, couponNos,
                pointsUsed, pointsDiscountCents, previewGroups,
                pickupStore == null ? "DELIVERY" : "PICKUP", pickupStore);
        return new CheckoutPlan(preview, coupons, layerAllocsBySku, seckillPlan, groupBuyPlan, pickupStore);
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

    private record StackedPromoBundle(StackedPromoResult result, long pointsUsed, long pointsDiscountCents) {}
}
