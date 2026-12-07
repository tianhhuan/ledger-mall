package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.adminplatform.api.TenantScope;
import io.ledgermall.core.command.AddSkuCommand;
import io.ledgermall.core.command.AdjustInventoryCommand;
import io.ledgermall.core.command.ApplyAfterSaleCommand;
import io.ledgermall.core.command.ApplyAfterSaleItemInput;
import io.ledgermall.core.command.ArbitrateAfterSaleCommand;
import io.ledgermall.core.command.AuditSpuCommand;
import io.ledgermall.core.command.ConfirmReturnReceiptCommand;
import io.ledgermall.core.command.CreateCategoryCommand;
import io.ledgermall.core.command.CreateCouponTemplateCommand;
import io.ledgermall.core.command.CreateGuaranteeCommand;
import io.ledgermall.core.command.CreateReviewCommand;
import io.ledgermall.core.command.CreateShipmentCommand;
import io.ledgermall.core.command.CreateShipmentItemInput;
import io.ledgermall.core.command.CreateShippingTemplateCommand;
import io.ledgermall.core.command.CreateSkuSpec;
import io.ledgermall.core.command.CreateSpuCommand;
import io.ledgermall.core.command.EscalateAfterSaleCommand;
import io.ledgermall.core.command.ListAdminSpusQuery;
import io.ledgermall.core.command.ListAfterSalesQuery;
import io.ledgermall.core.command.ListCouponTemplatesQuery;
import io.ledgermall.core.command.ListMembersQuery;
import io.ledgermall.core.command.ListOrdersQuery;
import io.ledgermall.core.command.ListShippingTemplatesQuery;
import io.ledgermall.core.command.ListStoreSpusQuery;
import io.ledgermall.core.command.LoginMemberCommand;
import io.ledgermall.core.command.OrderLineInput;
import io.ledgermall.core.command.PlaceOrderCommand;
import io.ledgermall.core.command.PreviewOrderCommand;
import io.ledgermall.core.command.RegisterMemberCommand;
import io.ledgermall.core.command.ReviewAfterSaleCommand;
import io.ledgermall.core.command.SaveMemberAddressCommand;
import io.ledgermall.core.command.ShippingTemplateRuleSpec;
import io.ledgermall.core.command.SubmitReturnShipmentCommand;
import io.ledgermall.core.command.UpdateCategoryCommand;
import io.ledgermall.core.command.UpdateGuaranteeCommand;
import io.ledgermall.core.command.UpdateShippingTemplateCommand;
import io.ledgermall.core.command.UpdateSpuCommand;
import io.ledgermall.core.command.UpsertCartItemCommand;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AfterSaleDecision;
import io.ledgermall.core.model.AfterSaleStatus;
import io.ledgermall.core.model.AfterSaleType;
import io.ledgermall.core.model.AuditDecision;
import io.ledgermall.core.model.AuditStatus;
import io.ledgermall.core.model.CategoryStatus;
import io.ledgermall.core.model.CouponDiscountType;
import io.ledgermall.core.model.CouponTemplateStatus;
import io.ledgermall.core.model.GuaranteeServiceStatus;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MediaOwnerType;
import io.ledgermall.core.model.MemberStatus;
import io.ledgermall.core.model.OpsConfigModels.OpsSlotType;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.ReviewStatus;
import io.ledgermall.core.model.SaleStatus;
import io.ledgermall.core.model.SeckillActivityStatus;
import io.ledgermall.core.model.SeckillItemStatus;
import io.ledgermall.core.model.ShippingChargeType;
import io.ledgermall.core.model.ShippingTemplateStatus;
import io.ledgermall.core.model.SpuSortOrder;
import io.ledgermall.core.model.UserCouponStatus;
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
import io.ledgermall.core.service.MallCoreJson;
import io.ledgermall.core.service.MediaService;
import io.ledgermall.core.service.MemberAddressService;
import io.ledgermall.core.service.MemberService;
import io.ledgermall.core.service.OpsConfigService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.ProductReviewService;
import io.ledgermall.core.service.ProductService;
import io.ledgermall.core.service.RegionService;
import io.ledgermall.core.service.SeckillService;
import io.ledgermall.core.service.ShipmentService;
import io.ledgermall.core.service.ShippingTemplateService;
import io.ledgermall.core.spi.PaymentGateway.RawPaymentCallback;
import io.ledgermall.core.spi.PromoAllocationStrategy.FundingParty;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

final class MallHttpHandlers {
    private final MemberService memberService;
    private final CategoryService categoryService;
    private final ProductService productService;
    private final InventoryService inventoryService;
    private final CartService cartService;
    private final CouponService couponService;
    private final OrderService orderService;
    private final ShippingTemplateService shippingTemplateService;
    private final ShipmentService shipmentService;
    private final AfterSaleService afterSaleService;
    private final MallOpsReconcileService opsReconcileService;
    private final MallChannelOpsService channelOpsService;
    private final MallPaymentCompensatorService compensatorService;
    private final RegionService regionService;
    private final MemberAddressService memberAddressService;
    private final ExpressCarrierService expressCarrierService;
    private final LogisticsService logisticsService;
    private final FavoriteService favoriteService;
    private final MediaService mediaService;
    private final GuaranteeCatalogService guaranteeCatalogService;
    private final ProductReviewService productReviewService;
    private final MallAnalyticsService analyticsService;
    private final SeckillService seckillService;
    private final DistributionService distributionService;
    private final OpsConfigService opsConfigService;
    private final MallRealmAuthenticator authenticator;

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
                     MallRealmAuthenticator authenticator) {
        this.memberService = Objects.requireNonNull(memberService, "memberService");
        this.categoryService = Objects.requireNonNull(categoryService, "categoryService");
        this.productService = Objects.requireNonNull(productService, "productService");
        this.inventoryService = Objects.requireNonNull(inventoryService, "inventoryService");
        this.cartService = Objects.requireNonNull(cartService, "cartService");
        this.couponService = Objects.requireNonNull(couponService, "couponService");
        this.orderService = Objects.requireNonNull(orderService, "orderService");
        this.shippingTemplateService = Objects.requireNonNull(shippingTemplateService, "shippingTemplateService");
        this.shipmentService = Objects.requireNonNull(shipmentService, "shipmentService");
        this.afterSaleService = Objects.requireNonNull(afterSaleService, "afterSaleService");
        this.opsReconcileService = Objects.requireNonNull(opsReconcileService, "opsReconcileService");
        this.channelOpsService = Objects.requireNonNull(channelOpsService, "channelOpsService");
        this.compensatorService = Objects.requireNonNull(compensatorService, "compensatorService");
        this.regionService = Objects.requireNonNull(regionService, "regionService");
        this.memberAddressService = Objects.requireNonNull(memberAddressService, "memberAddressService");
        this.expressCarrierService = Objects.requireNonNull(expressCarrierService, "expressCarrierService");
        this.logisticsService = Objects.requireNonNull(logisticsService, "logisticsService");
        this.favoriteService = Objects.requireNonNull(favoriteService, "favoriteService");
        this.mediaService = Objects.requireNonNull(mediaService, "mediaService");
        this.guaranteeCatalogService = Objects.requireNonNull(guaranteeCatalogService, "guaranteeCatalogService");
        this.productReviewService = Objects.requireNonNull(productReviewService, "productReviewService");
        this.analyticsService = Objects.requireNonNull(analyticsService, "analyticsService");
        this.seckillService = Objects.requireNonNull(seckillService, "seckillService");
        this.distributionService = Objects.requireNonNull(distributionService, "distributionService");
        this.opsConfigService = Objects.requireNonNull(opsConfigService, "opsConfigService");
        this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        Map<String, Function<RoutingContext, Future<?>>> operations = Map.ofEntries(
                Map.entry("mallRegisterMember", this::register),
                Map.entry("mallLoginMember", this::login),
                Map.entry("mallLogoutMember", this::logout),
                Map.entry("mallGetCurrentMember", this::currentMember),
                Map.entry("mallListMembers", this::listMembers),
                Map.entry("mallUpdateMemberStatus", this::updateMemberStatus),
                Map.entry("mallListStoreCategories", this::listStoreCategories),
                Map.entry("mallListStoreSpus", this::listStoreSpus),
                Map.entry("mallGetStoreSpuDetail", this::getStoreSpuDetail),
                Map.entry("mallAdminListCategories", this::adminListCategories),
                Map.entry("mallAdminCreateCategory", this::adminCreateCategory),
                Map.entry("mallAdminUpdateCategory", this::adminUpdateCategory),
                Map.entry("mallAdminListSpus", this::adminListSpus),
                Map.entry("mallAdminCreateSpu", this::adminCreateSpu),
                Map.entry("mallAdminGetSpu", this::adminGetSpu),
                Map.entry("mallAdminUpdateSpu", this::adminUpdateSpu),
                Map.entry("mallAdminAddSku", this::adminAddSku),
                Map.entry("mallAdminPublishSpu", this::adminPublishSpu),
                Map.entry("mallAdminAuditSpu", this::adminAuditSpu),
                Map.entry("mallAdminChangeSpuSaleStatus", this::adminChangeSpuSaleStatus),
                Map.entry("mallAdminGetInventory", this::adminGetInventory),
                Map.entry("mallAdminAdjustInventory", this::adminAdjustInventory),
                Map.entry("mallAdminListInventoryLogs", this::adminListInventoryLogs),
                // Slice 1.3 cart, coupons, orders, payments
                Map.entry("mallGetCart", this::getCart),
                Map.entry("mallUpsertCartItem", this::upsertCartItem),
                Map.entry("mallRemoveCartItem", this::removeCartItem),
                Map.entry("mallAdminCreateCouponTemplate", this::adminCreateCouponTemplate),
                Map.entry("mallAdminListCouponTemplates", this::adminListCouponTemplates),
                Map.entry("mallListCouponTemplates", this::listCouponTemplates),
                Map.entry("mallClaimCoupon", this::claimCoupon),
                Map.entry("mallListMyCoupons", this::listMyCoupons),
                Map.entry("mallPreviewOrder", this::previewOrder),
                Map.entry("mallPlaceOrder", this::placeOrder),
                Map.entry("mallListMyOrders", this::listMyOrders),
                Map.entry("mallGetMyOrder", this::getMyOrder),
                Map.entry("mallCancelPayOrder", this::cancelPayOrder),
                Map.entry("mallConfirmBalancePayment", this::confirmBalancePayment),
                Map.entry("mallCompleteOrder", this::completeOrder),
                Map.entry("mallPaymentCallback", this::paymentCallback),
                Map.entry("mallAdminListOrders", this::adminListOrders),
                Map.entry("mallAdminGetOrder", this::adminGetOrder),
                // Slice 1.4 shipping templates, shipments, after-sales
                Map.entry("mallAdminCreateShippingTemplate", this::adminCreateShippingTemplate),
                Map.entry("mallAdminListShippingTemplates", this::adminListShippingTemplates),
                Map.entry("mallAdminUpdateShippingTemplate", this::adminUpdateShippingTemplate),
                Map.entry("mallAdminCreateShipment", this::adminCreateShipment),
                Map.entry("mallAdminListOrderShipments", this::adminListOrderShipments),
                Map.entry("mallListMyOrderShipments", this::listMyOrderShipments),
                Map.entry("mallApplyAfterSale", this::applyAfterSale),
                Map.entry("mallListMyAfterSales", this::listMyAfterSales),
                Map.entry("mallGetMyAfterSale", this::getMyAfterSale),
                Map.entry("mallCancelAfterSale", this::cancelAfterSale),
                Map.entry("mallSubmitReturnShipment", this::submitReturnShipment),
                Map.entry("mallEscalateAfterSale", this::escalateAfterSale),
                Map.entry("mallAdminListAfterSales", this::adminListAfterSales),
                Map.entry("mallAdminGetAfterSale", this::adminGetAfterSale),
                Map.entry("mallAdminMerchantReviewAfterSale", this::adminMerchantReviewAfterSale),
                Map.entry("mallAdminConfirmReturnReceipt", this::adminConfirmReturnReceipt),
                Map.entry("mallAdminArbitrateAfterSale", this::adminArbitrateAfterSale),
                Map.entry("mallAdminRetryAfterSaleRefund", this::adminRetryAfterSaleRefund),
                // Phase 2B ops reconciliation patrol
                Map.entry("mallAdminListOpsReconcileLogs", this::adminListOpsReconcileLogs),
                Map.entry("mallAdminTriggerOpsReconcile", this::adminTriggerOpsReconcile),
                // Slice S1-A payment channels, cashier poll, callback audit & T+1 channel bills
                Map.entry("mallListPaymentChannels", this::listPaymentChannels),
                Map.entry("mallGetPayOrder", this::getPayOrder),
                Map.entry("mallAdminListPaymentChannels", this::adminListPaymentChannels),
                Map.entry("mallAdminUpdatePaymentChannel", this::adminUpdatePaymentChannel),
                Map.entry("mallAdminListPaymentCallbacks", this::adminListPaymentCallbacks),
                Map.entry("mallAdminTriggerPaymentCompensate", this::adminTriggerPaymentCompensate),
                Map.entry("mallAdminReconcileChannelBill", this::adminReconcileChannelBill),
                Map.entry("mallAdminListChannelBills", this::adminListChannelBills),
                Map.entry("mallAdminListChannelBillItems", this::adminListChannelBillItems),
                // Slice S1-B media, regions, addresses, express carriers, logistics tracks, shops & favorites
                Map.entry("mallGetStoreShop", this::getStoreShop),
                Map.entry("mallListStoreShopSpus", this::listStoreShopSpus),
                Map.entry("mallGetRegionTree", this::getRegionTree),
                Map.entry("mallListExpressCarriers", this::listExpressCarriers),
                Map.entry("mallListMyAddresses", this::listMyAddresses),
                Map.entry("mallCreateMyAddress", this::createMyAddress),
                Map.entry("mallUpdateMyAddress", this::updateMyAddress),
                Map.entry("mallDeleteMyAddress", this::deleteMyAddress),
                Map.entry("mallSetDefaultMyAddress", this::setDefaultMyAddress),
                Map.entry("mallListMyFavorites", this::listMyFavorites),
                Map.entry("mallGetFavoriteStatus", this::getFavoriteStatus),
                Map.entry("mallAddFavorite", this::addFavorite),
                Map.entry("mallRemoveFavorite", this::removeFavorite),
                Map.entry("mallPresignMedia", this::presignMemberMedia),
                Map.entry("mallConfirmMedia", this::confirmMemberMedia),
                Map.entry("mallAdminPresignMedia", this::adminPresignMedia),
                Map.entry("mallAdminConfirmMedia", this::adminConfirmMedia),
                Map.entry("mallGetMyShipmentTracks", this::getMyShipmentTracks),
                Map.entry("mallAdminGetShipmentTracks", this::adminGetShipmentTracks),
                // Slice S2 reviews, guarantees, financial overview & streaming CSV export
                Map.entry("mallCreateOrderReview", this::createOrderReview),
                Map.entry("mallListMyReviews", this::listMyReviews),
                Map.entry("mallListStoreSpuReviews", this::listStoreSpuReviews),
                Map.entry("mallAdminListReviews", this::adminListReviews),
                Map.entry("mallAdminReplyReview", this::adminReplyReview),
                Map.entry("mallAdminUpdateReviewStatus", this::adminUpdateReviewStatus),
                Map.entry("mallListStoreGuarantees", this::listStoreGuarantees),
                Map.entry("mallAdminListGuarantees", this::adminListGuarantees),
                Map.entry("mallAdminCreateGuarantee", this::adminCreateGuarantee),
                Map.entry("mallAdminUpdateGuarantee", this::adminUpdateGuarantee),
                Map.entry("mallAdminBindSpuGuarantees", this::adminBindSpuGuarantees),
                Map.entry("mallAdminGetFinancialOverview", this::adminGetFinancialOverview),
                Map.entry("mallAdminListProductSales", this::adminListProductSales),
                Map.entry("mallAdminExportOrdersCsv", this::adminExportOrdersCsv),
                // Slice S3 seckill, two-level distribution, light ops slots & platform agreements
                Map.entry("mallListStoreSeckillActivities", this::listStoreSeckillActivities),
                Map.entry("mallGetStoreSeckillActivity", this::getStoreSeckillActivity),
                Map.entry("mallPlaceSeckillOrder", this::placeSeckillOrder),
                Map.entry("mallBindDistributorReferrer", this::bindDistributorReferrer),
                Map.entry("mallGetMyDistributionProfile", this::getMyDistributionProfile),
                Map.entry("mallListMyDistributionOrders", this::listMyDistributionOrders),
                Map.entry("mallListStoreOpsSlots", this::listStoreOpsSlots),
                Map.entry("mallListStoreAgreements", this::listStoreAgreements),
                Map.entry("mallGetStoreAgreement", this::getStoreAgreement),
                Map.entry("mallAdminListSeckillActivities", this::adminListSeckillActivities),
                Map.entry("mallAdminCreateSeckillActivity", this::adminCreateSeckillActivity),
                Map.entry("mallAdminUpdateSeckillActivity", this::adminUpdateSeckillActivity),
                Map.entry("mallAdminUpsertSeckillItem", this::adminUpsertSeckillItem),
                Map.entry("mallAdminGetDistributionConfig", this::adminGetDistributionConfig),
                Map.entry("mallAdminUpdateDistributionConfig", this::adminUpdateDistributionConfig),
                Map.entry("mallAdminListDistributors", this::adminListDistributors),
                Map.entry("mallAdminListDistributionOrders", this::adminListDistributionOrders),
                Map.entry("mallAdminListOpsSlots", this::adminListOpsSlots),
                Map.entry("mallAdminCreateOpsSlot", this::adminCreateOpsSlot),
                Map.entry("mallAdminUpdateOpsSlot", this::adminUpdateOpsSlot),
                Map.entry("mallAdminDeleteOpsSlot", this::adminDeleteOpsSlot),
                Map.entry("mallAdminListAgreements", this::adminListAgreements),
                Map.entry("mallAdminUpsertAgreement", this::adminUpsertAgreement));
        return operations.entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> ctx -> Future.succeededFuture(ctx)
                        .compose(req -> entry.getValue().apply(req).map(val -> (Object) val))
                        .recover(MallHttpHandlers::mapFailure)));
    }

    private Future<JsonObject> register(RoutingContext ctx) {
        JsonObject body = body(ctx);
        MallChannel channel = parseEnum(body.getString("channel"), MallChannel.class, "channel", MallChannel.H5);
        MallScope scope = MallScope.customer(resolveTenant(ctx, null), channel);
        return memberService.register(scope, new RegisterMemberCommand(
                body.getString("mobile"),
                body.getString("password"),
                body.getString("nickname"),
                channel)).map(MallJson::member);
    }

    private Future<JsonObject> login(RoutingContext ctx) {
        JsonObject body = body(ctx);
        MallChannel channel = parseEnum(body.getString("channel"), MallChannel.class, "channel", MallChannel.H5);
        MallScope scope = MallScope.customer(resolveTenant(ctx, null), channel);
        return memberService.authenticate(scope, new LoginMemberCommand(
                body.getString("mobile"),
                body.getString("password"),
                channel)).compose(member -> authenticator.issueSession(member, channel)
                .map(issued -> new JsonObject()
                        .put("tokenType", "Bearer")
                        .put("accessToken", issued.accessToken())
                        .put("expiresIn", issued.expiresInSeconds())
                        .put("member", MallJson.member(member))));
    }

    private Future<JsonObject> logout(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        return authenticator.revokeSession(principal.sessionId())
                .map(ignored -> new JsonObject().put("loggedOut", true));
    }

    private Future<JsonObject> currentMember(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        return memberService.getById(memberScope(principal), principal.id()).map(MallJson::member);
    }

    private Future<JsonObject> listMembers(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        MemberStatus status = parseEnum((String) params.get("status"), MemberStatus.class, "status", null);
        String mobile = (String) params.get("mobile");
        return memberService.listMembers(adminScope(principal), new ListMembersQuery(status, mobile, page, pageSize))
                .map(MallJson::memberPage);
    }

    private Future<JsonObject> updateMemberStatus(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long memberId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        MemberStatus targetStatus = requireEnum(body.getString("status"), MemberStatus.class, "status");
        return memberService.updateStatus(adminScope(principal), memberId, targetStatus).compose(updated -> {
            if (targetStatus == MemberStatus.FROZEN || targetStatus == MemberStatus.DISABLED) {
                return authenticator.revokeAllForMember(updated.id(), updated.tokenVersion())
                        .map(ignored -> MallJson.member(updated));
            }
            return Future.succeededFuture(MallJson.member(updated));
        });
    }

    private Future<JsonObject> listStoreCategories(RoutingContext ctx) {
        return categoryService.listActiveTree(storefrontScope(ctx)).map(MallJson::categoryTree);
    }

    private Future<JsonObject> listStoreSpus(RoutingContext ctx) {
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long categoryId = parseOptionalId((String) params.get("categoryId"), "categoryId");
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        String keyword = (String) params.get("keyword");
        SpuSortOrder sortOrder = parseEnum((String) params.get("sort"), SpuSortOrder.class, "sort", SpuSortOrder.NEWEST);
        return productService.listStoreSpus(storefrontScope(ctx),
                        new ListStoreSpusQuery(categoryId, merchantId, keyword, sortOrder, page, pageSize))
                .map(MallJson::spuPage);
    }

    private Future<JsonObject> getStoreShop(RoutingContext ctx) {
        long merchantId = parsePositiveId(ctx.pathParam("merchantId"));
        return productService.getStoreShop(storefrontScope(ctx), merchantId).map(MallJson::storeShop);
    }

    private Future<JsonObject> listStoreShopSpus(RoutingContext ctx) {
        long merchantId = parsePositiveId(ctx.pathParam("merchantId"));
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long categoryId = parseOptionalId((String) params.get("categoryId"), "categoryId");
        String keyword = (String) params.get("keyword");
        SpuSortOrder sortOrder = parseEnum((String) params.get("sort"), SpuSortOrder.class, "sort", SpuSortOrder.NEWEST);
        return productService.listStoreSpus(storefrontScope(ctx),
                        new ListStoreSpusQuery(categoryId, merchantId, keyword, sortOrder, page, pageSize))
                .map(MallJson::spuPage);
    }

    private Future<JsonObject> getStoreSpuDetail(RoutingContext ctx) {
        long spuId = parsePositiveId(ctx.pathParam("id"));
        return productService.getStoreSpuDetail(storefrontScope(ctx), spuId).map(MallJson::storeSpuDetail);
    }

    private Future<JsonObject> adminListCategories(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        return categoryService.listAdmin(adminScope(principal)).map(MallJson::categoryList);
    }

    private Future<JsonObject> adminCreateCategory(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        long parentId = parseNonNegativeId(body.getString("parentId"), "parentId");
        int sortOrder = body.getInteger("sortOrder", 0);
        return categoryService.create(adminScope(principal), new CreateCategoryCommand(
                parentId,
                body.getString("categoryCode"),
                body.getString("name"),
                sortOrder)).map(MallJson::category);
    }

    private Future<JsonObject> adminUpdateCategory(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long categoryId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        CategoryStatus status = requireEnum(body.getString("status"), CategoryStatus.class, "status");
        long version = body.getLong("version");
        int sortOrder = body.getInteger("sortOrder", 0);
        return categoryService.update(adminScope(principal), new UpdateCategoryCommand(
                categoryId,
                body.getString("name"),
                sortOrder,
                status,
                version)).map(MallJson::category);
    }

    private Future<JsonObject> adminListSpus(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        SaleStatus saleStatus = parseEnum((String) params.get("saleStatus"), SaleStatus.class, "saleStatus", null);
        AuditStatus auditStatus = parseEnum((String) params.get("auditStatus"), AuditStatus.class, "auditStatus", null);
        Long categoryId = parseOptionalId((String) params.get("categoryId"), "categoryId");
        String keyword = (String) params.get("keyword");
        return productService.listAdminSpus(adminScope(principal), new ListAdminSpusQuery(
                merchantId, saleStatus, auditStatus, categoryId, keyword, page, pageSize)).map(MallJson::spuPage);
    }

    private Future<JsonObject> adminCreateSpu(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        Long merchantId = parseOptionalId(body.getString("merchantId"), "merchantId");
        long categoryId = parsePositiveId(body.getString("categoryId"));
        ItemType itemType = parseEnum(body.getString("itemType"), ItemType.class, "itemType", ItemType.PHYSICAL);
        Long shippingTemplateId = parseOptionalId(body.getString("shippingTemplateId"), "shippingTemplateId");
        JsonObject attrsObj = body.getJsonObject("attributes");
        Map<String, Object> attributes = attrsObj == null ? null : attrsObj.getMap();
        JsonArray skusArray = body.getJsonArray("skus");
        List<CreateSkuSpec> skus = new ArrayList<>(skusArray == null ? 0 : skusArray.size());
        if (skusArray != null) {
            for (int i = 0; i < skusArray.size(); i++) {
                skus.add(parseSkuSpec(skusArray.getJsonObject(i)));
            }
        }
        return productService.createSpu(adminScope(principal), new CreateSpuCommand(
                merchantId,
                body.getString("spuCode"),
                categoryId,
                body.getString("title"),
                body.getString("subtitle"),
                body.getString("mainImageUrl"),
                itemType,
                shippingTemplateId,
                attributes,
                skus,
                parseOptionalIdList(body, "guaranteeIds"))).map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminGetSpu(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        return productService.getAdminSpu(adminScope(principal), spuId).map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminUpdateSpu(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        long categoryId = parsePositiveId(body.getString("categoryId"));
        ItemType itemType = requireEnum(body.getString("itemType"), ItemType.class, "itemType");
        Long shippingTemplateId = parseOptionalId(body.getString("shippingTemplateId"), "shippingTemplateId");
        JsonObject attrsObj = body.getJsonObject("attributes");
        Map<String, Object> attributes = attrsObj == null ? null : attrsObj.getMap();
        long version = body.getLong("version");
        return productService.updateSpu(adminScope(principal), new UpdateSpuCommand(
                spuId,
                categoryId,
                body.getString("title"),
                body.getString("subtitle"),
                body.getString("mainImageUrl"),
                itemType,
                shippingTemplateId,
                attributes,
                version,
                parseOptionalIdList(body, "guaranteeIds"))).map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminAddSku(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        CreateSkuSpec spec = parseSkuSpec(body(ctx));
        return productService.addSku(adminScope(principal), new AddSkuCommand(spuId, spec))
                .map(MallJson::adminSku);
    }

    private Future<JsonObject> adminPublishSpu(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        return productService.publishSpu(adminScope(principal), spuId).map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminAuditSpu(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        AuditDecision decision = requireEnum(body.getString("decision"), AuditDecision.class, "decision");
        boolean autoOnSale = body.getBoolean("autoOnSale", true);
        return productService.auditSpu(adminScope(principal), new AuditSpuCommand(
                spuId,
                decision,
                body.getString("auditRemark"),
                autoOnSale)).map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminChangeSpuSaleStatus(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        SaleStatus saleStatus = requireEnum(body.getString("saleStatus"), SaleStatus.class, "saleStatus");
        return productService.changeSaleStatus(adminScope(principal), spuId, saleStatus)
                .map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminGetInventory(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long skuId = parsePositiveId(ctx.pathParam("skuId"));
        return inventoryService.getBySkuId(adminScope(principal), skuId).map(MallJson::inventory);
    }

    private Future<JsonObject> adminAdjustInventory(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long skuId = parsePositiveId(ctx.pathParam("skuId"));
        JsonObject body = body(ctx);
        long deltaQty = body.getLong("deltaQty");
        return inventoryService.adjustAvailable(adminScope(principal), new AdjustInventoryCommand(
                skuId,
                deltaQty,
                body.getString("idempotencyKey"),
                body.getString("bizNo"),
                body.getString("remark"))).map(MallJson::adjustInventoryResult);
    }

    private Future<JsonObject> adminListInventoryLogs(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long skuId = parsePositiveId(ctx.pathParam("skuId"));
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return inventoryService.listLogs(adminScope(principal), skuId, page, pageSize)
                .map(MallJson::inventoryLogPage);
    }

    // ---- Slice 1.3 handlers ----

    private Future<JsonObject> getCart(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        return cartService.getCart(memberScope(principal), principal.id()).map(MallJson::cartView);
    }

    private Future<JsonObject> upsertCartItem(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        JsonObject body = body(ctx);
        long skuId = parsePositiveIdFromField(body.getString("skuId"), "skuId");
        int quantity = body.getInteger("quantity");
        boolean selected = body.getBoolean("selected", true);
        return cartService.upsertItem(memberScope(principal), principal.id(),
                new UpsertCartItemCommand(skuId, quantity, selected)).map(MallJson::cartView);
    }

    private Future<JsonObject> removeCartItem(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        long skuId = parsePositiveId(ctx.pathParam("skuId"));
        return cartService.removeItem(memberScope(principal), principal.id(), skuId).map(MallJson::cartView);
    }

    private Future<JsonObject> adminCreateCouponTemplate(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        Long merchantId = parseOptionalNonNegativeId(body.getString("merchantId"), "merchantId");
        CouponDiscountType discountType = requireEnum(body.getString("discountType"),
                CouponDiscountType.class, "discountType");
        FundingParty fundingParty = requireEnum(body.getString("fundingParty"),
                FundingParty.class, "fundingParty");
        int platformShareBps = body.getInteger("platformShareBps");
        long thresholdCents = body.getLong("thresholdCents", 0L);
        long discountValue = body.getLong("discountValue");
        long maxDiscountCents = body.getLong("maxDiscountCents", 0L);
        int totalQuota = body.getInteger("totalQuota");
        int perMemberLimit = body.getInteger("perMemberLimit", 1);
        Instant validFrom = parseInstant(body.getString("validFrom"), "validFrom");
        Instant validTo = parseInstant(body.getString("validTo"), "validTo");
        return couponService.createTemplate(adminScope(principal), new CreateCouponTemplateCommand(
                merchantId,
                body.getString("templateCode"),
                body.getString("name"),
                discountType,
                fundingParty,
                platformShareBps,
                thresholdCents,
                discountValue,
                maxDiscountCents,
                totalQuota,
                perMemberLimit,
                validFrom,
                validTo)).map(MallJson::couponTemplate);
    }

    private Future<JsonObject> adminListCouponTemplates(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = parseOptionalNonNegativeId((String) params.get("merchantId"), "merchantId");
        CouponTemplateStatus status = parseEnum((String) params.get("status"),
                CouponTemplateStatus.class, "status", null);
        return couponService.listAdminTemplates(adminScope(principal),
                new ListCouponTemplatesQuery(merchantId, status, page, pageSize)).map(MallJson::couponTemplatePage);
    }

    private Future<JsonObject> listCouponTemplates(RoutingContext ctx) {
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = parseOptionalNonNegativeId((String) params.get("merchantId"), "merchantId");
        return couponService.listStoreTemplates(storefrontScope(ctx), merchantId, page, pageSize)
                .map(MallJson::couponTemplatePage);
    }

    private Future<JsonObject> claimCoupon(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        long templateId = parsePositiveId(ctx.pathParam("templateId"));
        return couponService.claimCoupon(memberScope(principal), principal.id(), templateId)
                .map(MallJson::userCoupon);
    }

    private Future<JsonObject> listMyCoupons(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        UserCouponStatus status = parseEnum((String) params.get("status"), UserCouponStatus.class, "status", null);
        return couponService.listMemberCoupons(memberScope(principal), principal.id(), status)
                .map(MallJson::userCouponList);
    }

    private Future<JsonObject> previewOrder(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        JsonObject body = body(ctx);
        List<OrderLineInput> items = parseOrderLines(body.getJsonArray("items"));
        boolean fromCart = body.getBoolean("fromCart", false);
        String couponNo = body.getString("couponNo");
        List<String> couponNos = parseOptionalStringList(body, "couponNos");
        long pointsToUse = body.getLong("pointsToUse", 0L);
        Long seckillActivityId = parseOptionalId(body.getString("seckillActivityId"), "seckillActivityId");
        Long addressId = parseOptionalId(body.getString("addressId"), "addressId");
        String receiverRegionCode = body.getString("receiverRegionCode");
        return orderService.previewOrder(memberScope(principal), principal.id(),
                new PreviewOrderCommand(items, fromCart, couponNo, couponNos, pointsToUse,
                        seckillActivityId, addressId, receiverRegionCode))
                .map(MallJson::orderPreview);
    }

    private Future<JsonObject> placeOrder(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        JsonObject body = body(ctx);
        List<OrderLineInput> items = parseOrderLines(body.getJsonArray("items"));
        boolean fromCart = body.getBoolean("fromCart", false);
        List<String> couponNos = parseOptionalStringList(body, "couponNos");
        long pointsToUse = body.getLong("pointsToUse", 0L);
        Long seckillActivityId = parseOptionalId(body.getString("seckillActivityId"), "seckillActivityId");
        Integer ttlSeconds = body.getInteger("ttlSeconds");
        Long addressId = parseOptionalId(body.getString("addressId"), "addressId");
        return orderService.placeOrder(memberScope(principal), principal.id(), new PlaceOrderCommand(
                body.getString("idempotencyKey"),
                items,
                fromCart,
                body.getString("couponNo"),
                couponNos,
                pointsToUse,
                seckillActivityId,
                body.getString("payChannel"),
                body.getString("tradeType"),
                body.getString("openId"),
                body.getString("returnUrl"),
                addressId,
                body.getString("receiverName"),
                body.getString("receiverMobile"),
                body.getString("receiverAddress"),
                body.getString("receiverProvince"),
                body.getString("receiverCity"),
                body.getString("receiverDistrict"),
                body.getString("buyerRemark"),
                ttlSeconds,
                body.getString("receiverRegionCode"))).map(MallJson::placeOrderResult);
    }

    private Future<JsonObject> listMyOrders(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        OrderStatus status = parseEnum((String) params.get("status"), OrderStatus.class, "status", null);
        return orderService.listMemberOrders(memberScope(principal), principal.id(),
                new ListOrdersQuery(status, null, (String) params.get("orderNo"),
                        (String) params.get("payOrderNo"), page, pageSize)).map(MallJson::orderPage);
    }

    private Future<JsonObject> getMyOrder(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return orderService.getMemberOrder(memberScope(principal), principal.id(), orderNo).map(MallJson::orderDetail);
    }

    private Future<JsonObject> cancelPayOrder(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String payOrderNo = ctx.pathParam("payOrderNo");
        return orderService.cancelPayOrder(memberScope(principal), principal.id(), payOrderNo).map(MallJson::payOrder);
    }

    private Future<JsonObject> confirmBalancePayment(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String payOrderNo = ctx.pathParam("payOrderNo");
        return orderService.confirmBalancePayment(memberScope(principal), principal.id(), payOrderNo)
                .map(MallJson::paymentCallbackResult);
    }

    private Future<JsonObject> completeOrder(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return orderService.completeOrder(memberScope(principal), principal.id(), orderNo).map(MallJson::orderDetail);
    }

    private Future<JsonObject> paymentCallback(RoutingContext ctx) {
        String channel = ctx.pathParam("channel");
        String rawBody = ctx.body().asString();
        String signature = ctx.request().getHeader(MockPaymentGateway.SIGNATURE_HEADER);
        var headers = new LinkedHashMap<String, String>();
        ctx.request().headers().forEach(e -> headers.put(e.getKey(), e.getValue()));
        return orderService.handlePaymentCallback(
                MallScope.system(resolveTenant(ctx, null)),
                channel,
                new RawPaymentCallback(rawBody == null ? "" : rawBody, signature, headers))
                .map(MallJson::paymentCallbackResult);
    }

    private Future<JsonObject> adminListOrders(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        OrderStatus status = parseEnum((String) params.get("status"), OrderStatus.class, "status", null);
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        return orderService.listAdminOrders(adminScope(principal),
                new ListOrdersQuery(status, merchantId, (String) params.get("orderNo"),
                        (String) params.get("payOrderNo"), page, pageSize)).map(MallJson::orderPage);
    }

    private Future<JsonObject> adminGetOrder(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return orderService.getAdminOrder(adminScope(principal), orderNo).map(MallJson::orderDetail);
    }

    // ---- Slice 1.4 handlers ----

    private Future<JsonObject> adminCreateShippingTemplate(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        Long merchantId = parseOptionalId(body.getString("merchantId"), "merchantId");
        ShippingChargeType chargeType = requireEnum(body.getString("chargeType"),
                ShippingChargeType.class, "chargeType");
        long freeThresholdCents = body.getLong("freeThresholdCents", 0L);
        List<ShippingTemplateRuleSpec> rules = parseShippingRules(body.getJsonArray("rules"));
        return shippingTemplateService.createTemplate(adminScope(principal), new CreateShippingTemplateCommand(
                merchantId,
                body.getString("templateCode"),
                body.getString("name"),
                chargeType,
                freeThresholdCents,
                rules)).map(MallJson::shippingTemplateDetail);
    }

    private Future<JsonObject> adminListShippingTemplates(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        ShippingTemplateStatus status = parseEnum((String) params.get("status"),
                ShippingTemplateStatus.class, "status", null);
        return shippingTemplateService.listAdminTemplates(adminScope(principal),
                new ListShippingTemplatesQuery(merchantId, status, page, pageSize))
                .map(MallJson::shippingTemplatePage);
    }

    private Future<JsonObject> adminUpdateShippingTemplate(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long templateId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        ShippingChargeType chargeType = requireEnum(body.getString("chargeType"),
                ShippingChargeType.class, "chargeType");
        long freeThresholdCents = body.getLong("freeThresholdCents", 0L);
        ShippingTemplateStatus status = requireEnum(body.getString("status"),
                ShippingTemplateStatus.class, "status");
        long version = body.getLong("version");
        List<ShippingTemplateRuleSpec> rules = parseShippingRules(body.getJsonArray("rules"));
        return shippingTemplateService.updateTemplate(adminScope(principal), new UpdateShippingTemplateCommand(
                templateId,
                body.getString("name"),
                chargeType,
                freeThresholdCents,
                status,
                version,
                rules)).map(MallJson::shippingTemplateDetail);
    }

    private Future<JsonObject> adminCreateShipment(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        JsonObject body = body(ctx);
        JsonArray itemsArray = body.getJsonArray("items");
        List<CreateShipmentItemInput> items = new ArrayList<>(itemsArray == null ? 0 : itemsArray.size());
        if (itemsArray != null) {
            for (int i = 0; i < itemsArray.size(); i++) {
                JsonObject obj = itemsArray.getJsonObject(i);
                long orderItemId = parsePositiveIdFromField(obj.getString("orderItemId"), "items.orderItemId");
                int quantity = obj.getInteger("quantity");
                items.add(new CreateShipmentItemInput(orderItemId, quantity));
            }
        }
        return shipmentService.createShipment(adminScope(principal), orderNo, new CreateShipmentCommand(
                body.getString("carrierCode"),
                body.getString("carrierName"),
                body.getString("trackingNo"),
                body.getString("remark"),
                items)).map(MallJson::shipmentDetail);
    }

    private Future<JsonObject> adminListOrderShipments(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return shipmentService.listAdminOrderShipments(adminScope(principal), orderNo)
                .map(MallJson::shipmentDetailList);
    }

    private Future<JsonObject> listMyOrderShipments(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return shipmentService.listMemberOrderShipments(memberScope(principal), principal.id(), orderNo)
                .map(MallJson::shipmentDetailList);
    }

    private Future<JsonObject> applyAfterSale(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        JsonObject body = body(ctx);
        AfterSaleType afterSaleType = requireEnum(body.getString("afterSaleType"),
                AfterSaleType.class, "afterSaleType");
        long refundShippingCents = body.getLong("refundShippingCents", 0L);
        Boolean restockOnRefund = body.getBoolean("restockOnRefund");
        JsonArray itemsArray = body.getJsonArray("items");
        List<ApplyAfterSaleItemInput> items = new ArrayList<>(itemsArray == null ? 0 : itemsArray.size());
        if (itemsArray != null) {
            for (int i = 0; i < itemsArray.size(); i++) {
                JsonObject obj = itemsArray.getJsonObject(i);
                long orderItemId = parsePositiveIdFromField(obj.getString("orderItemId"), "items.orderItemId");
                int quantity = obj.getInteger("quantity");
                items.add(new ApplyAfterSaleItemInput(orderItemId, quantity));
            }
        }
        return afterSaleService.apply(memberScope(principal), principal.id(), new ApplyAfterSaleCommand(
                body.getString("idempotencyKey"),
                body.getString("orderNo"),
                afterSaleType,
                body.getString("reasonCode"),
                body.getString("description"),
                refundShippingCents,
                restockOnRefund,
                items)).map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> listMyAfterSales(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        AfterSaleStatus status = parseEnum((String) params.get("status"), AfterSaleStatus.class, "status", null);
        return afterSaleService.listMemberAfterSales(memberScope(principal), principal.id(),
                new ListAfterSalesQuery(status, null, (String) params.get("orderNo"),
                        (String) params.get("afterSaleNo"), page, pageSize)).map(MallJson::afterSalePage);
    }

    private Future<JsonObject> getMyAfterSale(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        return afterSaleService.getMemberAfterSale(memberScope(principal), principal.id(), afterSaleNo)
                .map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> cancelAfterSale(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        return afterSaleService.cancel(memberScope(principal), principal.id(), afterSaleNo)
                .map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> submitReturnShipment(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = body(ctx);
        return afterSaleService.submitReturnShipment(memberScope(principal), principal.id(), afterSaleNo,
                new SubmitReturnShipmentCommand(
                        body.getString("returnCarrierCode"),
                        body.getString("returnTrackingNo"))).map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> escalateAfterSale(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = body(ctx);
        String reason = body == null ? null : body.getString("reason");
        return afterSaleService.escalate(memberScope(principal), principal.id(), afterSaleNo,
                new EscalateAfterSaleCommand(reason)).map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> adminListAfterSales(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        AfterSaleStatus status = parseEnum((String) params.get("status"), AfterSaleStatus.class, "status", null);
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        return afterSaleService.listAdminAfterSales(adminScope(principal),
                new ListAfterSalesQuery(status, merchantId, (String) params.get("orderNo"),
                        (String) params.get("afterSaleNo"), page, pageSize)).map(MallJson::afterSalePage);
    }

    private Future<JsonObject> adminGetAfterSale(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        return afterSaleService.getAdminAfterSale(adminScope(principal), afterSaleNo)
                .map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> adminMerchantReviewAfterSale(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = body(ctx);
        AfterSaleDecision decision = requireEnum(body.getString("decision"),
                AfterSaleDecision.class, "decision");
        return afterSaleService.merchantReview(adminScope(principal), afterSaleNo,
                new ReviewAfterSaleCommand(decision, body.getString("remark"))).map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> adminConfirmReturnReceipt(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = body(ctx);
        Boolean restockOnRefund = body == null ? null : body.getBoolean("restockOnRefund");
        String remark = body == null ? null : body.getString("remark");
        return afterSaleService.confirmReturnReceipt(adminScope(principal), afterSaleNo,
                new ConfirmReturnReceiptCommand(restockOnRefund, remark)).map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> adminArbitrateAfterSale(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = body(ctx);
        AfterSaleDecision decision = requireEnum(body.getString("decision"),
                AfterSaleDecision.class, "decision");
        return afterSaleService.arbitrate(adminScope(principal), afterSaleNo,
                new ArbitrateAfterSaleCommand(decision, body.getString("remark"))).map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> adminRetryAfterSaleRefund(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        return afterSaleService.retryRefund(adminScope(principal), afterSaleNo)
                .map(MallJson::afterSaleDetail);
    }

    private static List<ShippingTemplateRuleSpec> parseShippingRules(JsonArray array) {
        if (array == null || array.isEmpty()) {
            return List.of();
        }
        var list = new ArrayList<ShippingTemplateRuleSpec>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JsonObject obj = array.getJsonObject(i);
            list.add(new ShippingTemplateRuleSpec(
                    obj.getString("regionCode"),
                    obj.getLong("firstUnit", 1L),
                    obj.getLong("firstFeeCents", 0L),
                    obj.getLong("extraUnit", 1L),
                    obj.getLong("extraFeeCents", 0L)));
        }
        return list;
    }

    // ---- Parsing & scope helpers ----

    private static List<OrderLineInput> parseOrderLines(JsonArray array) {
        if (array == null || array.isEmpty()) {
            return List.of();
        }
        var list = new ArrayList<OrderLineInput>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JsonObject obj = array.getJsonObject(i);
            long skuId = parsePositiveIdFromField(obj.getString("skuId"), "items.skuId");
            int quantity = obj.getInteger("quantity");
            list.add(new OrderLineInput(skuId, quantity));
        }
        return list;
    }

    private static Instant parseInstant(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid(field, field + " is required");
        }
        try {
            return Instant.parse(raw.strip());
        } catch (RuntimeException bad) {
            throw ApiException.invalid(field, "Invalid UTC timestamp for " + field + ": " + raw);
        }
    }

    private Future<JsonObject> adminListOpsReconcileLogs(RoutingContext ctx) {
        requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return opsReconcileService.listLogs(page, pageSize).map(MallJson::reconcileLogPage);
    }

    private Future<JsonObject> adminTriggerOpsReconcile(RoutingContext ctx) {
        requireAdminPrincipal(ctx);
        return opsReconcileService.triggerManual().map(MallJson::reconcileLog);
    }

    private Future<JsonObject> listPaymentChannels(RoutingContext ctx) {
        return channelOpsService.listPublicChannels(resolveTenant(ctx, ctx.get("principal")))
                .map(MallJson::publicPaymentChannelList);
    }

    private Future<JsonObject> getPayOrder(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String payOrderNo = ctx.pathParam("payOrderNo");
        return orderService.getMemberPayOrder(memberScope(principal), principal.id(), payOrderNo)
                .map(MallJson::payOrderDetail);
    }

    private Future<JsonObject> adminListPaymentChannels(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        return channelOpsService.listAdminChannels(resolveTenant(ctx, principal))
                .map(MallJson::adminPaymentChannelList);
    }

    private Future<JsonObject> adminUpdatePaymentChannel(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String channelCode = ctx.pathParam("channelCode");
        JsonObject body = body(ctx);
        boolean enabled = body.getBoolean("enabled");
        String remark = body.getString("remark");
        return channelOpsService.updateChannelEnabled(
                resolveTenant(ctx, principal), channelCode, enabled, remark, principal.id())
                .map(MallJson::adminPaymentChannel);
    }

    private Future<JsonObject> adminListPaymentCallbacks(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String channelCode = (String) params.get("channelCode");
        String verifyStatus = (String) params.get("verifyStatus");
        String bizNo = (String) params.get("bizNo");
        return channelOpsService.listCallbackLogs(
                resolveTenant(ctx, principal), channelCode, verifyStatus, bizNo, page, pageSize)
                .map(MallJson::callbackLogPage);
    }

    private Future<JsonObject> adminTriggerPaymentCompensate(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        return compensatorService.triggerManual(adminScope(ctx, principal))
                .map(MallJson::compensateResult);
    }

    private Future<JsonObject> adminReconcileChannelBill(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        return channelOpsService.reconcileChannelBill(
                        adminScope(ctx, principal),
                        body.getString("channelCode"),
                        body.getString("billDate"),
                        body.getString("billType"))
                .map(MallJson::channelBillBatch);
    }

    private Future<JsonObject> adminListChannelBills(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String channelCode = (String) params.get("channelCode");
        return channelOpsService.listBillBatches(resolveTenant(ctx, principal), channelCode, page, pageSize)
                .map(MallJson::channelBillBatchPage);
    }

    private Future<JsonObject> adminListChannelBillItems(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String batchNo = ctx.pathParam("batchNo");
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String reconcileStatus = (String) params.get("reconcileStatus");
        return channelOpsService.listBillItems(
                resolveTenant(ctx, principal), batchNo, reconcileStatus, page, pageSize)
                .map(MallJson::channelBillItemPage);
    }

    private static CreateSkuSpec parseSkuSpec(JsonObject obj) {
        JsonObject specObj = obj.getJsonObject("spec");
        Map<String, Object> specMap = specObj == null ? Map.of() : specObj.getMap();
        return new CreateSkuSpec(
                obj.getString("skuCode"),
                obj.getString("skuName"),
                specMap,
                obj.getLong("salePriceCents"),
                obj.getLong("marketPriceCents", 0L),
                obj.getLong("costPriceCents", 0L),
                obj.getInteger("weightGrams", 0),
                obj.getString("warehouseCode"),
                obj.getLong("initialStock", 0L));
    }

    private static MallScope storefrontScope(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal instanceof MallPrincipal mallPrincipal) {
            return memberScope(mallPrincipal);
        }
        return MallScope.customer(resolveTenant(ctx, principal), MallChannel.H5);
    }

    private static MallScope memberScope(MallPrincipal principal) {
        MallChannel channel = parseEnum(principal.tenantScope().channel(), MallChannel.class, "channel",
                MallChannel.H5);
        return MallScope.customer(principal.mallTenantId(), channel, principal.id());
    }

    private static MallScope adminScope(AuthPrincipal principal) {
        return adminScope(null, principal);
    }

    private static MallScope adminScope(RoutingContext ctx, AuthPrincipal principal) {
        String tenantId = resolveTenant(ctx, principal);
        TenantScope ts = principal.tenantScope();
        if (ts != null && ts.merchantId() != null) {
            return MallScope.merchant(tenantId, ts.merchantId(),
                    MallChannel.MERCHANT_PORTAL, principal.id());
        }
        return MallScope.adminPlatform(tenantId, principal.id());
    }

    private static String resolveTenant(RoutingContext ctx, AuthPrincipal principal) {
        String explicit = ctx == null ? null : ctx.get("mallTenantId");
        String header = ctx == null ? null : ctx.request().getHeader("X-Tenant-Id");
        long scopeTenantId = (principal != null && principal.tenantScope() != null)
                ? principal.tenantScope().tenantId() : 0L;
        return MallScope.resolveTenantId(explicit, header, scopeTenantId);
    }

    private static MallPrincipal requireMallPrincipal(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal instanceof MallPrincipal mallPrincipal) {
            return mallPrincipal;
        }
        throw ApiException.unauthorized();
    }

    private static AuthPrincipal requireAdminPrincipal(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal == null || !"admin".equals(principal.realm())) {
            throw ApiException.unauthorized();
        }
        return principal;
    }

    private static <E extends Enum<E>> E parseEnum(String raw, Class<E> enumType, String field, E fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(enumType, raw);
        } catch (IllegalArgumentException invalid) {
            throw ApiException.invalid(field, "Unsupported " + field + ": " + raw);
        }
    }

    private static <E extends Enum<E>> E requireEnum(String raw, Class<E> enumType, String field) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid(field, field + " is required");
        }
        return parseEnum(raw, enumType, field, null);
    }

    private static long parsePositiveId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id <= 0) {
                throw ApiException.missing();
            }
            return id;
        } catch (NumberFormatException | NullPointerException bad) {
            throw ApiException.missing();
        }
    }

    private static long parsePositiveIdFromField(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid(field, field + " is required");
        }
        try {
            long id = Long.parseLong(raw);
            if (id <= 0) {
                throw ApiException.invalid(field, field + " must be positive");
            }
            return id;
        } catch (NumberFormatException bad) {
            throw ApiException.invalid(field, "Invalid " + field + ": " + raw);
        }
    }

    private static Long parseOptionalId(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            long id = Long.parseLong(raw);
            if (id <= 0) {
                throw ApiException.invalid(field, field + " must be positive");
            }
            return id;
        } catch (NumberFormatException bad) {
            throw ApiException.invalid(field, "Invalid " + field + ": " + raw);
        }
    }

    private static Long parseOptionalNonNegativeId(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            long id = Long.parseLong(raw);
            if (id < 0) {
                throw ApiException.invalid(field, field + " must be >= 0");
            }
            return id;
        } catch (NumberFormatException bad) {
            throw ApiException.invalid(field, "Invalid " + field + ": " + raw);
        }
    }

    private static long parseNonNegativeId(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        try {
            long id = Long.parseLong(raw);
            if (id < 0) {
                throw ApiException.invalid(field, field + " must be >= 0");
            }
            return id;
        } catch (NumberFormatException bad) {
            throw ApiException.invalid(field, "Invalid " + field + ": " + raw);
        }
    }

    private static JsonObject body(RoutingContext ctx) {
        return ctx.get("jsonBody");
    }

    private static Map<String, Object> parameters(RoutingContext ctx) {
        return ctx.get("parameters");
    }

    private static <T> Future<T> mapFailure(Throwable failure) {
        return Future.failedFuture(mapThrowable(failure));
    }

    public static Throwable mapThrowable(Throwable failure) {
        if (failure instanceof ApiException api) {
            return api;
        }
        if (failure instanceof MallException mall) {
            return switch (mall.code()) {
                case INVALID_ARGUMENT, REGION_INVALID, UNBALANCED_SETTLEMENT, PROMO_ALLOCATION_MISMATCH ->
                        ApiException.invalid(mall.field(), mall.getMessage());
                case MEDIA_SIZE_EXCEEDED ->
                        new ApiException(413, "MALL_" + mall.code().name(), mall.getMessage());
                case MEDIA_TYPE_UNSUPPORTED ->
                        new ApiException(415, "MALL_" + mall.code().name(), mall.getMessage());
                case INVALID_CREDENTIALS -> new ApiException(401, "MALL_INVALID_CREDENTIALS", mall.getMessage());
                case PAYMENT_SIGNATURE_INVALID ->
                        new ApiException(401, "MALL_PAYMENT_SIGNATURE_INVALID", mall.getMessage());
                case MEMBER_FROZEN -> new ApiException(403, "MALL_MEMBER_FROZEN", mall.getMessage());
                case MERCHANT_SCOPE_DENIED -> new ApiException(403, "MALL_MERCHANT_SCOPE_DENIED", mall.getMessage());
                case PRODUCT_PUBLISH_REJECTED ->
                        new ApiException(403, "MALL_PRODUCT_PUBLISH_REJECTED", mall.getMessage());
                case MEMBER_NOT_FOUND, MERCHANT_NOT_FOUND, CATEGORY_NOT_FOUND, SPU_NOT_FOUND,
                        SKU_NOT_FOUND, RESERVATION_NOT_FOUND, CART_ITEM_NOT_FOUND,
                        COUPON_TEMPLATE_NOT_FOUND, COUPON_NOT_FOUND, PAY_ORDER_NOT_FOUND,
                        ORDER_NOT_FOUND, PAYMENT_CHANNEL_NOT_FOUND,
                        SHIPPING_TEMPLATE_NOT_FOUND, SHIPMENT_NOT_FOUND, AFTER_SALE_NOT_FOUND,
                        ADDRESS_NOT_FOUND, MEDIA_NOT_FOUND, GUARANTEE_NOT_FOUND, REVIEW_NOT_FOUND,
                        SECKILL_ACTIVITY_NOT_FOUND, SECKILL_ITEM_NOT_FOUND,
                        OPS_SLOT_NOT_FOUND, AGREEMENT_NOT_FOUND ->
                        new ApiException(404, "MALL_" + mall.code().name(), mall.getMessage());
                case MEMBER_MOBILE_EXISTS, CATEGORY_CODE_EXISTS, SPU_CODE_EXISTS, SKU_CODE_EXISTS,
                        SKU_SPEC_DUPLICATE, SPU_EDIT_NOT_ALLOWED, PRODUCT_NOT_APPROVED, PRODUCT_NOT_AVAILABLE,
                        INSUFFICIENT_STOCK, RESERVATION_STATE_CONFLICT, INVENTORY_RESERVATION_CONFLICT,
                        RESERVATION_DUPLICATE, OPTIMISTIC_LOCK_CONFLICT, COUPON_QUOTA_EXCEEDED,
                        COUPON_CLAIM_LIMIT_EXCEEDED, COUPON_NOT_AVAILABLE, COUPON_THRESHOLD_NOT_MET,
                        COUPON_MERCHANT_MISMATCH, COUPON_STACK_CONFLICT, INSUFFICIENT_POINTS,
                        PAY_ORDER_ALREADY_CLOSED, PAYMENT_AMOUNT_MISMATCH,
                        PAYMENT_CHANNEL_DISABLED,
                        ORDER_STATE_CONFLICT, INSUFFICIENT_BALANCE,
                        SHIPPING_TEMPLATE_CODE_EXISTS, SHIPMENT_EXCEEDS_ORDER_QTY,
                        AFTER_SALE_EXCEEDS_REFUNDABLE, AFTER_SALE_STATE_CONFLICT,
                        AFTER_SALE_ARBITRATION_NOT_ALLOWED, ADDRESS_LIMIT_EXCEEDED,
                        GUARANTEE_CODE_EXISTS, REVIEW_ALREADY_EXISTS, REVIEW_NOT_ALLOWED,
                        SECKILL_NOT_ACTIVE, SECKILL_ONCE_LIMIT_EXCEEDED, SECKILL_USER_LIMIT_EXCEEDED,
                        SECKILL_OUT_OF_STOCK, SECKILL_PROMO_NOT_ALLOWED,
                        DISTRIBUTION_SELF_REFERRAL, DISTRIBUTION_CYCLE_DETECTED,
                        DISTRIBUTION_REFERRER_ALREADY_BOUND, CONFLICT ->
                        new ApiException(409, "MALL_" + mall.code().name(), mall.getMessage());
                case PAYMENT_REFUND_FAILED, MEDIA_STORAGE_ERROR, LOGISTICS_QUERY_FAILED ->
                        new ApiException(502, "MALL_" + mall.code().name(), mall.getMessage());
            };
        }
        return failure;
    }

    // ---- Slice S1-B Handlers ----

    private Future<JsonObject> getRegionTree(RoutingContext ctx) {
        return regionService.getRegionTree().map(MallJson::regionTree);
    }

    private Future<JsonObject> listExpressCarriers(RoutingContext ctx) {
        Map<String, Object> params = parameters(ctx);
        String keyword = (String) params.get("keyword");
        boolean showOnly = !Boolean.FALSE.equals(params.get("showOnly"));
        return expressCarrierService.listCarriers(keyword, showOnly).map(MallJson::expressCarriers);
    }

    private Future<JsonObject> listMyAddresses(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        return memberAddressService.listAddresses(memberScope(principal), principal.id())
                .map(MallJson::memberAddressList);
    }

    private Future<JsonObject> createMyAddress(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        JsonObject body = body(ctx);
        return memberAddressService.createAddress(memberScope(principal), principal.id(), parseAddressCommand(body))
                .map(MallJson::memberAddress);
    }

    private Future<JsonObject> updateMyAddress(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        long addressId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        return memberAddressService.updateAddress(memberScope(principal), principal.id(), addressId,
                parseAddressCommand(body)).map(MallJson::memberAddress);
    }

    private Future<JsonObject> deleteMyAddress(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        long addressId = parsePositiveId(ctx.pathParam("id"));
        return memberAddressService.deleteAddress(memberScope(principal), principal.id(), addressId)
                .map(MallJson::memberAddressList);
    }

    private Future<JsonObject> setDefaultMyAddress(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        long addressId = parsePositiveId(ctx.pathParam("id"));
        return memberAddressService.setDefaultAddress(memberScope(principal), principal.id(), addressId)
                .map(MallJson::memberAddress);
    }

    private static SaveMemberAddressCommand parseAddressCommand(JsonObject body) {
        return new SaveMemberAddressCommand(
                body.getString("receiverName"),
                body.getString("receiverMobile"),
                parsePositiveIdFromField(body.getString("provinceId"), "provinceId"),
                parsePositiveIdFromField(body.getString("cityId"), "cityId"),
                parsePositiveIdFromField(body.getString("districtId"), "districtId"),
                body.getString("detailAddress"),
                body.getString("postalCode"),
                Boolean.TRUE.equals(body.getBoolean("isDefault", false)));
    }

    private Future<JsonObject> listMyFavorites(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return favoriteService.listMyFavorites(memberScope(principal), principal.id(), page, pageSize)
                .map(MallJson::spuPage);
    }

    private Future<JsonObject> getFavoriteStatus(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("spuId"));
        return favoriteService.isFavorited(memberScope(principal), principal.id(), spuId)
                .map(fav -> MallJson.favoriteStatus(spuId, fav));
    }

    private Future<JsonObject> addFavorite(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("spuId"));
        return favoriteService.addFavorite(memberScope(principal), principal.id(), spuId)
                .map(fav -> MallJson.favoriteStatus(spuId, fav));
    }

    private Future<JsonObject> removeFavorite(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("spuId"));
        return favoriteService.removeFavorite(memberScope(principal), principal.id(), spuId)
                .map(fav -> MallJson.favoriteStatus(spuId, fav));
    }

    private Future<JsonObject> presignMemberMedia(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        JsonObject body = body(ctx);
        return mediaService.presignUpload(
                        memberScope(principal),
                        MediaOwnerType.MEMBER,
                        principal.id(),
                        body.getString("fileName"),
                        body.getString("contentType"),
                        body.getLong("sizeBytes"),
                        body.getString("bizFolder"))
                .map(MallJson::presignedUpload);
    }

    private Future<JsonObject> confirmMemberMedia(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        JsonObject body = body(ctx);
        return mediaService.confirmPresignedUpload(
                        memberScope(principal),
                        MediaOwnerType.MEMBER,
                        principal.id(),
                        body.getString("objectKey"),
                        body.getString("fileName"))
                .map(MallJson::mediaAsset);
    }

    private Future<JsonObject> adminPresignMedia(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        return mediaService.presignUpload(
                        adminScope(principal),
                        MediaOwnerType.ADMIN,
                        principal.id(),
                        body.getString("fileName"),
                        body.getString("contentType"),
                        body.getLong("sizeBytes"),
                        body.getString("bizFolder"))
                .map(MallJson::presignedUpload);
    }

    private Future<JsonObject> adminConfirmMedia(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        return mediaService.confirmPresignedUpload(
                        adminScope(principal),
                        MediaOwnerType.ADMIN,
                        principal.id(),
                        body.getString("objectKey"),
                        body.getString("fileName"))
                .map(MallJson::mediaAsset);
    }

    private Future<JsonObject> getMyShipmentTracks(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        String shipmentNo = ctx.pathParam("shipmentNo");
        Map<String, Object> params = parameters(ctx);
        boolean refresh = Boolean.TRUE.equals(params.get("refresh"));
        return logisticsService.getMemberShipmentTracks(
                        memberScope(principal), principal.id(), orderNo, shipmentNo, refresh)
                .map(MallJson::logisticsTracks);
    }

    private Future<JsonObject> adminGetShipmentTracks(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        String shipmentNo = ctx.pathParam("shipmentNo");
        Map<String, Object> params = parameters(ctx);
        boolean refresh = Boolean.TRUE.equals(params.get("refresh"));
        return logisticsService.getAdminShipmentTracks(adminScope(principal), orderNo, shipmentNo, refresh)
                .map(MallJson::logisticsTracks);
    }

    // ---- Slice S2 Handlers ----

    private Future<JsonObject> createOrderReview(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        JsonObject body = body(ctx);
        long orderItemId = parsePositiveIdFromField(body.getString("orderItemId"), "orderItemId");
        int rating = body.getInteger("rating");
        JsonArray imagesArr = body.getJsonArray("images");
        List<String> images = new ArrayList<>(imagesArr == null ? 0 : imagesArr.size());
        if (imagesArr != null) {
            for (int i = 0; i < imagesArr.size(); i++) {
                images.add(imagesArr.getString(i));
            }
        }
        boolean anonymous = Boolean.TRUE.equals(body.getBoolean("isAnonymous"));
        return productReviewService.createOrderReview(memberScope(principal), principal.id(),
                        new CreateReviewCommand(orderNo, orderItemId, rating,
                                body.getString("content"), images, anonymous))
                .map(MallCoreJson::productReview);
    }

    private Future<JsonObject> listMyReviews(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        String orderNo = (String) params.get("orderNo");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return productReviewService.listMemberReviews(memberScope(principal), principal.id(), orderNo, page, pageSize)
                .map(MallCoreJson::productReviewPage);
    }

    private Future<JsonObject> listStoreSpuReviews(RoutingContext ctx) {
        long spuId = parsePositiveId(ctx.pathParam("id"));
        Map<String, Object> params = parameters(ctx);
        Integer rating = params.get("rating") == null ? null : ((Number) params.get("rating")).intValue();
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return productReviewService.listStoreSpuReviews(storefrontScope(ctx), spuId, rating, page, pageSize)
                .map(MallCoreJson::storeReviewPage);
    }

    private Future<JsonObject> adminListReviews(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        Long spuId = parseOptionalId((String) params.get("spuId"), "spuId");
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        ReviewStatus status = parseEnum((String) params.get("status"), ReviewStatus.class, "status", null);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return productReviewService.listAdminReviews(adminScope(principal), spuId, merchantId, status, page, pageSize)
                .map(MallCoreJson::productReviewPage);
    }

    private Future<JsonObject> adminReplyReview(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String reviewNo = ctx.pathParam("reviewNo");
        String reply = body(ctx).getString("reply");
        return productReviewService.replyReview(adminScope(principal), reviewNo, reply)
                .map(MallCoreJson::productReview);
    }

    private Future<JsonObject> adminUpdateReviewStatus(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String reviewNo = ctx.pathParam("reviewNo");
        ReviewStatus status = requireEnum(body(ctx).getString("status"), ReviewStatus.class, "status");
        return productReviewService.updateReviewStatus(adminScope(principal), reviewNo, status)
                .map(MallCoreJson::productReview);
    }

    private Future<JsonObject> listStoreGuarantees(RoutingContext ctx) {
        return guaranteeCatalogService.listStoreGuarantees(storefrontScope(ctx))
                .map(MallCoreJson::guaranteeListResponse);
    }

    private Future<JsonObject> adminListGuarantees(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        GuaranteeServiceStatus status = parseEnum(
                (String) params.get("status"), GuaranteeServiceStatus.class, "status", null);
        return guaranteeCatalogService.listAdminGuarantees(adminScope(principal), status)
                .map(MallCoreJson::guaranteeListResponse);
    }

    private Future<JsonObject> adminCreateGuarantee(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        int sortOrder = body.getInteger("sortOrder", 0);
        return guaranteeCatalogService.createGuarantee(adminScope(principal), new CreateGuaranteeCommand(
                        body.getString("serviceCode"),
                        body.getString("name"),
                        body.getString("description"),
                        body.getString("icon"),
                        sortOrder))
                .map(MallCoreJson::guaranteeService);
    }

    private Future<JsonObject> adminUpdateGuarantee(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long id = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        GuaranteeServiceStatus status = requireEnum(body.getString("status"), GuaranteeServiceStatus.class, "status");
        int sortOrder = body.getInteger("sortOrder", 0);
        long version = body.getLong("version");
        return guaranteeCatalogService.updateGuarantee(adminScope(principal), new UpdateGuaranteeCommand(
                        id,
                        body.getString("name"),
                        body.getString("description"),
                        body.getString("icon"),
                        sortOrder,
                        status,
                        version))
                .map(MallCoreJson::guaranteeService);
    }

    private Future<JsonObject> adminBindSpuGuarantees(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        List<Long> guaranteeIds = parseRequiredIdList(body(ctx), "guaranteeIds");
        return guaranteeCatalogService.bindSpuGuarantees(adminScope(principal), spuId, guaranteeIds)
                .map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminGetFinancialOverview(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        Instant from = parseOptionalInstant((String) params.get("from"), "from");
        Instant to = parseOptionalInstant((String) params.get("to"), "to");
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        return analyticsService.getFinancialOverview(adminScope(principal), from, to, merchantId)
                .map(MallCoreJson::financialOverview);
    }

    private Future<JsonObject> adminListProductSales(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        Instant from = parseOptionalInstant((String) params.get("from"), "from");
        Instant to = parseOptionalInstant((String) params.get("to"), "to");
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        int limit = ((Number) params.getOrDefault("limit", 10)).intValue();
        return analyticsService.listProductSalesRank(adminScope(principal), from, to, merchantId, limit)
                .map(MallCoreJson::productSalesRankResponse);
    }

    private Future<Void> adminExportOrdersCsv(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        OrderStatus status = parseEnum((String) params.get("status"), OrderStatus.class, "status", null);
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        Instant from = parseOptionalInstant((String) params.get("from"), "from");
        Instant to = parseOptionalInstant((String) params.get("to"), "to");
        boolean bom = !Boolean.FALSE.equals(params.get("bom"));
        return analyticsService.exportOrderItemsCsv(
                adminScope(principal), status, merchantId, from, to, bom, ctx.response());
    }

    private static Instant parseOptionalInstant(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(raw.strip());
        } catch (RuntimeException bad) {
            throw ApiException.invalid(field, "Invalid UTC timestamp for " + field + ": " + raw);
        }
    }

    private static List<Long> parseOptionalIdList(JsonObject body, String field) {
        if (body == null || !body.containsKey(field) || body.getValue(field) == null) {
            return null;
        }
        return parseRequiredIdList(body, field);
    }

    private static List<Long> parseRequiredIdList(JsonObject body, String field) {
        JsonArray arr = body.getJsonArray(field);
        if (arr == null) {
            throw ApiException.invalid(field, field + " is required");
        }
        var ids = new ArrayList<Long>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            ids.add(parsePositiveIdFromField(arr.getString(i), field));
        }
        return ids;
    }

    private static List<String> parseOptionalStringList(JsonObject body, String field) {
        if (body == null || !body.containsKey(field) || body.getValue(field) == null) {
            return List.of();
        }
        JsonArray arr = body.getJsonArray(field);
        var list = new ArrayList<String>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            String val = arr.getString(i);
            if (val != null && !val.isBlank()) {
                list.add(val.strip());
            }
        }
        return list;
    }

    // ---- Slice S3 Handlers ----

    private Future<JsonObject> listStoreSeckillActivities(RoutingContext ctx) {
        return seckillService.listStoreActivities(storefrontScope(ctx))
                .map(MallCoreJson::seckillActivityList);
    }

    private Future<JsonObject> getStoreSeckillActivity(RoutingContext ctx) {
        long activityId = parsePositiveId(ctx.pathParam("activityId"));
        return seckillService.getStoreActivity(storefrontScope(ctx), activityId)
                .map(MallCoreJson::seckillActivityDetail);
    }

    private Future<JsonObject> placeSeckillOrder(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        JsonObject body = body(ctx);
        long activityId = parsePositiveIdFromField(body.getString("activityId"), "activityId");
        long skuId = parsePositiveIdFromField(body.getString("skuId"), "skuId");
        int quantity = body.getInteger("quantity");
        Long addressId = parseOptionalId(body.getString("addressId"), "addressId");
        var baseCmd = new PlaceOrderCommand(
                body.getString("idempotencyKey"),
                List.of(),
                false,
                body.getString("couponNo"),
                parseOptionalStringList(body, "couponNos"),
                body.getLong("pointsToUse", 0L),
                activityId,
                body.getString("payChannel"),
                body.getString("tradeType"),
                body.getString("openId"),
                body.getString("returnUrl"),
                addressId,
                body.getString("receiverName"),
                body.getString("receiverMobile"),
                body.getString("receiverAddress"),
                body.getString("receiverProvince"),
                body.getString("receiverCity"),
                body.getString("receiverDistrict"),
                body.getString("buyerRemark"),
                body.getInteger("ttlSeconds"),
                body.getString("receiverRegionCode"));
        return seckillService.placeSeckillOrder(memberScope(principal), principal.id(),
                        activityId, skuId, quantity, baseCmd)
                .map(MallJson::placeOrderResult);
    }

    private Future<JsonObject> adminListSeckillActivities(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = parseOptionalNonNegativeId((String) params.get("merchantId"), "merchantId");
        SeckillActivityStatus status = parseEnum((String) params.get("status"),
                SeckillActivityStatus.class, "status", null);
        return seckillService.listAdminActivities(adminScope(ctx, principal), merchantId, status, page, pageSize)
                .map(MallCoreJson::seckillActivityPage);
    }

    private Future<JsonObject> adminCreateSeckillActivity(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        Long merchantId = parseOptionalNonNegativeId(body.getString("merchantId"), "merchantId");
        Instant startAt = parseInstant(body.getString("startAt"), "startAt");
        Instant endAt = parseInstant(body.getString("endAt"), "endAt");
        SeckillActivityStatus status = parseEnum(body.getString("status"),
                SeckillActivityStatus.class, "status", SeckillActivityStatus.ACTIVE);
        return seckillService.createActivity(adminScope(ctx, principal), merchantId,
                        body.getString("title"), startAt, endAt, status)
                .map(MallCoreJson::seckillActivityDetail);
    }

    private Future<JsonObject> adminUpdateSeckillActivity(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long activityId = parsePositiveId(ctx.pathParam("activityId"));
        JsonObject body = body(ctx);
        Instant startAt = parseOptionalInstant(body.getString("startAt"), "startAt");
        Instant endAt = parseOptionalInstant(body.getString("endAt"), "endAt");
        SeckillActivityStatus status = parseEnum(body.getString("status"),
                SeckillActivityStatus.class, "status", null);
        long version = body.getLong("version");
        return seckillService.updateActivity(adminScope(ctx, principal), activityId,
                        body.getString("title"), startAt, endAt, status, version)
                .map(MallCoreJson::seckillActivityDetail);
    }

    private Future<JsonObject> adminUpsertSeckillItem(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long activityId = parsePositiveId(ctx.pathParam("activityId"));
        JsonObject body = body(ctx);
        long skuId = parsePositiveIdFromField(body.getString("skuId"), "skuId");
        long seckillPriceCents = body.getLong("seckillPriceCents");
        int totalStock = body.getInteger("totalStock");
        int onceLimit = body.getInteger("onceLimit");
        int userTotalLimit = body.getInteger("userTotalLimit");
        int sortOrder = body.getInteger("sortOrder", 0);
        SeckillItemStatus status = parseEnum(body.getString("status"),
                SeckillItemStatus.class, "status", SeckillItemStatus.ACTIVE);
        return seckillService.upsertItem(adminScope(ctx, principal), activityId, skuId,
                        seckillPriceCents, totalStock, onceLimit, userTotalLimit, sortOrder, status)
                .map(MallCoreJson::seckillItem);
    }

    private Future<JsonObject> bindDistributorReferrer(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        JsonObject body = body(ctx);
        String inviteCode = body.getString("inviteCode");
        Long referrerMemberId = parseOptionalId(body.getString("referrerMemberId"), "referrerMemberId");
        return distributionService.bindReferrer(memberScope(principal), principal.id(), inviteCode, referrerMemberId)
                .map(MallCoreJson::distributorProfile);
    }

    private Future<JsonObject> getMyDistributionProfile(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        return distributionService.getOrCreateProfile(memberScope(principal), principal.id())
                .map(MallCoreJson::distributorProfile);
    }

    private Future<JsonObject> listMyDistributionOrders(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        String status = (String) params.get("status");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return distributionService.listMyOrders(memberScope(principal), principal.id(), status, page, pageSize)
                .map(MallCoreJson::distributionOrderPage);
    }

    private Future<JsonObject> adminGetDistributionConfig(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        return distributionService.getConfig(adminScope(ctx, principal))
                .map(MallCoreJson::distributionConfig);
    }

    private Future<JsonObject> adminUpdateDistributionConfig(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        boolean enabled = body.getBoolean("enabled");
        int level1Bps = body.getInteger("level1Bps");
        int level2Bps = body.getInteger("level2Bps");
        int freezeDays = body.getInteger("freezeDays");
        return distributionService.updateConfig(
                        adminScope(ctx, principal), enabled, level1Bps, level2Bps, freezeDays)
                .map(MallCoreJson::distributionConfig);
    }

    private Future<JsonObject> adminListDistributors(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        Long memberId = parseOptionalId((String) params.get("memberId"), "memberId");
        String status = (String) params.get("status");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return distributionService.listAdminDistributors(
                        adminScope(ctx, principal), memberId, status, page, pageSize)
                .map(MallCoreJson::distributorPage);
    }

    private Future<JsonObject> adminListDistributionOrders(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        String orderNo = (String) params.get("orderNo");
        Long beneficiaryMemberId = parseOptionalId(
                (String) params.get("beneficiaryMemberId"), "beneficiaryMemberId");
        String status = (String) params.get("status");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return distributionService.listAdminOrders(
                        adminScope(ctx, principal), orderNo, beneficiaryMemberId, status, page, pageSize)
                .map(MallCoreJson::distributionOrderPage);
    }

    private Future<JsonObject> listStoreOpsSlots(RoutingContext ctx) {
        Map<String, Object> params = parameters(ctx);
        OpsSlotType slotType = parseEnum((String) params.get("slotType"), OpsSlotType.class, "slotType", null);
        return opsConfigService.listStoreSlots(storefrontScope(ctx), slotType)
                .map(MallCoreJson::opsSlotList);
    }

    private Future<JsonObject> listStoreAgreements(RoutingContext ctx) {
        return opsConfigService.listStoreAgreements(storefrontScope(ctx))
                .map(MallCoreJson::platformAgreementList);
    }

    private Future<JsonObject> getStoreAgreement(RoutingContext ctx) {
        String code = ctx.pathParam("agreementCode");
        return opsConfigService.getStoreAgreement(storefrontScope(ctx), code)
                .map(MallCoreJson::platformAgreement);
    }

    private Future<JsonObject> adminListOpsSlots(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        OpsSlotType slotType = parseEnum((String) params.get("slotType"), OpsSlotType.class, "slotType", null);
        String status = (String) params.get("status");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return opsConfigService.listAdminSlots(adminScope(ctx, principal), slotType, status, page, pageSize)
                .map(MallCoreJson::opsSlotPage);
    }

    private Future<JsonObject> adminCreateOpsSlot(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        OpsSlotType slotType = requireEnum(body.getString("slotType"), OpsSlotType.class, "slotType");
        Long spuId = parseOptionalId(body.getString("spuId"), "spuId");
        int sortOrder = body.getInteger("sortOrder", 0);
        Instant startAt = parseOptionalInstant(body.getString("startAt"), "startAt");
        Instant endAt = parseOptionalInstant(body.getString("endAt"), "endAt");
        return opsConfigService.createSlot(
                        adminScope(ctx, principal), slotType, body.getString("title"),
                        body.getString("subtitle"), body.getString("imageUrl"),
                        body.getString("linkUrl"), spuId, sortOrder, body.getString("status"),
                        startAt, endAt)
                .map(MallCoreJson::opsSlot);
    }

    private Future<JsonObject> adminUpdateOpsSlot(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long id = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        OpsSlotType slotType = requireEnum(body.getString("slotType"), OpsSlotType.class, "slotType");
        Long spuId = parseOptionalId(body.getString("spuId"), "spuId");
        int sortOrder = body.getInteger("sortOrder", 0);
        Instant startAt = parseOptionalInstant(body.getString("startAt"), "startAt");
        Instant endAt = parseOptionalInstant(body.getString("endAt"), "endAt");
        long version = body.getLong("version", 0L);
        return opsConfigService.updateSlot(
                        adminScope(ctx, principal), id, slotType, body.getString("title"),
                        body.getString("subtitle"), body.getString("imageUrl"),
                        body.getString("linkUrl"), spuId, sortOrder, body.getString("status"),
                        startAt, endAt, version)
                .map(MallCoreJson::opsSlot);
    }

    private Future<JsonObject> adminDeleteOpsSlot(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long id = parsePositiveId(ctx.pathParam("id"));
        return opsConfigService.deleteSlot(adminScope(ctx, principal), id)
                .map(deleted -> new JsonObject().put("deleted", deleted));
    }

    private Future<JsonObject> adminListAgreements(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        return opsConfigService.listAdminAgreements(adminScope(ctx, principal))
                .map(MallCoreJson::platformAgreementList);
    }

    private Future<JsonObject> adminUpsertAgreement(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String code = ctx.pathParam("agreementCode");
        JsonObject body = body(ctx);
        return opsConfigService.upsertAgreement(
                        adminScope(ctx, principal), code,
                        body.getString("title"), body.getString("content"),
                        body.getString("versionNo"), body.getString("status"))
                .map(MallCoreJson::platformAgreement);
    }
}
