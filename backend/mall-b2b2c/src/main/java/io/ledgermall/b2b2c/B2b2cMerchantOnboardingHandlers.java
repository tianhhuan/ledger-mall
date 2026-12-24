package io.ledgermall.b2b2c;

import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.b2b2c.MerchantOnboardingService.SubmitApplicationCommand;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MediaOwnerType;
import io.ledgermall.core.model.ReviewStatus;
import io.ledgermall.core.model.SpuSortOrder;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.service.GuaranteeCatalogService;
import io.ledgermall.core.service.MallCoreJson;
import io.ledgermall.core.service.MediaService;
import io.ledgermall.core.service.ProductReviewService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class B2b2cMerchantOnboardingHandlers {
    private final MerchantOnboardingService onboardingService;
    private final MerchantPortalAuthService portalAuthService;
    private final MerchantDepositService depositService;
    private final MerchantShopCategoryService shopCategoryService;
    private final MediaService mediaService;
    private final GuaranteeCatalogService guaranteeCatalogService;
    private final ProductReviewService productReviewService;

    B2b2cMerchantOnboardingHandlers(MerchantOnboardingService onboardingService,
                                    MerchantPortalAuthService portalAuthService,
                                    MerchantDepositService depositService,
                                    MerchantShopCategoryService shopCategoryService,
                                    MediaService mediaService,
                                    GuaranteeCatalogService guaranteeCatalogService,
                                    ProductReviewService productReviewService) {
        this.onboardingService = Objects.requireNonNull(onboardingService, "onboardingService");
        this.portalAuthService = Objects.requireNonNull(portalAuthService, "portalAuthService");
        this.depositService = Objects.requireNonNull(depositService, "depositService");
        this.shopCategoryService = Objects.requireNonNull(shopCategoryService, "shopCategoryService");
        this.mediaService = Objects.requireNonNull(mediaService, "mediaService");
        this.guaranteeCatalogService = Objects.requireNonNull(guaranteeCatalogService, "guaranteeCatalogService");
        this.productReviewService = Objects.requireNonNull(productReviewService, "productReviewService");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallB2b2cSubmitOnboardingApplication", this::submitOnboardingApplication),
                Map.entry("mallAdminListMerchantApplications", this::adminListApplications),
                Map.entry("mallAdminReviewMerchantApplication", this::adminReviewApplication),
                Map.entry("mallAdminListMerchants", this::adminListMerchants),
                Map.entry("mallAdminGetMerchant", this::adminGetMerchant),
                Map.entry("mallAdminUpdateMerchantStatus", this::adminUpdateMerchantStatus),
                Map.entry("mallAdminUpdateMerchantCommission", this::adminUpdateMerchantCommission),
                Map.entry("mallMerchantLogin", this::merchantLogin),
                Map.entry("mallMerchantLogout", this::merchantLogout),
                Map.entry("mallMerchantMe", this::merchantMe),
                Map.entry("mallMerchantCreateOperator", this::merchantCreateOperator),
                Map.entry("mallMerchantUpdateOperatorStatus", this::merchantUpdateOperatorStatus),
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
                Map.entry("mallMerchantPresignMedia", this::merchantPresignMedia),
                Map.entry("mallMerchantConfirmMedia", this::merchantConfirmMedia),
                Map.entry("mallMerchantListMediaLibrary", this::merchantListMediaLibrary),
                Map.entry("mallMerchantCategorizeMedia", ctx -> mediaService.categorize(mediaScope(ctx),
                        B2b2cHttpSupport.parsePositiveId(ctx.pathParam("id")), B2b2cHttpSupport.body(ctx).getString("category"))),
                Map.entry("mallMerchantDeleteMedia", ctx -> mediaService.deleteFromLibrary(mediaScope(ctx),
                        B2b2cHttpSupport.parsePositiveId(ctx.pathParam("id")))),
                Map.entry("mallMerchantListReviews", this::merchantListReviews),
                Map.entry("mallMerchantReplyReview", this::merchantReplyReview));
    }

    private Future<JsonObject> submitOnboardingApplication(RoutingContext ctx) {
        JsonObject body = B2b2cHttpSupport.body(ctx);
        Integer requestedBps = body.getValue("requestedCommissionBps") instanceof Number n ? n.intValue() : null;
        return onboardingService.submitApplication(MallScope.system(B2b2cHttpSupport.resolveTenant(ctx, null)),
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
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String status = (String) params.get("status");
        return onboardingService.listApplications(B2b2cHttpSupport.adminScope(admin), status, page, pageSize)
                .map(B2b2cJson::applicationPage);
    }

    private Future<JsonObject> adminReviewApplication(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        String applicationNo = ctx.pathParam("applicationNo");
        JsonObject body = B2b2cHttpSupport.body(ctx);
        Integer overrideBps = body.getValue("overrideCommissionBps") instanceof Number n ? n.intValue() : null;
        return onboardingService.reviewApplication(B2b2cHttpSupport.adminScope(admin), applicationNo,
                        body.getString("decision"), overrideBps, body.getString("reviewRemark"))
                .map(B2b2cJson::application);
    }

    private Future<JsonObject> adminListMerchants(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String status = (String) params.get("status");
        return onboardingService.listMerchants(B2b2cHttpSupport.adminScope(admin), status, page, pageSize)
                .map(B2b2cJson::merchantPage);
    }

    private Future<JsonObject> adminGetMerchant(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        long merchantId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("merchantId"));
        return onboardingService.getMerchantDetail(B2b2cHttpSupport.adminScope(admin), merchantId)
                .map(B2b2cJson::merchant);
    }

    private Future<JsonObject> adminUpdateMerchantStatus(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        long merchantId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("merchantId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return onboardingService.updateMerchantStatus(
                        B2b2cHttpSupport.adminScope(admin), merchantId, body.getString("status"))
                .map(B2b2cJson::merchant);
    }

    private Future<JsonObject> adminUpdateMerchantCommission(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        long merchantId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("merchantId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        int defaultBps = body.getInteger("defaultCommissionBps");
        long minWithdraw = body.getLong("minWithdrawCents");
        long version = body.getLong("version");
        return onboardingService.updateMerchantCommission(
                        B2b2cHttpSupport.adminScope(admin), merchantId, defaultBps, minWithdraw, version)
                .map(B2b2cJson::merchant);
    }

    private Future<JsonObject> merchantLogin(RoutingContext ctx) {
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return portalAuthService.login(B2b2cHttpSupport.resolveTenant(ctx, null),
                        body.getString("username"), body.getString("password"))
                .map(B2b2cJson::loginResult);
    }

    private Future<JsonObject> merchantLogout(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        return portalAuthService.logout(principal.sessionId())
                .map(ignored -> new JsonObject().put("loggedOut", true));
    }

    private Future<JsonObject> merchantMe(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        return portalAuthService.getMe(B2b2cHttpSupport.merchantScope(principal), principal)
                .map(B2b2cJson::meResult);
    }

    private Future<JsonObject> merchantCreateOperator(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OWNER_ONLY);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return portalAuthService.createOperator(B2b2cHttpSupport.merchantScope(principal), principal,
                        body.getString("username"),
                        body.getString("password"),
                        body.getString("displayName"),
                        body.getString("mobile"),
                        body.getString("roleCode"))
                .map(B2b2cJson::operator);
    }

    private Future<JsonObject> merchantUpdateOperatorStatus(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OWNER_ONLY);
        long operatorId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("operatorId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return portalAuthService.updateOperatorStatus(B2b2cHttpSupport.merchantScope(principal), principal,
                        operatorId, body.getString("status"))
                .map(B2b2cJson::operator);
    }

    private Future<JsonObject> adminUpdateMerchantGovernance(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        long merchantId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("merchantId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        boolean exempt = Boolean.TRUE.equals(body.getBoolean("productAuditExempt"));
        Integer delayDays = body.getValue("settlementDelayDays") instanceof Number n ? n.intValue() : null;
        long version = body.getLong("version");
        return onboardingService.updateMerchantGovernance(
                        B2b2cHttpSupport.adminScope(admin), merchantId, exempt, delayDays, version)
                .map(B2b2cJson::merchant);
    }

    private Future<JsonObject> adminGetMerchantDeposit(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        long merchantId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("merchantId"));
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return depositService.getDepositSummaryAndLogs(
                        B2b2cHttpSupport.adminScope(admin), merchantId, page, pageSize)
                .map(B2b2cJson::depositSummary);
    }

    private Future<JsonObject> adminOperateMerchantDeposit(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        long merchantId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("merchantId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return depositService.operateDeposit(
                        B2b2cHttpSupport.adminScope(admin),
                        merchantId,
                        body.getString("idempotencyKey"),
                        body.getString("action"),
                        body.getLong("amountCents"),
                        body.getString("remark"))
                .map(B2b2cJson::depositOperateResult);
    }

    private Future<JsonObject> merchantGetDeposit(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.FINANCE_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return depositService.getDepositSummaryAndLogs(
                        B2b2cHttpSupport.merchantScope(principal), principal.merchantId(), page, pageSize)
                .map(B2b2cJson::depositSummary);
    }

    private Future<JsonObject> merchantListShopCategories(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        return shopCategoryService.listTree(B2b2cHttpSupport.merchantScope(principal), principal.merchantId(), false)
                .map(B2b2cJson::shopCategoryTree);
    }

    private Future<JsonObject> merchantCreateShopCategory(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        Long parentId = B2b2cHttpSupport.parseOptionalNonNegativeId(body.getString("parentId"), "parentId");
        int sortOrder = body.getInteger("sortOrder", 0);
        return shopCategoryService.createCategory(
                        B2b2cHttpSupport.merchantScope(principal), principal.merchantId(), parentId,
                        body.getString("name"), sortOrder)
                .map(B2b2cJson::shopCategory);
    }

    private Future<JsonObject> merchantUpdateShopCategory(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long categoryId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        int sortOrder = body.getInteger("sortOrder", 0);
        long version = body.getLong("version");
        return shopCategoryService.updateCategory(
                        B2b2cHttpSupport.merchantScope(principal), principal.merchantId(), categoryId,
                        body.getString("name"), sortOrder, body.getString("status"), version)
                .map(B2b2cJson::shopCategory);
    }

    private Future<JsonObject> merchantBindSpuShopCategories(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long spuId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("id"));
        List<Long> categoryIds = B2b2cHttpSupport.parseRequiredIdList(
                B2b2cHttpSupport.body(ctx), "merchantCategoryIds");
        return shopCategoryService.bindSpuCategories(
                        B2b2cHttpSupport.merchantScope(principal), principal.merchantId(), spuId, categoryIds)
                .map(B2b2cJson::shopCategoryTree);
    }

    private Future<JsonObject> b2b2cListShopCategories(RoutingContext ctx) {
        long merchantId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("merchantId"));
        return shopCategoryService.listTree(
                        MallScope.system(B2b2cHttpSupport.resolveTenant(ctx, null)), merchantId, true)
                .map(B2b2cJson::shopCategoryTree);
    }

    private Future<JsonObject> merchantListReviews(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        Object spuRaw = params.get("spuId");
        Long spuId = spuRaw == null ? null : (spuRaw instanceof Number n ? n.longValue()
                : B2b2cHttpSupport.parseOptionalId(String.valueOf(spuRaw), "spuId"));
        Object statusRaw = params.get("status");
        ReviewStatus status = B2b2cHttpSupport.parseEnum(
                statusRaw == null ? null : String.valueOf(statusRaw), ReviewStatus.class, "status", null);
        Integer rating = params.get("rating") == null ? null : ((Number) params.get("rating")).intValue();
        Boolean replied = parseOptionalBooleanValue(params.get("replied"), "replied");
        java.time.Instant from = parseOptionalQueryInstantValue(params.get("from"), "from");
        java.time.Instant to = parseOptionalQueryInstantValue(params.get("to"), "to");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return productReviewService.listAdminReviews(
                        B2b2cHttpSupport.merchantScope(principal), spuId, principal.merchantId(), status,
                        rating, replied, from, to, page, pageSize)
                .map(MallCoreJson::productReviewPage);
    }

    private static Boolean parseOptionalBooleanValue(Object raw, String field) {
        if (raw == null) return null;
        if (raw instanceof Boolean b) return b;
        String text = String.valueOf(raw).strip();
        if (text.isEmpty()) return null;
        if ("true".equalsIgnoreCase(text)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(text)) return Boolean.FALSE;
        throw new MallException(MallErrorCode.INVALID_ARGUMENT, field, "Invalid boolean for " + field + ": " + raw);
    }

    private static java.time.Instant parseOptionalQueryInstantValue(Object raw, String field) {
        if (raw == null) return null;
        if (raw instanceof java.time.Instant inst) return inst;
        String text = String.valueOf(raw).strip();
        if (text.isEmpty()) return null;
        try {
            return java.time.Instant.parse(text);
        } catch (RuntimeException bad) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, field,
                    "Invalid UTC timestamp for " + field + ": " + raw);
        }
    }

    private Future<JsonObject> merchantReplyReview(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        String reviewNo = ctx.pathParam("reviewNo");
        String reply = B2b2cHttpSupport.body(ctx).getString("reply");
        return productReviewService.replyReview(B2b2cHttpSupport.merchantScope(principal), reviewNo, reply)
                .map(MallCoreJson::productReview);
    }

    private Future<JsonObject> merchantBindSpuGuarantees(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long spuId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("id"));
        List<Long> guaranteeIds = B2b2cHttpSupport.parseRequiredIdList(B2b2cHttpSupport.body(ctx), "guaranteeIds");
        return guaranteeCatalogService.bindSpuGuarantees(
                        B2b2cHttpSupport.merchantScope(principal), spuId, guaranteeIds)
                .map(B2b2cJson::adminSpuDetail);
    }

    private Future<JsonObject> b2b2cListShopSpus(RoutingContext ctx) {
        long merchantId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("merchantId"));
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        Long merchantCategoryId = B2b2cHttpSupport.parseOptionalId(
                (String) params.get("merchantCategoryId"), "merchantCategoryId");
        String keyword = (String) params.get("keyword");
        SpuSortOrder sortOrder = B2b2cHttpSupport.parseEnum(
                (String) params.get("sort"), SpuSortOrder.class, "sort", SpuSortOrder.NEWEST);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return shopCategoryService.listPublicShopSpus(
                        MallScope.system(B2b2cHttpSupport.resolveTenant(ctx, null)),
                        merchantId, merchantCategoryId, keyword, sortOrder, page, pageSize)
                .map(B2b2cJson::spuPage);
    }

    private MallScope mediaScope(RoutingContext ctx) {
        return B2b2cHttpSupport.merchantScope(B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES));
    }

    private Future<JsonObject> merchantListMediaLibrary(RoutingContext ctx) {
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        return mediaService.library(mediaScope(ctx), (String) params.get("keyword"), (String) params.get("category"),
                ((Number) params.getOrDefault("page", 1)).intValue());
    }

    private Future<JsonObject> merchantPresignMedia(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return mediaService.presignUpload(
                        B2b2cHttpSupport.merchantScope(principal),
                        MediaOwnerType.MERCHANT,
                        principal.merchantId(),
                        body.getString("fileName"),
                        body.getString("contentType"),
                        body.getLong("sizeBytes"),
                        body.getString("bizFolder"))
                .map(B2b2cJson::presignedUpload);
    }

    private Future<JsonObject> merchantConfirmMedia(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return mediaService.confirmPresignedUpload(
                        B2b2cHttpSupport.merchantScope(principal),
                        MediaOwnerType.MERCHANT,
                        principal.merchantId(),
                        body.getString("objectKey"),
                        body.getString("fileName"))
                .map(B2b2cJson::mediaAsset);
    }
}
