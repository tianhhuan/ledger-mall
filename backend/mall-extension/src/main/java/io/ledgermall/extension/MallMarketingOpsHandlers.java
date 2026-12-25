package io.ledgermall.extension;

import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.core.command.CreateCouponTemplateCommand;
import io.ledgermall.core.command.ListCouponTemplatesQuery;
import io.ledgermall.core.command.PlaceOrderCommand;
import io.ledgermall.core.model.AnalyticsModels;
import io.ledgermall.core.model.CouponDiscountType;
import io.ledgermall.core.model.CouponTemplateStatus;
import io.ledgermall.core.model.GroupBuyActivityStatus;
import io.ledgermall.core.model.GroupBuyGroupStatus;
import io.ledgermall.core.model.GroupBuyItemStatus;
import io.ledgermall.core.model.GroupBuyParticipantStatus;
import io.ledgermall.core.model.OpsConfigModels.OpsSlotType;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.SeckillActivityStatus;
import io.ledgermall.core.model.SeckillItemStatus;
import io.ledgermall.core.model.UserCouponStatus;
import io.ledgermall.core.service.CouponService;
import io.ledgermall.core.service.DistributionService;
import io.ledgermall.core.service.GroupBuyService;
import io.ledgermall.core.service.MallAnalyticsService;
import io.ledgermall.core.service.MallCoreJson;
import io.ledgermall.core.service.OpsConfigService;
import io.ledgermall.core.service.SeckillService;
import io.ledgermall.core.spi.PromoAllocationStrategy.FundingParty;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class MallMarketingOpsHandlers {
    private final CouponService couponService;
    private final MallOpsReconcileService opsReconcileService;
    private final MallChannelOpsService channelOpsService;
    private final MallPaymentCompensatorService compensatorService;
    private final MallAnalyticsService analyticsService;
    private final SeckillService seckillService;
    private final GroupBuyService groupBuyService;
    private final DistributionService distributionService;
    private final OpsConfigService opsConfigService;
    private final MallMetricsService metricsService;
    private final MallOutboxOpsService outboxOpsService;
    private final MallCaptchaService captchaService;
    private final MallRiskService riskService;
    private final MallRealmAuthenticator authenticator;

    MallMarketingOpsHandlers(CouponService couponService,
                             MallOpsReconcileService opsReconcileService,
                             MallChannelOpsService channelOpsService,
                             MallPaymentCompensatorService compensatorService,
                             MallAnalyticsService analyticsService,
                             SeckillService seckillService,
                             GroupBuyService groupBuyService,
                             DistributionService distributionService,
                             OpsConfigService opsConfigService,
                             MallMetricsService metricsService,
                             MallOutboxOpsService outboxOpsService,
                             MallCaptchaService captchaService,
                             MallRiskService riskService,
                             MallRealmAuthenticator authenticator) {
        this.couponService = Objects.requireNonNull(couponService, "couponService");
        this.opsReconcileService = Objects.requireNonNull(opsReconcileService, "opsReconcileService");
        this.channelOpsService = Objects.requireNonNull(channelOpsService, "channelOpsService");
        this.compensatorService = Objects.requireNonNull(compensatorService, "compensatorService");
        this.analyticsService = Objects.requireNonNull(analyticsService, "analyticsService");
        this.seckillService = Objects.requireNonNull(seckillService, "seckillService");
        this.groupBuyService = Objects.requireNonNull(groupBuyService, "groupBuyService");
        this.distributionService = Objects.requireNonNull(distributionService, "distributionService");
        this.opsConfigService = Objects.requireNonNull(opsConfigService, "opsConfigService");
        this.metricsService = Objects.requireNonNull(metricsService, "metricsService");
        this.outboxOpsService = Objects.requireNonNull(outboxOpsService, "outboxOpsService");
        this.captchaService = Objects.requireNonNull(captchaService, "captchaService");
        this.riskService = Objects.requireNonNull(riskService, "riskService");
        this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallAdminCreateCouponTemplate", this::adminCreateCouponTemplate),
                Map.entry("mallAdminListCouponTemplates", this::adminListCouponTemplates),
                Map.entry("mallListCouponTemplates", this::listCouponTemplates),
                Map.entry("mallClaimCoupon", this::claimCoupon),
                Map.entry("mallListMyCoupons", this::listMyCoupons),
                Map.entry("mallAdminListOpsReconcileLogs", this::adminListOpsReconcileLogs),
                Map.entry("mallAdminTriggerOpsReconcile", this::adminTriggerOpsReconcile),
                Map.entry("mallListPaymentChannels", this::listPaymentChannels),
                Map.entry("mallAdminListPaymentChannels", this::adminListPaymentChannels),
                Map.entry("mallAdminUpdatePaymentChannel", this::adminUpdatePaymentChannel),
                Map.entry("mallAdminListPaymentCallbacks", this::adminListPaymentCallbacks),
                Map.entry("mallAdminTriggerPaymentCompensate", this::adminTriggerPaymentCompensate),
                Map.entry("mallAdminReconcileChannelBill", this::adminReconcileChannelBill),
                Map.entry("mallAdminListChannelBills", this::adminListChannelBills),
                Map.entry("mallAdminListChannelBillItems", this::adminListChannelBillItems),
                Map.entry("mallAdminGetFinancialOverview", this::adminGetFinancialOverview),
                Map.entry("mallAdminListProductSales", this::adminListProductSales),
                Map.entry("mallRecordAnalyticsEvent", this::recordAnalyticsEvent),
                Map.entry("mallAdminGetAnalyticsReport", this::adminGetAnalyticsReport),
                Map.entry("mallAdminRecomputeAnalytics", this::adminRecomputeAnalytics),
                Map.entry("mallAdminExportOrdersCsv", this::adminExportOrdersCsv),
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
                Map.entry("mallListStoreGroupBuyActivities", this::listStoreGroupBuyActivities),
                Map.entry("mallGetStoreGroupBuyActivity", this::getStoreGroupBuyActivity),
                Map.entry("mallGetGroupBuyGroup", this::getGroupBuyGroup),
                Map.entry("mallListStoreGroupBuyGroups", this::listStoreGroupBuyGroups),
                Map.entry("mallGetGroupBuyGroupShare", this::getGroupBuyGroupShare),
                Map.entry("mallListMyGroupBuys", this::listMyGroupBuys),
                Map.entry("mallPlaceGroupBuyOrder", this::placeGroupBuyOrder),
                Map.entry("mallAdminListGroupBuyActivities", this::adminListGroupBuyActivities),
                Map.entry("mallAdminCreateGroupBuyActivity", this::adminCreateGroupBuyActivity),
                Map.entry("mallAdminUpdateGroupBuyActivity", this::adminUpdateGroupBuyActivity),
                Map.entry("mallAdminUpsertGroupBuyItem", this::adminUpsertGroupBuyItem),
                Map.entry("mallAdminListGroupBuyGroups", this::adminListGroupBuyGroups),
                Map.entry("mallAdminGetDistributionConfig", this::adminGetDistributionConfig),
                Map.entry("mallAdminUpdateDistributionConfig", this::adminUpdateDistributionConfig),
                Map.entry("mallAdminListDistributors", this::adminListDistributors),
                Map.entry("mallAdminListDistributionOrders", this::adminListDistributionOrders),
                Map.entry("mallAdminListOpsSlots", this::adminListOpsSlots),
                Map.entry("mallAdminCreateOpsSlot", this::adminCreateOpsSlot),
                Map.entry("mallAdminUpdateOpsSlot", this::adminUpdateOpsSlot),
                Map.entry("mallAdminDeleteOpsSlot", this::adminDeleteOpsSlot),
                Map.entry("mallAdminListAgreements", this::adminListAgreements),
                Map.entry("mallAdminUpsertAgreement", this::adminUpsertAgreement),
                Map.entry("mallAdminGetOpsHealthSummary", this::adminGetOpsHealthSummary),
                Map.entry("mallAdminListOutboxEvents", this::adminListOutboxEvents),
                Map.entry("mallAdminRetryOutboxEvent", this::adminRetryOutboxEvent),
                Map.entry("mallAdminBatchRetryOutboxEvents", this::adminBatchRetryOutboxEvents));
    }

    private Future<JsonObject> adminCreateCouponTemplate(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        Long merchantId = MallHttpSupport.parseOptionalNonNegativeId(body.getString("merchantId"), "merchantId");
        CouponDiscountType discountType = MallHttpSupport.requireEnum(
                body.getString("discountType"), CouponDiscountType.class, "discountType");
        FundingParty fundingParty = MallHttpSupport.requireEnum(
                body.getString("fundingParty"), FundingParty.class, "fundingParty");
        int platformShareBps = body.getInteger("platformShareBps");
        long thresholdCents = body.getLong("thresholdCents", 0L);
        long discountValue = body.getLong("discountValue");
        long maxDiscountCents = body.getLong("maxDiscountCents", 0L);
        int totalQuota = body.getInteger("totalQuota");
        int perMemberLimit = body.getInteger("perMemberLimit", 1);
        Instant validFrom = MallHttpSupport.parseInstant(body.getString("validFrom"), "validFrom");
        Instant validTo = MallHttpSupport.parseInstant(body.getString("validTo"), "validTo");
        return couponService.createTemplate(MallHttpSupport.adminScope(principal), new CreateCouponTemplateCommand(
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
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = MallHttpSupport.parseOptionalNonNegativeId(
                (String) params.get("merchantId"), "merchantId");
        CouponTemplateStatus status = MallHttpSupport.parseEnum(
                (String) params.get("status"), CouponTemplateStatus.class, "status", null);
        return couponService.listAdminTemplates(MallHttpSupport.adminScope(principal),
                new ListCouponTemplatesQuery(merchantId, status, page, pageSize)).map(MallJson::couponTemplatePage);
    }

    private Future<JsonObject> listCouponTemplates(RoutingContext ctx) {
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = MallHttpSupport.parseOptionalNonNegativeId(
                (String) params.get("merchantId"), "merchantId");
        return couponService.listStoreTemplates(MallHttpSupport.storefrontScope(ctx), merchantId, page, pageSize)
                .map(MallJson::couponTemplatePage);
    }

    private Future<JsonObject> claimCoupon(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        long templateId = MallHttpSupport.parsePositiveId(ctx.pathParam("templateId"));
        return couponService.claimCoupon(MallHttpSupport.memberScope(principal), principal.id(), templateId)
                .map(MallJson::userCoupon);
    }

    private Future<JsonObject> listMyCoupons(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        UserCouponStatus status = MallHttpSupport.parseEnum(
                (String) params.get("status"), UserCouponStatus.class, "status", null);
        return couponService.listMemberCoupons(MallHttpSupport.memberScope(principal), principal.id(), status)
                .map(MallJson::userCouponList);
    }

    private Future<JsonObject> adminListOpsReconcileLogs(RoutingContext ctx) {
        MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return opsReconcileService.listLogs(page, pageSize).map(MallJson::reconcileLogPage);
    }

    private Future<JsonObject> adminTriggerOpsReconcile(RoutingContext ctx) {
        MallHttpSupport.requireAdminPrincipal(ctx);
        return opsReconcileService.triggerManual().map(MallJson::reconcileLog);
    }

    private Future<JsonObject> listPaymentChannels(RoutingContext ctx) {
        return channelOpsService.listPublicChannels(MallHttpSupport.resolveTenant(ctx, ctx.get("principal")))
                .map(MallJson::publicPaymentChannelList);
    }

    private Future<JsonObject> adminListPaymentChannels(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        return channelOpsService.listAdminChannels(MallHttpSupport.resolveTenant(ctx, principal))
                .map(MallJson::adminPaymentChannelList);
    }

    private Future<JsonObject> adminUpdatePaymentChannel(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String channelCode = ctx.pathParam("channelCode");
        JsonObject body = MallHttpSupport.body(ctx);
        boolean enabled = body.getBoolean("enabled");
        String remark = body.getString("remark");
        return channelOpsService.updateChannelEnabled(
                MallHttpSupport.resolveTenant(ctx, principal), channelCode, enabled, remark, principal.id())
                .map(MallJson::adminPaymentChannel);
    }

    private Future<JsonObject> adminListPaymentCallbacks(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String channelCode = (String) params.get("channelCode");
        String verifyStatus = (String) params.get("verifyStatus");
        String bizNo = (String) params.get("bizNo");
        return channelOpsService.listCallbackLogs(
                MallHttpSupport.resolveTenant(ctx, principal), channelCode, verifyStatus, bizNo, page, pageSize)
                .map(MallJson::callbackLogPage);
    }

    private Future<JsonObject> adminTriggerPaymentCompensate(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        return compensatorService.triggerManual(MallHttpSupport.adminScope(ctx, principal))
                .map(MallJson::compensateResult);
    }

    private Future<JsonObject> adminReconcileChannelBill(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        return channelOpsService.reconcileChannelBill(
                        MallHttpSupport.adminScope(ctx, principal),
                        body.getString("channelCode"),
                        body.getString("billDate"),
                        body.getString("billType"))
                .map(MallJson::channelBillBatch);
    }

    private Future<JsonObject> adminListChannelBills(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String channelCode = (String) params.get("channelCode");
        return channelOpsService.listBillBatches(
                        MallHttpSupport.resolveTenant(ctx, principal), channelCode, page, pageSize)
                .map(MallJson::channelBillBatchPage);
    }

    private Future<JsonObject> adminListChannelBillItems(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String batchNo = ctx.pathParam("batchNo");
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String reconcileStatus = (String) params.get("reconcileStatus");
        return channelOpsService.listBillItems(
                MallHttpSupport.resolveTenant(ctx, principal), batchNo, reconcileStatus, page, pageSize)
                .map(MallJson::channelBillItemPage);
    }

    private Future<JsonObject> adminGetFinancialOverview(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        Instant from = MallHttpSupport.parseOptionalInstant((String) params.get("from"), "from");
        Instant to = MallHttpSupport.parseOptionalInstant((String) params.get("to"), "to");
        Long merchantId = MallHttpSupport.parseOptionalId((String) params.get("merchantId"), "merchantId");
        return analyticsService.getFinancialOverview(MallHttpSupport.adminScope(principal), from, to, merchantId)
                .map(MallCoreJson::financialOverview);
    }

    private Future<JsonObject> adminListProductSales(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        Instant from = MallHttpSupport.parseOptionalInstant((String) params.get("from"), "from");
        Instant to = MallHttpSupport.parseOptionalInstant((String) params.get("to"), "to");
        Long merchantId = MallHttpSupport.parseOptionalId((String) params.get("merchantId"), "merchantId");
        int limit = ((Number) params.getOrDefault("limit", 10)).intValue();
        return analyticsService.listProductSalesRank(MallHttpSupport.adminScope(principal), from, to, merchantId, limit)
                .map(MallCoreJson::productSalesRankResponse);
    }

    private Future<JsonObject> recordAnalyticsEvent(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        Long memberId = principal instanceof MallPrincipal mallPrincipal ? mallPrincipal.id() : null;
        if (memberId == null) {
            String header = ctx.request().getHeader("Authorization");
            if (header != null && header.length() > 7 && header.regionMatches(true, 0, "Bearer ", 0, 7)) {
                String token = header.substring(7).strip();
                if (!token.isEmpty()) {
                    return authenticator.authenticate(ctx, token)
                            .map(auth -> auth instanceof MallPrincipal mp ? mp.id() : null)
                            .otherwise(err -> null)
                            .compose(id -> recordAnalyticsEventWithMember(ctx, id));
                }
            }
        }
        return recordAnalyticsEventWithMember(ctx, memberId);
    }

    private Future<JsonObject> recordAnalyticsEventWithMember(RoutingContext ctx, Long memberId) {
        JsonObject body = MallHttpSupport.body(ctx);
        String eventId = body.getString("eventId");
        AnalyticsModels.ClientEventType eventType = MallHttpSupport.requireEnum(
                body.getString("eventType"), AnalyticsModels.ClientEventType.class, "eventType");
        String visitorId = body.getString("visitorId");
        Long spuId = MallHttpSupport.parseOptionalId(body.getString("spuId"), "spuId");
        Long skuId = MallHttpSupport.parseOptionalId(body.getString("skuId"), "skuId");
        Instant occurredAt = MallHttpSupport.parseOptionalInstant(body.getString("occurredAt"), "occurredAt");
        return analyticsService.recordAnalyticsEvent(
                        MallHttpSupport.storefrontScope(ctx), memberId,
                        new AnalyticsModels.RecordEventCommand(
                                eventId, eventType, visitorId, spuId, skuId, occurredAt))
                .map(MallCoreJson::analyticsEventResult);
    }

    private Future<JsonObject> adminGetAnalyticsReport(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        Instant from = MallHttpSupport.parseOptionalInstant((String) params.get("from"), "from");
        Instant to = MallHttpSupport.parseOptionalInstant((String) params.get("to"), "to");
        Long merchantId = MallHttpSupport.parseOptionalId((String) params.get("merchantId"), "merchantId");
        return analyticsService.getAnalyticsReport(
                        MallHttpSupport.adminScope(ctx, principal), from, to, merchantId)
                .map(MallCoreJson::analyticsReport);
    }

    private Future<JsonObject> adminRecomputeAnalytics(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        Instant from = MallHttpSupport.parseOptionalInstant(body.getString("from"), "from");
        Instant to = MallHttpSupport.parseOptionalInstant(body.getString("to"), "to");
        Long merchantId = MallHttpSupport.parseOptionalId(body.getString("merchantId"), "merchantId");
        return analyticsService.recomputeAnalyticsDaily(
                        MallHttpSupport.adminScope(ctx, principal), from, to, merchantId)
                .map(MallCoreJson::analyticsRecomputeResult);
    }

    private Future<Void> adminExportOrdersCsv(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        OrderStatus status = MallHttpSupport.parseEnum(
                (String) params.get("status"), OrderStatus.class, "status", null);
        Long merchantId = MallHttpSupport.parseOptionalId((String) params.get("merchantId"), "merchantId");
        Instant from = MallHttpSupport.parseOptionalInstant((String) params.get("from"), "from");
        Instant to = MallHttpSupport.parseOptionalInstant((String) params.get("to"), "to");
        boolean bom = !Boolean.FALSE.equals(params.get("bom"));
        return analyticsService.exportOrderItemsCsv(
                MallHttpSupport.adminScope(principal), status, merchantId, from, to, bom, ctx.response());
    }

    private Future<JsonObject> listStoreSeckillActivities(RoutingContext ctx) {
        return seckillService.listStoreActivities(MallHttpSupport.storefrontScope(ctx))
                .map(MallCoreJson::seckillActivityList);
    }

    private Future<JsonObject> getStoreSeckillActivity(RoutingContext ctx) {
        long activityId = MallHttpSupport.parsePositiveId(ctx.pathParam("activityId"));
        return seckillService.getStoreActivity(MallHttpSupport.storefrontScope(ctx), activityId)
                .map(MallCoreJson::seckillActivityDetail);
    }

    private Future<JsonObject> placeSeckillOrder(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        long activityId = MallHttpSupport.parsePositiveIdFromField(body.getString("activityId"), "activityId");
        long skuId = MallHttpSupport.parsePositiveIdFromField(body.getString("skuId"), "skuId");
        int quantity = body.getInteger("quantity");
        Long addressId = MallHttpSupport.parseOptionalId(body.getString("addressId"), "addressId");
        var baseCmd = new PlaceOrderCommand(
                body.getString("idempotencyKey"),
                List.of(),
                false,
                body.getString("couponNo"),
                MallHttpSupport.parseOptionalStringList(body, "couponNos"),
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
        String captchaId = body.getString("captchaId");
        String captchaCode = body.getString("captchaCode");
        var scope = MallHttpSupport.memberScope(principal);
        return riskService.getConfig(scope.tenantId())
                .compose(cfg -> {
                    if (cfg.seckillCaptchaEnabled() || (captchaId != null && !captchaId.isBlank())) {
                        return captchaService.requireValidCaptcha(captchaId, captchaCode);
                    }
                    return Future.succeededFuture();
                })
                .compose(ignored -> seckillService.placeSeckillOrder(scope, principal.id(),
                        activityId, skuId, quantity, baseCmd))
                .map(MallJson::placeOrderResult);
    }

    private Future<JsonObject> adminListSeckillActivities(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = MallHttpSupport.parseOptionalNonNegativeId(
                (String) params.get("merchantId"), "merchantId");
        SeckillActivityStatus status = MallHttpSupport.parseEnum((String) params.get("status"),
                SeckillActivityStatus.class, "status", null);
        return seckillService.listAdminActivities(
                        MallHttpSupport.adminScope(ctx, principal), merchantId, status, page, pageSize)
                .map(MallCoreJson::seckillActivityPage);
    }

    private Future<JsonObject> adminCreateSeckillActivity(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        Long merchantId = MallHttpSupport.parseOptionalNonNegativeId(body.getString("merchantId"), "merchantId");
        Instant startAt = MallHttpSupport.parseInstant(body.getString("startAt"), "startAt");
        Instant endAt = MallHttpSupport.parseInstant(body.getString("endAt"), "endAt");
        SeckillActivityStatus status = MallHttpSupport.parseEnum(body.getString("status"),
                SeckillActivityStatus.class, "status", SeckillActivityStatus.ACTIVE);
        return seckillService.createActivity(MallHttpSupport.adminScope(ctx, principal), merchantId,
                        body.getString("title"), startAt, endAt, status)
                .map(MallCoreJson::seckillActivityDetail);
    }

    private Future<JsonObject> adminUpdateSeckillActivity(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long activityId = MallHttpSupport.parsePositiveId(ctx.pathParam("activityId"));
        JsonObject body = MallHttpSupport.body(ctx);
        Instant startAt = MallHttpSupport.parseOptionalInstant(body.getString("startAt"), "startAt");
        Instant endAt = MallHttpSupport.parseOptionalInstant(body.getString("endAt"), "endAt");
        SeckillActivityStatus status = MallHttpSupport.parseEnum(body.getString("status"),
                SeckillActivityStatus.class, "status", null);
        long version = body.getLong("version");
        return seckillService.updateActivity(MallHttpSupport.adminScope(ctx, principal), activityId,
                        body.getString("title"), startAt, endAt, status, version)
                .map(MallCoreJson::seckillActivityDetail);
    }

    private Future<JsonObject> adminUpsertSeckillItem(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long activityId = MallHttpSupport.parsePositiveId(ctx.pathParam("activityId"));
        JsonObject body = MallHttpSupport.body(ctx);
        long skuId = MallHttpSupport.parsePositiveIdFromField(body.getString("skuId"), "skuId");
        long seckillPriceCents = body.getLong("seckillPriceCents");
        int totalStock = body.getInteger("totalStock");
        int onceLimit = body.getInteger("onceLimit");
        int userTotalLimit = body.getInteger("userTotalLimit");
        int sortOrder = body.getInteger("sortOrder", 0);
        SeckillItemStatus status = MallHttpSupport.parseEnum(body.getString("status"),
                SeckillItemStatus.class, "status", SeckillItemStatus.ACTIVE);
        return seckillService.upsertItem(MallHttpSupport.adminScope(ctx, principal), activityId, skuId,
                        seckillPriceCents, totalStock, onceLimit, userTotalLimit, sortOrder, status)
                .map(MallCoreJson::seckillItem);
    }

    private Future<JsonObject> listStoreGroupBuyActivities(RoutingContext ctx) {
        return groupBuyService.listStoreActivities(MallHttpSupport.storefrontScope(ctx))
                .map(MallCoreJson::groupBuyActivityList);
    }

    private Future<JsonObject> getStoreGroupBuyActivity(RoutingContext ctx) {
        long activityId = MallHttpSupport.parsePositiveId(ctx.pathParam("activityId"));
        return groupBuyService.getStoreActivity(MallHttpSupport.storefrontScope(ctx), activityId)
                .map(MallCoreJson::groupBuyActivityDetail);
    }

    private Future<JsonObject> getGroupBuyGroup(RoutingContext ctx) {
        String groupNo = ctx.pathParam("groupNo");
        return groupBuyService.getGroup(MallHttpSupport.storefrontScope(ctx), groupNo)
                .map(MallCoreJson::groupBuyGroupDetail);
    }

    private Future<JsonObject> listStoreGroupBuyGroups(RoutingContext ctx) {
        long activityId = MallHttpSupport.parsePositiveId(ctx.pathParam("activityId"));
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        Long itemId = MallHttpSupport.parseOptionalId((String) params.get("itemId"), "itemId");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return groupBuyService.listPendingGroups(
                        MallHttpSupport.storefrontScope(ctx), activityId, itemId, page, pageSize)
                .map(result -> MallCoreJson.groupBuyPendingGroupPage(result, Instant.now()));
    }

    private Future<JsonObject> getGroupBuyGroupShare(RoutingContext ctx) {
        String groupNo = ctx.pathParam("groupNo");
        return groupBuyService.getGroupShare(MallHttpSupport.storefrontScope(ctx), groupNo)
                .map(MallCoreJson::groupBuyShare);
    }

    private Future<JsonObject> listMyGroupBuys(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        GroupBuyParticipantStatus status = MallHttpSupport.parseEnum((String) params.get("status"),
                GroupBuyParticipantStatus.class, "status", null);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return groupBuyService.listMyGroupBuys(
                        MallHttpSupport.memberScope(principal), principal.id(), status, page, pageSize)
                .map(result -> MallCoreJson.groupBuyMinePage(result, Instant.now()));
    }

    private Future<JsonObject> placeGroupBuyOrder(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        long itemId = MallHttpSupport.parsePositiveIdFromField(body.getString("itemId"), "itemId");
        Long groupId = MallHttpSupport.parseOptionalId(body.getString("groupId"), "groupId");
        int quantity = body.getInteger("quantity");
        Long addressId = MallHttpSupport.parseOptionalId(body.getString("addressId"), "addressId");
        var baseCmd = new PlaceOrderCommand(
                body.getString("idempotencyKey"),
                List.of(),
                false,
                body.getString("couponNo"),
                MallHttpSupport.parseOptionalStringList(body, "couponNos"),
                body.getLong("pointsToUse", 0L),
                null,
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
        return groupBuyService.placeGroupBuyOrder(
                        MallHttpSupport.memberScope(principal), principal.id(), itemId, groupId, quantity, baseCmd)
                .map(result -> new JsonObject()
                        .put("group", MallCoreJson.groupBuyGroup(result.group()))
                        .put("participant", MallCoreJson.groupBuyParticipant(result.participant()))
                        .put("order", MallJson.placeOrderResult(result.order())));
    }

    private Future<JsonObject> adminListGroupBuyActivities(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = MallHttpSupport.parseOptionalNonNegativeId(
                (String) params.get("merchantId"), "merchantId");
        GroupBuyActivityStatus status = MallHttpSupport.parseEnum((String) params.get("status"),
                GroupBuyActivityStatus.class, "status", null);
        return groupBuyService.listAdminActivities(
                        MallHttpSupport.adminScope(ctx, principal), merchantId, status, page, pageSize)
                .map(MallCoreJson::groupBuyActivityPage);
    }

    private Future<JsonObject> adminCreateGroupBuyActivity(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        Long merchantId = MallHttpSupport.parseOptionalNonNegativeId(body.getString("merchantId"), "merchantId");
        Instant startAt = MallHttpSupport.parseInstant(body.getString("startAt"), "startAt");
        Instant endAt = MallHttpSupport.parseInstant(body.getString("endAt"), "endAt");
        Boolean buyerEntryEnabled = body.containsKey("buyerEntryEnabled")
                ? body.getBoolean("buyerEntryEnabled") : null;
        GroupBuyActivityStatus status = MallHttpSupport.parseEnum(body.getString("status"),
                GroupBuyActivityStatus.class, "status", null);
        return groupBuyService.createActivity(MallHttpSupport.adminScope(ctx, principal), merchantId,
                        body.getString("title"), startAt, endAt, buyerEntryEnabled, status)
                .map(MallCoreJson::groupBuyActivityDetail);
    }

    private Future<JsonObject> adminUpdateGroupBuyActivity(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long activityId = MallHttpSupport.parsePositiveId(ctx.pathParam("activityId"));
        JsonObject body = MallHttpSupport.body(ctx);
        Instant startAt = MallHttpSupport.parseOptionalInstant(body.getString("startAt"), "startAt");
        Instant endAt = MallHttpSupport.parseOptionalInstant(body.getString("endAt"), "endAt");
        Boolean buyerEntryEnabled = body.containsKey("buyerEntryEnabled")
                ? body.getBoolean("buyerEntryEnabled") : null;
        GroupBuyActivityStatus status = MallHttpSupport.parseEnum(body.getString("status"),
                GroupBuyActivityStatus.class, "status", null);
        long version = body.getLong("version");
        return groupBuyService.updateActivity(MallHttpSupport.adminScope(ctx, principal), activityId,
                        body.getString("title"), startAt, endAt, buyerEntryEnabled, status, version)
                .map(MallCoreJson::groupBuyActivityDetail);
    }

    private Future<JsonObject> adminUpsertGroupBuyItem(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long activityId = MallHttpSupport.parsePositiveId(ctx.pathParam("activityId"));
        JsonObject body = MallHttpSupport.body(ctx);
        long skuId = MallHttpSupport.parsePositiveIdFromField(body.getString("skuId"), "skuId");
        long groupPriceCents = body.getLong("groupPriceCents");
        int groupSize = body.getInteger("groupSize");
        int totalStock = body.getInteger("totalStock");
        int purchaseLimit = body.getInteger("purchaseLimit");
        int groupValidMinutes = body.getInteger("groupValidMinutes");
        int sortOrder = body.getInteger("sortOrder", 0);
        GroupBuyItemStatus status = MallHttpSupport.parseEnum(body.getString("status"),
                GroupBuyItemStatus.class, "status", GroupBuyItemStatus.ACTIVE);
        return groupBuyService.upsertItem(MallHttpSupport.adminScope(ctx, principal), activityId, skuId,
                        groupPriceCents, groupSize, totalStock, purchaseLimit, groupValidMinutes,
                        sortOrder, status)
                .map(MallCoreJson::groupBuyItem);
    }

    private Future<JsonObject> adminListGroupBuyGroups(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = MallHttpSupport.parseOptionalNonNegativeId(
                (String) params.get("merchantId"), "merchantId");
        Long activityId = MallHttpSupport.parseOptionalId((String) params.get("activityId"), "activityId");
        GroupBuyGroupStatus status = MallHttpSupport.parseEnum((String) params.get("status"),
                GroupBuyGroupStatus.class, "status", null);
        return groupBuyService.listAdminGroupRecords(
                        MallHttpSupport.adminScope(ctx, principal), merchantId, activityId,
                        status, page, pageSize)
                .map(result -> MallCoreJson.groupBuyGroupRecordPage(result, Instant.now()));
    }

    private Future<JsonObject> bindDistributorReferrer(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        String inviteCode = body.getString("inviteCode");
        Long referrerMemberId = MallHttpSupport.parseOptionalId(
                body.getString("referrerMemberId"), "referrerMemberId");
        return distributionService.bindReferrer(
                        MallHttpSupport.memberScope(principal), principal.id(), inviteCode, referrerMemberId)
                .map(MallCoreJson::distributorProfile);
    }

    private Future<JsonObject> getMyDistributionProfile(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        return distributionService.getOrCreateProfile(MallHttpSupport.memberScope(principal), principal.id())
                .map(MallCoreJson::distributorProfile);
    }

    private Future<JsonObject> listMyDistributionOrders(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        String status = (String) params.get("status");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return distributionService.listMyOrders(
                        MallHttpSupport.memberScope(principal), principal.id(), status, page, pageSize)
                .map(MallCoreJson::distributionOrderPage);
    }

    private Future<JsonObject> adminGetDistributionConfig(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        return distributionService.getConfig(MallHttpSupport.adminScope(ctx, principal))
                .map(MallCoreJson::distributionConfig);
    }

    private Future<JsonObject> adminUpdateDistributionConfig(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        boolean enabled = body.getBoolean("enabled");
        int level1Bps = body.getInteger("level1Bps");
        int level2Bps = body.getInteger("level2Bps");
        int freezeDays = body.getInteger("freezeDays");
        return distributionService.updateConfig(
                        MallHttpSupport.adminScope(ctx, principal), enabled, level1Bps, level2Bps, freezeDays)
                .map(MallCoreJson::distributionConfig);
    }

    private Future<JsonObject> adminListDistributors(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        Long memberId = MallHttpSupport.parseOptionalId((String) params.get("memberId"), "memberId");
        String status = (String) params.get("status");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return distributionService.listAdminDistributors(
                        MallHttpSupport.adminScope(ctx, principal), memberId, status, page, pageSize)
                .map(MallCoreJson::distributorPage);
    }

    private Future<JsonObject> adminListDistributionOrders(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        String orderNo = (String) params.get("orderNo");
        Long beneficiaryMemberId = MallHttpSupport.parseOptionalId(
                (String) params.get("beneficiaryMemberId"), "beneficiaryMemberId");
        String status = (String) params.get("status");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return distributionService.listAdminOrders(
                        MallHttpSupport.adminScope(ctx, principal), orderNo, beneficiaryMemberId, status, page, pageSize)
                .map(MallCoreJson::distributionOrderPage);
    }

    private Future<JsonObject> listStoreOpsSlots(RoutingContext ctx) {
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        OpsSlotType slotType = MallHttpSupport.parseEnum(
                (String) params.get("slotType"), OpsSlotType.class, "slotType", null);
        return opsConfigService.listStoreSlots(MallHttpSupport.storefrontScope(ctx), slotType)
                .map(MallCoreJson::opsSlotList);
    }

    private Future<JsonObject> listStoreAgreements(RoutingContext ctx) {
        return opsConfigService.listStoreAgreements(MallHttpSupport.storefrontScope(ctx))
                .map(MallCoreJson::platformAgreementList);
    }

    private Future<JsonObject> getStoreAgreement(RoutingContext ctx) {
        String code = ctx.pathParam("agreementCode");
        return opsConfigService.getStoreAgreement(MallHttpSupport.storefrontScope(ctx), code)
                .map(MallCoreJson::platformAgreement);
    }

    private Future<JsonObject> adminListOpsSlots(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        OpsSlotType slotType = MallHttpSupport.parseEnum(
                (String) params.get("slotType"), OpsSlotType.class, "slotType", null);
        String status = (String) params.get("status");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return opsConfigService.listAdminSlots(
                        MallHttpSupport.adminScope(ctx, principal), slotType, status, page, pageSize)
                .map(MallCoreJson::opsSlotPage);
    }

    private Future<JsonObject> adminCreateOpsSlot(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        OpsSlotType slotType = MallHttpSupport.requireEnum(
                body.getString("slotType"), OpsSlotType.class, "slotType");
        Long spuId = MallHttpSupport.parseOptionalId(body.getString("spuId"), "spuId");
        int sortOrder = body.getInteger("sortOrder", 0);
        Instant startAt = MallHttpSupport.parseOptionalInstant(body.getString("startAt"), "startAt");
        Instant endAt = MallHttpSupport.parseOptionalInstant(body.getString("endAt"), "endAt");
        return opsConfigService.createSlot(
                        MallHttpSupport.adminScope(ctx, principal), slotType, body.getString("title"),
                        body.getString("subtitle"), body.getString("imageUrl"),
                        body.getString("linkUrl"), spuId, sortOrder, body.getString("status"),
                        startAt, endAt)
                .map(MallCoreJson::opsSlot);
    }

    private Future<JsonObject> adminUpdateOpsSlot(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long id = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        OpsSlotType slotType = MallHttpSupport.requireEnum(
                body.getString("slotType"), OpsSlotType.class, "slotType");
        Long spuId = MallHttpSupport.parseOptionalId(body.getString("spuId"), "spuId");
        int sortOrder = body.getInteger("sortOrder", 0);
        Instant startAt = MallHttpSupport.parseOptionalInstant(body.getString("startAt"), "startAt");
        Instant endAt = MallHttpSupport.parseOptionalInstant(body.getString("endAt"), "endAt");
        long version = body.getLong("version", 0L);
        return opsConfigService.updateSlot(
                        MallHttpSupport.adminScope(ctx, principal), id, slotType, body.getString("title"),
                        body.getString("subtitle"), body.getString("imageUrl"),
                        body.getString("linkUrl"), spuId, sortOrder, body.getString("status"),
                        startAt, endAt, version)
                .map(MallCoreJson::opsSlot);
    }

    private Future<JsonObject> adminDeleteOpsSlot(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long id = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return opsConfigService.deleteSlot(MallHttpSupport.adminScope(ctx, principal), id)
                .map(deleted -> new JsonObject().put("deleted", deleted));
    }

    private Future<JsonObject> adminListAgreements(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        return opsConfigService.listAdminAgreements(MallHttpSupport.adminScope(ctx, principal))
                .map(MallCoreJson::platformAgreementList);
    }

    private Future<JsonObject> adminUpsertAgreement(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String code = ctx.pathParam("agreementCode");
        JsonObject body = MallHttpSupport.body(ctx);
        return opsConfigService.upsertAgreement(
                        MallHttpSupport.adminScope(ctx, principal), code,
                        body.getString("title"), body.getString("content"),
                        body.getString("versionNo"), body.getString("status"))
                .map(MallCoreJson::platformAgreement);
    }

    private Future<JsonObject> adminGetOpsHealthSummary(RoutingContext ctx) {
        MallHttpSupport.requireAdminPrincipal(ctx);
        return metricsService.healthSummaryJson();
    }

    private Future<JsonObject> adminListOutboxEvents(RoutingContext ctx) {
        MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String status = (String) params.get("status");
        String topic = (String) params.get("topic");
        String bizKey = (String) params.get("bizKey");
        return outboxOpsService.listEvents(page, pageSize, status, topic, bizKey);
    }

    private Future<JsonObject> adminRetryOutboxEvent(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long id = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        String requestId = ctx.get("requestId");
        String ip = ctx.request().remoteAddress() == null ? null : ctx.request().remoteAddress().hostAddress();
        String userAgent = ctx.request().getHeader("User-Agent");
        return outboxOpsService.retryEvent(id, principal, requestId, ip, userAgent);
    }

    private Future<JsonObject> adminBatchRetryOutboxEvents(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        var rawIds = body.getJsonArray("ids");
        var ids = new java.util.ArrayList<Long>();
        if (rawIds != null) {
            for (int i = 0; i < rawIds.size(); i++) {
                Object val = rawIds.getValue(i);
                if (val == null) {
                    ids.add(null);
                } else {
                    ids.add(MallHttpSupport.parsePositiveIdFromField(String.valueOf(val), "ids[" + i + "]"));
                }
            }
        }
        String requestId = ctx.get("requestId");
        String ip = ctx.request().remoteAddress() == null ? null : ctx.request().remoteAddress().hostAddress();
        String userAgent = ctx.request().getHeader("User-Agent");
        return outboxOpsService.batchRetryEvents(ids, principal, requestId, ip, userAgent);
    }
}
