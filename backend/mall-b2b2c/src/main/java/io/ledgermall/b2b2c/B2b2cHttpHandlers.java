package io.ledgermall.b2b2c;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.b2b2c.MerchantPayoutAccount.ChannelType;
import io.ledgermall.b2b2c.MerchantOnboardingService.SubmitApplicationCommand;
import io.ledgermall.core.command.AddSkuCommand;
import io.ledgermall.core.command.AdjustInventoryCommand;
import io.ledgermall.core.command.ConfirmReturnReceiptCommand;
import io.ledgermall.core.command.CreateCouponTemplateCommand;
import io.ledgermall.core.command.CreateShipmentCommand;
import io.ledgermall.core.command.CreateShipmentItemInput;
import io.ledgermall.core.command.CreateShippingTemplateCommand;
import io.ledgermall.core.command.CreateSkuSpec;
import io.ledgermall.core.command.CreateSpuCommand;
import io.ledgermall.core.command.ListAdminSpusQuery;
import io.ledgermall.core.command.ListAfterSalesQuery;
import io.ledgermall.core.command.ListCouponTemplatesQuery;
import io.ledgermall.core.command.ListOrdersQuery;
import io.ledgermall.core.command.ListShippingTemplatesQuery;
import io.ledgermall.core.command.ReviewAfterSaleCommand;
import io.ledgermall.core.command.ShippingTemplateRuleSpec;
import io.ledgermall.core.command.UpdateShippingTemplateCommand;
import io.ledgermall.core.command.UpdateSpuCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AfterSaleDecision;
import io.ledgermall.core.model.AfterSaleStatus;
import io.ledgermall.core.model.AuditStatus;
import io.ledgermall.core.model.CouponDiscountType;
import io.ledgermall.core.model.CouponTemplateStatus;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MediaOwnerType;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.ReviewStatus;
import io.ledgermall.core.model.SaleStatus;
import io.ledgermall.core.model.SeckillActivityStatus;
import io.ledgermall.core.model.SeckillItemStatus;
import io.ledgermall.core.model.ShippingChargeType;
import io.ledgermall.core.model.ShippingTemplateStatus;
import io.ledgermall.core.model.SpuSortOrder;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.CouponService;
import io.ledgermall.core.service.GuaranteeCatalogService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.LogisticsService;
import io.ledgermall.core.service.MallAnalyticsService;
import io.ledgermall.core.service.MallCoreJson;
import io.ledgermall.core.service.MediaService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.ProductReviewService;
import io.ledgermall.core.service.ProductService;
import io.ledgermall.core.service.SeckillService;
import io.ledgermall.core.service.ShipmentService;
import io.ledgermall.core.service.ShippingTemplateService;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.GovernancePolicy.MerchantOperationType;
import io.ledgermall.core.spi.PromoAllocationStrategy.FundingParty;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

final class B2b2cHttpHandlers {
    private static final Set<MerchantRole> ALL_ROLES =
            EnumSet.of(MerchantRole.OWNER, MerchantRole.OPERATOR, MerchantRole.FINANCE);
    private static final Set<MerchantRole> OPS_ROLES =
            EnumSet.of(MerchantRole.OWNER, MerchantRole.OPERATOR);
    private static final Set<MerchantRole> FINANCE_ROLES =
            EnumSet.of(MerchantRole.OWNER, MerchantRole.FINANCE);
    private static final Set<MerchantRole> OWNER_ONLY =
            EnumSet.of(MerchantRole.OWNER);

    private final MerchantOnboardingService onboardingService;
    private final MerchantPortalAuthService portalAuthService;
    private final MerchantSettlementService settlementService;
    private final MerchantWithdrawalService withdrawalService;
    private final MerchantPayoutAccountService payoutAccountService;
    private final MerchantCategoryCommissionService categoryCommissionService;
    private final B2b2cSettlementBatchService settlementBatchService;
    private final B2b2cMerchantDebtService merchantDebtService;
    private final MerchantDepositService depositService;
    private final MerchantShopCategoryService shopCategoryService;
    private final GovernancePolicy governancePolicy;
    private final ProductService productService;
    private final InventoryService inventoryService;
    private final ShippingTemplateService shippingTemplateService;
    private final CouponService couponService;
    private final OrderService orderService;
    private final ShipmentService shipmentService;
    private final AfterSaleService afterSaleService;
    private final LogisticsService logisticsService;
    private final MediaService mediaService;
    private final GuaranteeCatalogService guaranteeCatalogService;
    private final ProductReviewService productReviewService;
    private final MallAnalyticsService analyticsService;
    private final SeckillService seckillService;

    B2b2cHttpHandlers(MerchantOnboardingService onboardingService,
                      MerchantPortalAuthService portalAuthService,
                      MerchantSettlementService settlementService,
                      MerchantWithdrawalService withdrawalService,
                      MerchantPayoutAccountService payoutAccountService,
                      MerchantCategoryCommissionService categoryCommissionService,
                      B2b2cSettlementBatchService settlementBatchService,
                      B2b2cMerchantDebtService merchantDebtService,
                      MerchantDepositService depositService,
                      MerchantShopCategoryService shopCategoryService,
                      GovernancePolicy governancePolicy,
                      ProductService productService,
                      InventoryService inventoryService,
                      ShippingTemplateService shippingTemplateService,
                      CouponService couponService,
                      OrderService orderService,
                      ShipmentService shipmentService,
                      AfterSaleService afterSaleService,
                      LogisticsService logisticsService,
                      MediaService mediaService,
                      GuaranteeCatalogService guaranteeCatalogService,
                      ProductReviewService productReviewService,
                      MallAnalyticsService analyticsService,
                      SeckillService seckillService) {
        this.onboardingService = Objects.requireNonNull(onboardingService, "onboardingService");
        this.portalAuthService = Objects.requireNonNull(portalAuthService, "portalAuthService");
        this.settlementService = Objects.requireNonNull(settlementService, "settlementService");
        this.withdrawalService = Objects.requireNonNull(withdrawalService, "withdrawalService");
        this.payoutAccountService = Objects.requireNonNull(payoutAccountService, "payoutAccountService");
        this.categoryCommissionService = Objects.requireNonNull(categoryCommissionService, "categoryCommissionService");
        this.settlementBatchService = Objects.requireNonNull(settlementBatchService, "settlementBatchService");
        this.merchantDebtService = Objects.requireNonNull(merchantDebtService, "merchantDebtService");
        this.depositService = Objects.requireNonNull(depositService, "depositService");
        this.shopCategoryService = Objects.requireNonNull(shopCategoryService, "shopCategoryService");
        this.governancePolicy = Objects.requireNonNull(governancePolicy, "governancePolicy");
        this.productService = Objects.requireNonNull(productService, "productService");
        this.inventoryService = Objects.requireNonNull(inventoryService, "inventoryService");
        this.shippingTemplateService = Objects.requireNonNull(shippingTemplateService, "shippingTemplateService");
        this.couponService = Objects.requireNonNull(couponService, "couponService");
        this.orderService = Objects.requireNonNull(orderService, "orderService");
        this.shipmentService = Objects.requireNonNull(shipmentService, "shipmentService");
        this.afterSaleService = Objects.requireNonNull(afterSaleService, "afterSaleService");
        this.logisticsService = Objects.requireNonNull(logisticsService, "logisticsService");
        this.mediaService = Objects.requireNonNull(mediaService, "mediaService");
        this.guaranteeCatalogService = Objects.requireNonNull(guaranteeCatalogService, "guaranteeCatalogService");
        this.productReviewService = Objects.requireNonNull(productReviewService, "productReviewService");
        this.analyticsService = Objects.requireNonNull(analyticsService, "analyticsService");
        this.seckillService = Objects.requireNonNull(seckillService, "seckillService");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        Map<String, Function<RoutingContext, Future<?>>> operations = Map.ofEntries(
                // Onboarding & Admin merchant management (7)
                Map.entry("mallB2b2cSubmitOnboardingApplication", this::submitOnboardingApplication),
                Map.entry("mallAdminListMerchantApplications", this::adminListApplications),
                Map.entry("mallAdminReviewMerchantApplication", this::adminReviewApplication),
                Map.entry("mallAdminListMerchants", this::adminListMerchants),
                Map.entry("mallAdminGetMerchant", this::adminGetMerchant),
                Map.entry("mallAdminUpdateMerchantStatus", this::adminUpdateMerchantStatus),
                Map.entry("mallAdminUpdateMerchantCommission", this::adminUpdateMerchantCommission),
                // Merchant auth & sub-operators (5)
                Map.entry("mallMerchantLogin", this::merchantLogin),
                Map.entry("mallMerchantLogout", this::merchantLogout),
                Map.entry("mallMerchantMe", this::merchantMe),
                Map.entry("mallMerchantCreateOperator", this::merchantCreateOperator),
                Map.entry("mallMerchantUpdateOperatorStatus", this::merchantUpdateOperatorStatus),
                // Merchant portal thin adapters to mall-core (24)
                Map.entry("mallMerchantListSpus", this::merchantListSpus),
                Map.entry("mallMerchantCreateSpu", this::merchantCreateSpu),
                Map.entry("mallMerchantGetSpu", this::merchantGetSpu),
                Map.entry("mallMerchantUpdateSpu", this::merchantUpdateSpu),
                Map.entry("mallMerchantAddSku", this::merchantAddSku),
                Map.entry("mallMerchantPublishSpu", this::merchantPublishSpu),
                Map.entry("mallMerchantChangeSpuSaleStatus", this::merchantChangeSpuSaleStatus),
                Map.entry("mallMerchantGetInventory", this::merchantGetInventory),
                Map.entry("mallMerchantAdjustInventory", this::merchantAdjustInventory),
                Map.entry("mallMerchantListInventoryLogs", this::merchantListInventoryLogs),
                Map.entry("mallMerchantListShippingTemplates", this::merchantListShippingTemplates),
                Map.entry("mallMerchantCreateShippingTemplate", this::merchantCreateShippingTemplate),
                Map.entry("mallMerchantUpdateShippingTemplate", this::merchantUpdateShippingTemplate),
                Map.entry("mallMerchantListCouponTemplates", this::merchantListCouponTemplates),
                Map.entry("mallMerchantCreateCouponTemplate", this::merchantCreateCouponTemplate),
                Map.entry("mallMerchantListOrders", this::merchantListOrders),
                Map.entry("mallMerchantGetOrder", this::merchantGetOrder),
                Map.entry("mallMerchantListOrderShipments", this::merchantListOrderShipments),
                Map.entry("mallMerchantCreateShipment", this::merchantCreateShipment),
                Map.entry("mallMerchantGetShipmentTracks", this::merchantGetShipmentTracks),
                Map.entry("mallMerchantPresignMedia", this::merchantPresignMedia),
                Map.entry("mallMerchantConfirmMedia", this::merchantConfirmMedia),
                Map.entry("mallMerchantListAfterSales", this::merchantListAfterSales),
                Map.entry("mallMerchantGetAfterSale", this::merchantGetAfterSale),
                Map.entry("mallMerchantReviewAfterSale", this::merchantReviewAfterSale),
                Map.entry("mallMerchantConfirmReturnReceipt", this::merchantConfirmReturnReceipt),
                Map.entry("mallMerchantRetryAfterSaleRefund", this::merchantRetryAfterSaleRefund),
                // Settlements (4)
                Map.entry("mallAdminGenerateSettlement", this::adminGenerateSettlement),
                Map.entry("mallAdminListSettlements", this::adminListSettlements),
                Map.entry("mallMerchantListSettlements", this::merchantListSettlements),
                Map.entry("mallMerchantConfirmSettlement", this::merchantConfirmSettlement),
                // Payout accounts & withdrawals (12)
                Map.entry("mallMerchantListPayoutAccounts", this::merchantListPayoutAccounts),
                Map.entry("mallMerchantCreatePayoutAccount", this::merchantCreatePayoutAccount),
                Map.entry("mallMerchantUpdatePayoutAccount", this::merchantUpdatePayoutAccount),
                Map.entry("mallMerchantDisablePayoutAccount", this::merchantDisablePayoutAccount),
                Map.entry("mallMerchantSetDefaultPayoutAccount", this::merchantSetDefaultPayoutAccount),
                Map.entry("mallMerchantApplyWithdrawal", this::merchantApplyWithdrawal),
                Map.entry("mallMerchantListWithdrawals", this::merchantListWithdrawals),
                Map.entry("mallMerchantCancelWithdrawal", this::merchantCancelWithdrawal),
                Map.entry("mallAdminListWithdrawals", this::adminListWithdrawals),
                Map.entry("mallAdminApproveWithdrawalPayout", this::adminApproveWithdrawalPayout),
                Map.entry("mallAdminSyncWithdrawalPayout", this::adminSyncWithdrawalPayout),
                Map.entry("mallAdminRejectWithdrawal", this::adminRejectWithdrawal),
                // Phase 2B category commissions & batch settlement jobs (5)
                Map.entry("mallAdminListMerchantCategoryCommissions", this::adminListCategoryCommissions),
                Map.entry("mallAdminUpsertMerchantCategoryCommission", this::adminUpsertCategoryCommission),
                Map.entry("mallAdminDeleteMerchantCategoryCommission", this::adminDeleteCategoryCommission),
                Map.entry("mallAdminRunSettlementJob", this::adminRunSettlementJob),
                Map.entry("mallAdminListSettlementJobs", this::adminListSettlementJobs),
                // Merchant debt & offline repay (3)
                Map.entry("mallAdminGetMerchantDebt", this::adminGetMerchantDebt),
                Map.entry("mallAdminRepayMerchantDebt", this::adminRepayMerchantDebt),
                Map.entry("mallMerchantGetDebt", this::merchantGetDebt),
                // Slice S2 governance, deposit, shop categories, reviews, settlement cancel & exports (19)
                Map.entry("mallAdminUpdateMerchantGovernance", this::adminUpdateMerchantGovernance),
                Map.entry("mallAdminGetMerchantDeposit", this::adminGetMerchantDeposit),
                Map.entry("mallAdminOperateMerchantDeposit", this::adminOperateMerchantDeposit),
                Map.entry("mallMerchantGetDeposit", this::merchantGetDeposit),
                Map.entry("mallMerchantListShopCategories", this::merchantListShopCategories),
                Map.entry("mallMerchantCreateShopCategory", this::merchantCreateShopCategory),
                Map.entry("mallMerchantUpdateShopCategory", this::merchantUpdateShopCategory),
                Map.entry("mallMerchantBindSpuShopCategories", this::merchantBindSpuShopCategories),
                Map.entry("mallMerchantBindSpuGuarantees", this::merchantBindSpuGuarantees),
                Map.entry("mallB2b2cListShopCategories", this::b2b2cListShopCategories),
                Map.entry("mallB2b2cListShopSpus", this::b2b2cListShopSpus),
                Map.entry("mallMerchantListReviews", this::merchantListReviews),
                Map.entry("mallMerchantReplyReview", this::merchantReplyReview),
                Map.entry("mallAdminCancelSettlement", this::adminCancelSettlement),
                Map.entry("mallAdminExportSettlementsCsv", this::adminExportSettlementsCsv),
                Map.entry("mallMerchantExportSettlementsCsv", this::merchantExportSettlementsCsv),
                Map.entry("mallMerchantExportOrdersCsv", this::merchantExportOrdersCsv),
                Map.entry("mallMerchantGetFinancialOverview", this::merchantGetFinancialOverview),
                Map.entry("mallMerchantListProductSales", this::merchantListProductSales),
                // Slice S3 merchant seckill management (3)
                Map.entry("mallMerchantListSeckillActivities", this::merchantListSeckillActivities),
                Map.entry("mallMerchantCreateSeckillActivity", this::merchantCreateSeckillActivity),
                Map.entry("mallMerchantUpsertSeckillItem", this::merchantUpsertSeckillItem));
        return operations.entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> ctx -> Future.succeededFuture(ctx)
                        .compose(req -> entry.getValue().apply(req).map(val -> (Object) val))
                        .recover(B2b2cHttpHandlers::mapFailure)));
    }

    // ---- Onboarding & Admin merchant management ----

    private Future<JsonObject> submitOnboardingApplication(RoutingContext ctx) {
        JsonObject body = body(ctx);
        Integer requestedBps = body.getValue("requestedCommissionBps") instanceof Number n ? n.intValue() : null;
        return onboardingService.submitApplication(MallScope.system(resolveTenant(ctx, null)),
                        new SubmitApplicationCommand(
                                body.getString("idempotencyKey"),
                                body.getString("merchantCode"),
                                body.getString("merchantName"),
                                body.getString("businessLicenseNo"),
                                body.getString("contactName"),
                                body.getString("contactMobile"),
                                body.getString("settlementBankName"),
                                body.getString("settlementBankAccountHolder"),
                                body.getString("settlementBankAccountNo"),
                                body.getString("ownerUsername"),
                                body.getString("ownerPassword"),
                                requestedBps))
                .map(B2b2cJson::applicationResult);
    }

    private Future<JsonObject> adminListApplications(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String status = (String) params.get("status");
        return onboardingService.listApplications(adminScope(admin), status, page, pageSize)
                .map(B2b2cJson::applicationPage);
    }

    private Future<JsonObject> adminReviewApplication(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        String applicationNo = ctx.pathParam("applicationNo");
        JsonObject body = body(ctx);
        Integer overrideBps = body.getValue("overrideCommissionBps") instanceof Number n ? n.intValue() : null;
        return onboardingService.reviewApplication(adminScope(admin), applicationNo,
                        body.getString("decision"), overrideBps, body.getString("reviewRemark"))
                .map(B2b2cJson::application);
    }

    private Future<JsonObject> adminListMerchants(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String status = (String) params.get("status");
        return onboardingService.listMerchants(adminScope(admin), status, page, pageSize)
                .map(B2b2cJson::merchantPage);
    }

    private Future<JsonObject> adminGetMerchant(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        long merchantId = parsePositiveId(ctx.pathParam("merchantId"));
        return onboardingService.getMerchantDetail(adminScope(admin), merchantId)
                .map(B2b2cJson::merchant);
    }

    private Future<JsonObject> adminUpdateMerchantStatus(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        long merchantId = parsePositiveId(ctx.pathParam("merchantId"));
        JsonObject body = body(ctx);
        return onboardingService.updateMerchantStatus(adminScope(admin), merchantId, body.getString("status"))
                .map(B2b2cJson::merchant);
    }

    private Future<JsonObject> adminUpdateMerchantCommission(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        long merchantId = parsePositiveId(ctx.pathParam("merchantId"));
        JsonObject body = body(ctx);
        int defaultBps = body.getInteger("defaultCommissionBps");
        long minWithdraw = body.getLong("minWithdrawCents");
        long version = body.getLong("version");
        return onboardingService.updateMerchantCommission(
                        adminScope(admin), merchantId, defaultBps, minWithdraw, version)
                .map(B2b2cJson::merchant);
    }

    // ---- Merchant auth & sub-operators ----

    private Future<JsonObject> merchantLogin(RoutingContext ctx) {
        JsonObject body = body(ctx);
        return portalAuthService.login(resolveTenant(ctx, null),
                        body.getString("username"), body.getString("password"))
                .map(B2b2cJson::loginResult);
    }

    private Future<JsonObject> merchantLogout(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        return portalAuthService.logout(principal.sessionId())
                .map(ignored -> new JsonObject().put("loggedOut", true));
    }

    private Future<JsonObject> merchantMe(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        return portalAuthService.getMe(merchantScope(principal), principal)
                .map(B2b2cJson::meResult);
    }

    private Future<JsonObject> merchantCreateOperator(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OWNER_ONLY);
        JsonObject body = body(ctx);
        return portalAuthService.createOperator(merchantScope(principal), principal,
                        body.getString("username"),
                        body.getString("password"),
                        body.getString("displayName"),
                        body.getString("mobile"),
                        body.getString("roleCode"))
                .map(B2b2cJson::operator);
    }

    private Future<JsonObject> merchantUpdateOperatorStatus(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OWNER_ONLY);
        long operatorId = parsePositiveId(ctx.pathParam("operatorId"));
        JsonObject body = body(ctx);
        return portalAuthService.updateOperatorStatus(merchantScope(principal), principal,
                        operatorId, body.getString("status"))
                .map(B2b2cJson::operator);
    }

    // ---- Merchant portal thin adapters to mall-core ----

    private Future<JsonObject> merchantListSpus(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        SaleStatus saleStatus = parseEnum((String) params.get("saleStatus"), SaleStatus.class, "saleStatus", null);
        AuditStatus auditStatus = parseEnum((String) params.get("auditStatus"), AuditStatus.class, "auditStatus", null);
        Long categoryId = parseOptionalId((String) params.get("categoryId"), "categoryId");
        String keyword = (String) params.get("keyword");
        return productService.listAdminSpus(merchantScope(principal),
                        new ListAdminSpusQuery(principal.merchantId(), saleStatus, auditStatus,
                                categoryId, keyword, page, pageSize))
                .map(B2b2cJson::spuPage);
    }

    private Future<JsonObject> merchantCreateSpu(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        JsonObject body = body(ctx);
        long categoryId = parsePositiveIdFromField(body.getString("categoryId"), "categoryId");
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
        // merchantId is strictly forced from verified JWT mid claim, never body!
        return productService.createSpu(merchantScope(principal), new CreateSpuCommand(
                        principal.merchantId(),
                        body.getString("spuCode"),
                        categoryId,
                        body.getString("title"),
                        body.getString("subtitle"),
                        body.getString("mainImageUrl"),
                        itemType,
                        shippingTemplateId,
                        attributes,
                        skus,
                        parseOptionalIdList(body, "guaranteeIds")))
                .map(B2b2cJson::adminSpuDetail);
    }

    private Future<JsonObject> merchantGetSpu(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        return productService.getAdminSpu(merchantScope(principal), spuId)
                .map(B2b2cJson::adminSpuDetail);
    }

    private Future<JsonObject> merchantUpdateSpu(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        long categoryId = parsePositiveIdFromField(body.getString("categoryId"), "categoryId");
        ItemType itemType = requireEnum(body.getString("itemType"), ItemType.class, "itemType");
        Long shippingTemplateId = parseOptionalId(body.getString("shippingTemplateId"), "shippingTemplateId");
        JsonObject attrsObj = body.getJsonObject("attributes");
        Map<String, Object> attributes = attrsObj == null ? null : attrsObj.getMap();
        long version = body.getLong("version");
        MallScope scope = merchantScope(principal);
        return requireGovernanceAllowed(scope, principal.merchantId(), MerchantOperationType.UPDATE_PRODUCT)
                .compose(ignored -> productService.updateSpu(scope, new UpdateSpuCommand(
                        spuId,
                        categoryId,
                        body.getString("title"),
                        body.getString("subtitle"),
                        body.getString("mainImageUrl"),
                        itemType,
                        shippingTemplateId,
                        attributes,
                        version,
                        parseOptionalIdList(body, "guaranteeIds"))))
                .map(B2b2cJson::adminSpuDetail);
    }

    private Future<JsonObject> merchantAddSku(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        CreateSkuSpec spec = parseSkuSpec(body(ctx));
        MallScope scope = merchantScope(principal);
        return requireGovernanceAllowed(scope, principal.merchantId(), MerchantOperationType.UPDATE_PRODUCT)
                .compose(ignored -> productService.addSku(scope, new AddSkuCommand(spuId, spec)))
                .map(B2b2cJson::adminSku);
    }

    private Future<JsonObject> merchantPublishSpu(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        return productService.publishSpu(merchantScope(principal), spuId)
                .map(B2b2cJson::adminSpuDetail);
    }

    private Future<JsonObject> merchantChangeSpuSaleStatus(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        SaleStatus saleStatus = requireEnum(body.getString("saleStatus"), SaleStatus.class, "saleStatus");
        if (saleStatus != SaleStatus.ON_SALE && saleStatus != SaleStatus.OFF_SALE) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "saleStatus",
                    "Merchant may only set saleStatus to ON_SALE or OFF_SALE");
        }
        MallScope scope = merchantScope(principal);
        return requireGovernanceAllowed(scope, principal.merchantId(), MerchantOperationType.UPDATE_PRODUCT)
                .compose(ignored -> productService.changeSaleStatus(scope, spuId, saleStatus))
                .map(B2b2cJson::adminSpuDetail);
    }

    private Future<JsonObject> merchantGetInventory(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        long skuId = parsePositiveId(ctx.pathParam("skuId"));
        return inventoryService.getBySkuId(merchantScope(principal), skuId)
                .map(B2b2cJson::inventory);
    }

    private Future<JsonObject> merchantAdjustInventory(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        long skuId = parsePositiveId(ctx.pathParam("skuId"));
        JsonObject body = body(ctx);
        long deltaQty = body.getLong("deltaQty");
        MallScope scope = merchantScope(principal);
        return requireGovernanceAllowed(scope, principal.merchantId(), MerchantOperationType.UPDATE_PRODUCT)
                .compose(ignored -> inventoryService.adjustAvailable(scope, new AdjustInventoryCommand(
                        skuId,
                        deltaQty,
                        body.getString("idempotencyKey"),
                        body.getString("bizNo"),
                        body.getString("remark"))))
                .map(B2b2cJson::adjustInventoryResult);
    }

    private Future<JsonObject> merchantListInventoryLogs(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        long skuId = parsePositiveId(ctx.pathParam("skuId"));
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return inventoryService.listLogs(merchantScope(principal), skuId, page, pageSize)
                .map(B2b2cJson::inventoryLogPage);
    }

    private Future<JsonObject> merchantListShippingTemplates(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        ShippingTemplateStatus status = parseEnum((String) params.get("status"),
                ShippingTemplateStatus.class, "status", null);
        return shippingTemplateService.listAdminTemplates(merchantScope(principal),
                        new ListShippingTemplatesQuery(principal.merchantId(), status, page, pageSize))
                .map(B2b2cJson::shippingTemplatePage);
    }

    private Future<JsonObject> merchantCreateShippingTemplate(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        JsonObject body = body(ctx);
        ShippingChargeType chargeType = requireEnum(body.getString("chargeType"),
                ShippingChargeType.class, "chargeType");
        long freeThresholdCents = body.getLong("freeThresholdCents", 0L);
        List<ShippingTemplateRuleSpec> rules = parseShippingRules(body.getJsonArray("rules"));
        MallScope scope = merchantScope(principal);
        return requireGovernanceAllowed(scope, principal.merchantId(), MerchantOperationType.UPDATE_PRODUCT)
                .compose(ignored -> shippingTemplateService.createTemplate(scope, new CreateShippingTemplateCommand(
                        principal.merchantId(),
                        body.getString("templateCode"),
                        body.getString("name"),
                        chargeType,
                        freeThresholdCents,
                        rules)))
                .map(B2b2cJson::shippingTemplateDetail);
    }

    private Future<JsonObject> merchantUpdateShippingTemplate(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        long templateId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        ShippingChargeType chargeType = requireEnum(body.getString("chargeType"),
                ShippingChargeType.class, "chargeType");
        long freeThresholdCents = body.getLong("freeThresholdCents", 0L);
        ShippingTemplateStatus status = requireEnum(body.getString("status"),
                ShippingTemplateStatus.class, "status");
        long version = body.getLong("version");
        List<ShippingTemplateRuleSpec> rules = parseShippingRules(body.getJsonArray("rules"));
        MallScope scope = merchantScope(principal);
        return requireGovernanceAllowed(scope, principal.merchantId(), MerchantOperationType.UPDATE_PRODUCT)
                .compose(ignored -> shippingTemplateService.updateTemplate(scope, new UpdateShippingTemplateCommand(
                        templateId,
                        body.getString("name"),
                        chargeType,
                        freeThresholdCents,
                        status,
                        version,
                        rules)))
                .map(B2b2cJson::shippingTemplateDetail);
    }

    private Future<JsonObject> merchantListCouponTemplates(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        CouponTemplateStatus status = parseEnum((String) params.get("status"),
                CouponTemplateStatus.class, "status", null);
        return couponService.listAdminTemplates(merchantScope(principal),
                        new ListCouponTemplatesQuery(principal.merchantId(), status, page, pageSize))
                .map(B2b2cJson::couponTemplatePage);
    }

    private Future<JsonObject> merchantCreateCouponTemplate(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        JsonObject body = body(ctx);
        CouponDiscountType discountType = requireEnum(body.getString("discountType"),
                CouponDiscountType.class, "discountType");
        FundingParty fundingParty = requireEnum(body.getString("fundingParty"),
                FundingParty.class, "fundingParty");
        int platformShareBps = body.getInteger("platformShareBps");
        if (fundingParty != FundingParty.MERCHANT) {
            throw new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED, "fundingParty",
                    "Merchant coupon templates only support fundingParty=MERCHANT");
        }
        if (platformShareBps != 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "platformShareBps",
                    "Merchant coupon templates require platformShareBps = 0");
        }
        long thresholdCents = body.getLong("thresholdCents", 0L);
        long discountValue = body.getLong("discountValue");
        long maxDiscountCents = body.getLong("maxDiscountCents", 0L);
        int totalQuota = body.getInteger("totalQuota");
        int perMemberLimit = body.getInteger("perMemberLimit", 1);
        Instant validFrom = parseInstant(body.getString("validFrom"), "validFrom");
        Instant validTo = parseInstant(body.getString("validTo"), "validTo");
        MallScope scope = merchantScope(principal);
        return requireGovernanceAllowed(scope, principal.merchantId(), MerchantOperationType.MANAGE_PROMO)
                .compose(ignored -> couponService.createTemplate(scope, new CreateCouponTemplateCommand(
                        principal.merchantId(),
                        body.getString("templateCode"),
                        body.getString("name"),
                        discountType,
                        FundingParty.MERCHANT,
                        0,
                        thresholdCents,
                        discountValue,
                        maxDiscountCents,
                        totalQuota,
                        perMemberLimit,
                        validFrom,
                        validTo)))
                .map(B2b2cJson::couponTemplate);
    }

    private Future<JsonObject> merchantListOrders(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        OrderStatus status = parseEnum((String) params.get("status"), OrderStatus.class, "status", null);
        return orderService.listAdminOrders(merchantScope(principal),
                        new ListOrdersQuery(status, principal.merchantId(), (String) params.get("orderNo"),
                                (String) params.get("payOrderNo"), page, pageSize))
                .map(B2b2cJson::orderPage);
    }

    private Future<JsonObject> merchantGetOrder(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        String orderNo = ctx.pathParam("orderNo");
        return orderService.getAdminOrder(merchantScope(principal), orderNo)
                .map(B2b2cJson::orderDetail);
    }

    private Future<JsonObject> merchantListOrderShipments(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        String orderNo = ctx.pathParam("orderNo");
        return shipmentService.listAdminOrderShipments(merchantScope(principal), orderNo)
                .map(B2b2cJson::shipmentDetailList);
    }

    private Future<JsonObject> merchantCreateShipment(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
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
        return shipmentService.createShipment(merchantScope(principal), orderNo,
                        new CreateShipmentCommand(
                                body.getString("carrierCode"),
                                body.getString("carrierName"),
                                body.getString("trackingNo"),
                                body.getString("remark"),
                                items))
                .map(B2b2cJson::shipmentDetail);
    }

    private Future<JsonObject> merchantGetShipmentTracks(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        String orderNo = ctx.pathParam("orderNo");
        String shipmentNo = ctx.pathParam("shipmentNo");
        Map<String, Object> params = parameters(ctx);
        boolean refresh = Boolean.TRUE.equals(params.get("refresh"));
        return logisticsService.getAdminShipmentTracks(merchantScope(principal), orderNo, shipmentNo, refresh)
                .map(B2b2cJson::logisticsTracks);
    }

    private Future<JsonObject> merchantPresignMedia(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        JsonObject body = body(ctx);
        return mediaService.presignUpload(
                        merchantScope(principal),
                        MediaOwnerType.MERCHANT,
                        principal.merchantId(),
                        body.getString("fileName"),
                        body.getString("contentType"),
                        body.getLong("sizeBytes"),
                        body.getString("bizFolder"))
                .map(B2b2cJson::presignedUpload);
    }

    private Future<JsonObject> merchantConfirmMedia(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        JsonObject body = body(ctx);
        return mediaService.confirmPresignedUpload(
                        merchantScope(principal),
                        MediaOwnerType.MERCHANT,
                        principal.merchantId(),
                        body.getString("objectKey"),
                        body.getString("fileName"))
                .map(B2b2cJson::mediaAsset);
    }

    private Future<JsonObject> merchantListAfterSales(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        AfterSaleStatus status = parseEnum((String) params.get("status"), AfterSaleStatus.class, "status", null);
        return afterSaleService.listAdminAfterSales(merchantScope(principal),
                        new ListAfterSalesQuery(status, principal.merchantId(),
                                (String) params.get("orderNo"),
                                (String) params.get("afterSaleNo"),
                                page, pageSize))
                .map(B2b2cJson::afterSalePage);
    }

    private Future<JsonObject> merchantGetAfterSale(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        return afterSaleService.getAdminAfterSale(merchantScope(principal), afterSaleNo)
                .map(B2b2cJson::afterSaleDetail);
    }

    private Future<JsonObject> merchantReviewAfterSale(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = body(ctx);
        AfterSaleDecision decision = requireEnum(body.getString("decision"),
                AfterSaleDecision.class, "decision");
        return afterSaleService.merchantReview(merchantScope(principal), afterSaleNo,
                        new ReviewAfterSaleCommand(decision, body.getString("remark")))
                .map(B2b2cJson::afterSaleDetail);
    }

    private Future<JsonObject> merchantConfirmReturnReceipt(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = body(ctx);
        Boolean restockOnRefund = body == null ? null : body.getBoolean("restockOnRefund");
        String remark = body == null ? null : body.getString("remark");
        MallScope scope = merchantScope(principal);
        return requireGovernanceAllowed(scope, principal.merchantId(), MerchantOperationType.HANDLE_AFTER_SALE)
                .compose(ignored -> afterSaleService.confirmReturnReceipt(scope, afterSaleNo,
                        new ConfirmReturnReceiptCommand(restockOnRefund, remark)))
                .map(B2b2cJson::afterSaleDetail);
    }

    private Future<JsonObject> merchantRetryAfterSaleRefund(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        return afterSaleService.retryRefund(merchantScope(principal), afterSaleNo)
                .map(B2b2cJson::afterSaleDetail);
    }

    // ---- Settlements ----

    private Future<JsonObject> adminGenerateSettlement(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        long merchantId = parsePositiveIdFromField(body.getString("merchantId"), "merchantId");
        Instant periodStart = parseInstant(body.getString("periodStart"), "periodStart");
        Instant periodEnd = parseInstant(body.getString("periodEnd"), "periodEnd");
        return settlementService.generateSettlement(adminScope(admin), merchantId, periodStart, periodEnd)
                .map(B2b2cJson::settlementDetail);
    }

    private Future<JsonObject> adminListSettlements(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        String status = (String) params.get("status");
        return settlementService.listAdminSettlements(adminScope(admin), merchantId, status, page, pageSize)
                .map(B2b2cJson::settlementPage);
    }

    private Future<JsonObject> merchantListSettlements(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, FINANCE_ROLES);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String status = (String) params.get("status");
        return settlementService.listMerchantSettlements(merchantScope(principal), principal, status, page, pageSize)
                .map(B2b2cJson::settlementPage);
    }

    private Future<JsonObject> merchantConfirmSettlement(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, FINANCE_ROLES);
        String settlementNo = ctx.pathParam("settlementNo");
        return settlementService.confirmSettlement(merchantScope(principal), principal, settlementNo)
                .map(B2b2cJson::settlementDetail);
    }

    // ---- Payout accounts, withdrawals & payout ----

    private Future<JsonObject> merchantListPayoutAccounts(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, FINANCE_ROLES);
        return payoutAccountService.listAccounts(merchantScope(principal), principal)
                .map(B2b2cJson::payoutAccountList);
    }

    private Future<JsonObject> merchantCreatePayoutAccount(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, FINANCE_ROLES);
        JsonObject body = body(ctx);
        ChannelType channelType = requireEnum(body.getString("channelType"), ChannelType.class, "channelType");
        boolean isDefault = Boolean.TRUE.equals(body.getBoolean("isDefault"));
        JsonObject extraMeta = body.getJsonObject("extraMeta");
        return payoutAccountService.createAccount(
                        merchantScope(principal),
                        principal,
                        channelType,
                        body.getString("accountName"),
                        body.getString("accountHolder"),
                        body.getString("accountIdentifier"),
                        extraMeta,
                        isDefault)
                .map(B2b2cJson::payoutAccount);
    }

    private Future<JsonObject> merchantUpdatePayoutAccount(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, FINANCE_ROLES);
        String accountNo = ctx.pathParam("accountNo");
        JsonObject body = body(ctx);
        long version = body.getValue("version") instanceof Number n ? n.longValue() : -1L;
        JsonObject extraMeta = body.getJsonObject("extraMeta");
        return payoutAccountService.updateAccount(
                        merchantScope(principal),
                        principal,
                        accountNo,
                        body.getString("accountName"),
                        body.getString("accountHolder"),
                        body.getString("accountIdentifier"),
                        extraMeta,
                        version)
                .map(B2b2cJson::payoutAccount);
    }

    private Future<JsonObject> merchantDisablePayoutAccount(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, FINANCE_ROLES);
        String accountNo = ctx.pathParam("accountNo");
        return payoutAccountService.disableAccount(merchantScope(principal), principal, accountNo)
                .map(B2b2cJson::payoutAccount);
    }

    private Future<JsonObject> merchantSetDefaultPayoutAccount(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, FINANCE_ROLES);
        String accountNo = ctx.pathParam("accountNo");
        return payoutAccountService.setDefaultAccount(merchantScope(principal), principal, accountNo)
                .map(B2b2cJson::payoutAccount);
    }

    private Future<JsonObject> merchantApplyWithdrawal(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, FINANCE_ROLES);
        JsonObject body = body(ctx);
        Long amountCents = body.getValue("amountCents") instanceof Number n ? n.longValue() : null;
        return withdrawalService.applyWithdrawal(merchantScope(principal), principal,
                        body.getString("idempotencyKey"),
                        body.getString("settlementNo"),
                        amountCents,
                        body.getString("payoutAccountNo"))
                .map(B2b2cJson::withdrawalDetail);
    }

    private Future<JsonObject> merchantListWithdrawals(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, FINANCE_ROLES);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String status = (String) params.get("status");
        return withdrawalService.listMerchantWithdrawals(merchantScope(principal), principal, status, page, pageSize)
                .map(B2b2cJson::withdrawalPage);
    }

    private Future<JsonObject> merchantCancelWithdrawal(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, FINANCE_ROLES);
        String withdrawalNo = ctx.pathParam("withdrawalNo");
        JsonObject body = body(ctx);
        String remark = body == null ? null : body.getString("remark");
        return withdrawalService.cancelWithdrawal(merchantScope(principal), principal, withdrawalNo, remark)
                .map(B2b2cJson::withdrawalDetail);
    }

    private Future<JsonObject> adminListWithdrawals(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        String status = (String) params.get("status");
        return withdrawalService.listAdminWithdrawals(adminScope(admin), merchantId, status, page, pageSize)
                .map(B2b2cJson::withdrawalPage);
    }

    private Future<JsonObject> adminApproveWithdrawalPayout(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        String withdrawalNo = ctx.pathParam("withdrawalNo");
        JsonObject body = body(ctx);
        String remark = body == null ? null : body.getString("remark");
        return withdrawalService.approveAndPayout(adminScope(admin), withdrawalNo, remark)
                .map(B2b2cJson::withdrawalDetail);
    }

    private Future<JsonObject> adminSyncWithdrawalPayout(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        String withdrawalNo = ctx.pathParam("withdrawalNo");
        return withdrawalService.syncPayout(adminScope(admin), withdrawalNo)
                .map(B2b2cJson::withdrawalDetail);
    }

    private Future<JsonObject> adminRejectWithdrawal(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        String withdrawalNo = ctx.pathParam("withdrawalNo");
        JsonObject body = body(ctx);
        String remark = body == null ? null : body.getString("remark");
        return withdrawalService.rejectOrFailWithdrawal(adminScope(admin), withdrawalNo, remark)
                .map(B2b2cJson::withdrawalDetail);
    }

    // ---- Phase 2B Category commissions & settlement batch jobs ----

    private Future<JsonObject> adminListCategoryCommissions(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        long merchantId = parsePositiveIdFromField(ctx.pathParam("merchantId"), "merchantId");
        return categoryCommissionService.listRules(adminScope(admin), merchantId)
                .map(B2b2cJson::categoryCommissionList);
    }

    private Future<JsonObject> adminUpsertCategoryCommission(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        long merchantId = parsePositiveIdFromField(ctx.pathParam("merchantId"), "merchantId");
        long categoryId = parsePositiveIdFromField(ctx.pathParam("categoryId"), "categoryId");
        JsonObject body = body(ctx);
        Integer commissionBps = body.getInteger("commissionBps");
        if (commissionBps == null) {
            throw ApiException.invalid("commissionBps", "commissionBps is required");
        }
        return categoryCommissionService.upsertRule(
                        adminScope(admin),
                        merchantId,
                        categoryId,
                        commissionBps,
                        body.getString("status"),
                        body.getString("remark"))
                .map(B2b2cJson::categoryCommissionRule);
    }

    private Future<JsonObject> adminDeleteCategoryCommission(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        long merchantId = parsePositiveIdFromField(ctx.pathParam("merchantId"), "merchantId");
        long categoryId = parsePositiveIdFromField(ctx.pathParam("categoryId"), "categoryId");
        return categoryCommissionService.deleteRule(adminScope(admin), merchantId, categoryId)
                .map(deleted -> new JsonObject()
                        .put("deleted", deleted)
                        .put("merchantId", Long.toUnsignedString(merchantId))
                        .put("categoryId", Long.toUnsignedString(categoryId)));
    }

    private Future<JsonObject> adminRunSettlementJob(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        Instant start = body != null && body.getString("periodStart") != null
                ? parseInstant(body.getString("periodStart"), "periodStart") : null;
        Instant end = body != null && body.getString("periodEnd") != null
                ? parseInstant(body.getString("periodEnd"), "periodEnd") : null;
        if ((start == null) != (end == null)) {
            throw ApiException.invalid("periodStart", "periodStart and periodEnd must both be provided or both omitted");
        }
        return settlementBatchService.runManual(adminScope(admin), start, end)
                .map(B2b2cJson::settlementJobRun);
    }

    private Future<JsonObject> adminListSettlementJobs(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return settlementBatchService.listJobRuns(adminScope(admin), page, pageSize)
                .map(B2b2cJson::settlementJobRunPage);
    }

    // ---- Merchant debt & offline repay ----

    private Future<JsonObject> adminGetMerchantDebt(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        long merchantId = parsePositiveId(ctx.pathParam("merchantId"));
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return merchantDebtService.getMerchantDebtSummaryAndLogs(adminScope(admin), merchantId, page, pageSize)
                .map(B2b2cJson::merchantDebtSummary);
    }

    private Future<JsonObject> adminRepayMerchantDebt(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        long merchantId = parsePositiveId(ctx.pathParam("merchantId"));
        JsonObject body = body(ctx);
        long amountCents = body.getValue("amountCents") instanceof Number n ? n.longValue() : -1L;
        return merchantDebtService.repayDebtOffline(
                        adminScope(admin),
                        merchantId,
                        body.getString("idempotencyKey"),
                        amountCents,
                        body.getString("remark"))
                .map(B2b2cJson::repayDebtResult);
    }

    private Future<JsonObject> merchantGetDebt(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, FINANCE_ROLES);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return merchantDebtService.getMerchantDebtSummaryAndLogs(
                        merchantScope(principal), principal.merchantId(), page, pageSize)
                .map(B2b2cJson::merchantDebtSummary);
    }

    // ---- Auth, Role Gate, Parsing & Error Mapping ----

    private static MerchantPrincipal requireMerchantPrincipal(RoutingContext ctx, Set<MerchantRole> allowedRoles) {
        AuthPrincipal principal = ctx.get("principal");
        if (!(principal instanceof MerchantPrincipal merchantPrincipal)) {
            throw ApiException.unauthorized();
        }
        if (!allowedRoles.contains(merchantPrincipal.roleCode())) {
            throw new B2b2cException(B2b2cErrorCode.MERCHANT_ROLE_FORBIDDEN, "roleCode",
                    "Role " + merchantPrincipal.roleCode() + " is not permitted for this endpoint");
        }
        return merchantPrincipal;
    }

    private static AuthPrincipal requireAdminPrincipal(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal == null || !"admin".equals(principal.realm())) {
            throw ApiException.unauthorized();
        }
        return principal;
    }

    private Future<Void> requireGovernanceAllowed(MallScope scope, long merchantId,
                                                  MerchantOperationType operationType) {
        return governancePolicy.evaluateMerchantOperation(scope, merchantId, operationType)
                .compose(decision -> {
                    if (!decision.allowed()) {
                        return Future.failedFuture(new B2b2cException(
                                B2b2cErrorCode.MERCHANT_FROZEN, "merchantId", decision.reason()));
                    }
                    return Future.succeededFuture();
                });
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

    private static MallScope merchantScope(MerchantPrincipal principal) {
        return MallScope.merchant(principal.tenantId(), principal.merchantId(),
                MallChannel.MERCHANT_PORTAL, principal.operatorId());
    }

    private static MallScope adminScope(RoutingContext ctx, AuthPrincipal principal) {
        return MallScope.adminPlatform(resolveTenant(ctx, principal), principal.id());
    }

    private static String resolveTenant(RoutingContext ctx, AuthPrincipal principal) {
        String explicit = ctx == null ? null : ctx.get("mallTenantId");
        String header = ctx == null ? null : ctx.request().getHeader("X-Tenant-Id");
        long scopeTenantId = (principal != null && principal.tenantScope() != null)
                ? principal.tenantScope().tenantId() : 0L;
        return MallScope.resolveTenantId(explicit, header, scopeTenantId);
    }

    private static MallScope adminScope(AuthPrincipal principal) {
        return adminScope(null, principal);
    }

    private static JsonObject body(RoutingContext ctx) {
        return ctx.get("jsonBody");
    }

    private static Map<String, Object> parameters(RoutingContext ctx) {
        return ctx.get("parameters");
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

    private static <T> Future<T> mapFailure(Throwable failure) {
        if (failure instanceof ApiException api) {
            return Future.failedFuture(api);
        }
        if (failure instanceof B2b2cException b2b) {
            ApiException mapped = switch (b2b.code()) {
                case INVALID_ARGUMENT -> ApiException.invalid(b2b.field(), b2b.getMessage());
                case MERCHANT_AUTH_FAILED, MERCHANT_TOKEN_INVALID ->
                        new ApiException(401, "MALL_" + b2b.code().name(), b2b.getMessage());
                case MERCHANT_FROZEN, MERCHANT_ROLE_FORBIDDEN, MERCHANT_SCOPE_DENIED ->
                        new ApiException(403, "MALL_" + b2b.code().name(), b2b.getMessage());
                case MERCHANT_NOT_FOUND, MERCHANT_APPLICATION_NOT_FOUND, MERCHANT_OPERATOR_NOT_FOUND,
                        SETTLEMENT_NOT_FOUND, WITHDRAWAL_NOT_FOUND, PAYOUT_ACCOUNT_NOT_FOUND,
                        CATEGORY_NOT_FOUND, SHOP_CATEGORY_NOT_FOUND ->
                        new ApiException(404, "MALL_" + b2b.code().name(), b2b.getMessage());
                case MERCHANT_CODE_EXISTS, MERCHANT_LICENSE_EXISTS, MERCHANT_USERNAME_EXISTS,
                        APPLICATION_STATE_CONFLICT, SETTLEMENT_EMPTY_PERIOD, SETTLEMENT_STATE_CONFLICT,
                        SETTLEMENT_JOB_RUNNING,
                        WITHDRAWAL_BELOW_MINIMUM, WITHDRAWAL_STATE_CONFLICT, PAYOUT_CHANNEL_FAILED,
                        OPTIMISTIC_LOCK_CONFLICT, INSUFFICIENT_BALANCE,
                        MERCHANT_DEBT_OUTSTANDING, MERCHANT_DEBT_REPAY_EXCEEDS_BALANCE,
                        MERCHANT_CLOSE_BLOCKED, DEPOSIT_INSUFFICIENT_BALANCE,
                        SHOP_CATEGORY_DEPTH_EXCEEDED, CONFLICT ->
                        new ApiException(409, "MALL_" + b2b.code().name(), b2b.getMessage());
            };
            return Future.failedFuture(mapped);
        }
        if (failure instanceof MallException mall) {
            ApiException mapped = switch (mall.code()) {
                case INVALID_ARGUMENT, REGION_INVALID, UNBALANCED_SETTLEMENT, PROMO_ALLOCATION_MISMATCH ->
                        ApiException.invalid(mall.field(), mall.getMessage());
                case MEDIA_SIZE_EXCEEDED ->
                        new ApiException(413, "MALL_" + mall.code().name(), mall.getMessage());
                case MEDIA_TYPE_UNSUPPORTED ->
                        new ApiException(415, "MALL_" + mall.code().name(), mall.getMessage());
                case INVALID_CREDENTIALS, PAYMENT_SIGNATURE_INVALID ->
                        new ApiException(401, "MALL_" + mall.code().name(), mall.getMessage());
                case MEMBER_FROZEN, MERCHANT_SCOPE_DENIED, PRODUCT_PUBLISH_REJECTED ->
                        new ApiException(403, "MALL_" + mall.code().name(), mall.getMessage());
                case MEMBER_NOT_FOUND, MERCHANT_NOT_FOUND, CATEGORY_NOT_FOUND, SPU_NOT_FOUND,
                        SKU_NOT_FOUND, RESERVATION_NOT_FOUND, CART_ITEM_NOT_FOUND,
                        COUPON_TEMPLATE_NOT_FOUND, COUPON_NOT_FOUND, PAY_ORDER_NOT_FOUND,
                        ORDER_NOT_FOUND, PAYMENT_CHANNEL_NOT_FOUND,
                        SHIPPING_TEMPLATE_NOT_FOUND, SHIPMENT_NOT_FOUND, AFTER_SALE_NOT_FOUND,
                        ADDRESS_NOT_FOUND, MEDIA_NOT_FOUND, GUARANTEE_NOT_FOUND, REVIEW_NOT_FOUND,
                        SECKILL_ACTIVITY_NOT_FOUND, SECKILL_ITEM_NOT_FOUND,
                        OPS_SLOT_NOT_FOUND, AGREEMENT_NOT_FOUND ->
                        new ApiException(404, "MALL_" + mall.code().name(), mall.getMessage());
                case PAYMENT_REFUND_FAILED, MEDIA_STORAGE_ERROR, LOGISTICS_QUERY_FAILED ->
                        new ApiException(502, "MALL_" + mall.code().name(), mall.getMessage());
                default -> new ApiException(409, "MALL_" + mall.code().name(), mall.getMessage());
            };
            return Future.failedFuture(mapped);
        }
        return Future.failedFuture(failure);
    }

    // ---- Slice S2 Handlers ----

    private Future<JsonObject> adminUpdateMerchantGovernance(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        long merchantId = parsePositiveId(ctx.pathParam("merchantId"));
        JsonObject body = body(ctx);
        boolean exempt = Boolean.TRUE.equals(body.getBoolean("productAuditExempt"));
        Integer delayDays = body.getValue("settlementDelayDays") instanceof Number n ? n.intValue() : null;
        long version = body.getLong("version");
        return onboardingService.updateMerchantGovernance(
                        adminScope(admin), merchantId, exempt, delayDays, version)
                .map(B2b2cJson::merchant);
    }

    private Future<JsonObject> adminGetMerchantDeposit(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        long merchantId = parsePositiveId(ctx.pathParam("merchantId"));
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return depositService.getDepositSummaryAndLogs(adminScope(admin), merchantId, page, pageSize)
                .map(B2b2cJson::depositSummary);
    }

    private Future<JsonObject> adminOperateMerchantDeposit(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        long merchantId = parsePositiveId(ctx.pathParam("merchantId"));
        JsonObject body = body(ctx);
        return depositService.operateDeposit(
                        adminScope(admin),
                        merchantId,
                        body.getString("idempotencyKey"),
                        body.getString("action"),
                        body.getLong("amountCents"),
                        body.getString("remark"))
                .map(B2b2cJson::depositOperateResult);
    }

    private Future<JsonObject> merchantGetDeposit(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, FINANCE_ROLES);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return depositService.getDepositSummaryAndLogs(
                        merchantScope(principal), principal.merchantId(), page, pageSize)
                .map(B2b2cJson::depositSummary);
    }

    private Future<JsonObject> merchantListShopCategories(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        return shopCategoryService.listTree(merchantScope(principal), principal.merchantId(), false)
                .map(B2b2cJson::shopCategoryTree);
    }

    private Future<JsonObject> merchantCreateShopCategory(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        JsonObject body = body(ctx);
        Long parentId = parseOptionalNonNegativeId(body.getString("parentId"), "parentId");
        int sortOrder = body.getInteger("sortOrder", 0);
        return shopCategoryService.createCategory(
                        merchantScope(principal), principal.merchantId(), parentId,
                        body.getString("name"), sortOrder)
                .map(B2b2cJson::shopCategory);
    }

    private Future<JsonObject> merchantUpdateShopCategory(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        long categoryId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        int sortOrder = body.getInteger("sortOrder", 0);
        long version = body.getLong("version");
        return shopCategoryService.updateCategory(
                        merchantScope(principal), principal.merchantId(), categoryId,
                        body.getString("name"), sortOrder, body.getString("status"), version)
                .map(B2b2cJson::shopCategory);
    }

    private Future<JsonObject> merchantBindSpuShopCategories(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        List<Long> categoryIds = parseRequiredIdList(body(ctx), "merchantCategoryIds");
        return shopCategoryService.bindSpuCategories(
                        merchantScope(principal), principal.merchantId(), spuId, categoryIds)
                .map(B2b2cJson::shopCategoryTree);
    }

    private Future<JsonObject> merchantBindSpuGuarantees(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        List<Long> guaranteeIds = parseRequiredIdList(body(ctx), "guaranteeIds");
        return guaranteeCatalogService.bindSpuGuarantees(merchantScope(principal), spuId, guaranteeIds)
                .map(B2b2cJson::adminSpuDetail);
    }

    private Future<JsonObject> b2b2cListShopCategories(RoutingContext ctx) {
        long merchantId = parsePositiveId(ctx.pathParam("merchantId"));
        return shopCategoryService.listTree(MallScope.system(resolveTenant(ctx, null)), merchantId, true)
                .map(B2b2cJson::shopCategoryTree);
    }

    private Future<JsonObject> b2b2cListShopSpus(RoutingContext ctx) {
        long merchantId = parsePositiveId(ctx.pathParam("merchantId"));
        Map<String, Object> params = parameters(ctx);
        Long merchantCategoryId = parseOptionalId((String) params.get("merchantCategoryId"), "merchantCategoryId");
        String keyword = (String) params.get("keyword");
        SpuSortOrder sortOrder = parseEnum((String) params.get("sort"), SpuSortOrder.class, "sort", SpuSortOrder.NEWEST);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return shopCategoryService.listPublicShopSpus(
                        MallScope.system(resolveTenant(ctx, null)),
                        merchantId, merchantCategoryId, keyword, sortOrder, page, pageSize)
                .map(B2b2cJson::spuPage);
    }

    private Future<JsonObject> merchantListReviews(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        Map<String, Object> params = parameters(ctx);
        Long spuId = parseOptionalId((String) params.get("spuId"), "spuId");
        ReviewStatus status = parseEnum((String) params.get("status"), ReviewStatus.class, "status", null);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return productReviewService.listAdminReviews(
                        merchantScope(principal), spuId, principal.merchantId(), status, page, pageSize)
                .map(MallCoreJson::productReviewPage);
    }

    private Future<JsonObject> merchantReplyReview(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        String reviewNo = ctx.pathParam("reviewNo");
        String reply = body(ctx).getString("reply");
        return productReviewService.replyReview(merchantScope(principal), reviewNo, reply)
                .map(MallCoreJson::productReview);
    }

    private Future<JsonObject> adminCancelSettlement(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        String settlementNo = ctx.pathParam("settlementNo");
        return settlementService.cancelSettlement(adminScope(admin), settlementNo)
                .map(B2b2cJson::settlementDetail);
    }

    private Future<Void> adminExportSettlementsCsv(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        String status = (String) params.get("status");
        Instant from = parseOptionalInstant((String) params.get("from"), "from");
        Instant to = parseOptionalInstant((String) params.get("to"), "to");
        boolean bom = !Boolean.FALSE.equals(params.get("bom"));
        return settlementService.exportSettlementsCsv(
                adminScope(admin), merchantId, status, from, to, bom, ctx.response());
    }

    private Future<Void> merchantExportSettlementsCsv(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, FINANCE_ROLES);
        Map<String, Object> params = parameters(ctx);
        String status = (String) params.get("status");
        Instant from = parseOptionalInstant((String) params.get("from"), "from");
        Instant to = parseOptionalInstant((String) params.get("to"), "to");
        boolean bom = !Boolean.FALSE.equals(params.get("bom"));
        return settlementService.exportSettlementsCsv(
                merchantScope(principal), principal.merchantId(), status, from, to, bom, ctx.response());
    }

    private Future<Void> merchantExportOrdersCsv(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        Map<String, Object> params = parameters(ctx);
        OrderStatus status = parseEnum((String) params.get("status"), OrderStatus.class, "status", null);
        Instant from = parseOptionalInstant((String) params.get("from"), "from");
        Instant to = parseOptionalInstant((String) params.get("to"), "to");
        boolean bom = !Boolean.FALSE.equals(params.get("bom"));
        return analyticsService.exportOrderItemsCsv(
                merchantScope(principal), status, principal.merchantId(), from, to, bom, ctx.response());
    }

    private Future<JsonObject> merchantGetFinancialOverview(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        Map<String, Object> params = parameters(ctx);
        Instant from = parseOptionalInstant((String) params.get("from"), "from");
        Instant to = parseOptionalInstant((String) params.get("to"), "to");
        return analyticsService.getFinancialOverview(
                        merchantScope(principal), from, to, principal.merchantId())
                .map(MallCoreJson::financialOverview);
    }

    private Future<JsonObject> merchantListProductSales(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        Map<String, Object> params = parameters(ctx);
        Instant from = parseOptionalInstant((String) params.get("from"), "from");
        Instant to = parseOptionalInstant((String) params.get("to"), "to");
        int limit = ((Number) params.getOrDefault("limit", 10)).intValue();
        return analyticsService.listProductSalesRank(
                        merchantScope(principal), from, to, principal.merchantId(), limit)
                .map(MallCoreJson::productSalesRankResponse);
    }

    // ---- Slice S3 Merchant Seckill Handlers ----

    private Future<JsonObject> merchantListSeckillActivities(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, ALL_ROLES);
        Map<String, Object> params = parameters(ctx);
        SeckillActivityStatus status = parseEnum((String) params.get("status"),
                SeckillActivityStatus.class, "status", null);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return seckillService.listAdminActivities(
                        merchantScope(principal), principal.merchantId(), status, page, pageSize)
                .map(MallCoreJson::seckillActivityPage);
    }

    private Future<JsonObject> merchantCreateSeckillActivity(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
        JsonObject body = body(ctx);
        Instant startAt = parseInstant(body.getString("startAt"), "startAt");
        Instant endAt = parseInstant(body.getString("endAt"), "endAt");
        SeckillActivityStatus status = parseEnum(body.getString("status"),
                SeckillActivityStatus.class, "status", SeckillActivityStatus.ACTIVE);
        return seckillService.createActivity(
                        merchantScope(principal), principal.merchantId(),
                        body.getString("title"), startAt, endAt, status)
                .map(MallCoreJson::seckillActivityDetail);
    }

    private Future<JsonObject> merchantUpsertSeckillItem(RoutingContext ctx) {
        MerchantPrincipal principal = requireMerchantPrincipal(ctx, OPS_ROLES);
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
        return seckillService.upsertItem(
                        merchantScope(principal), activityId, skuId,
                        seckillPriceCents, totalStock, onceLimit, userTotalLimit, sortOrder, status)
                .map(MallCoreJson::seckillItem);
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
}
