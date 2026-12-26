package io.ledgermall.core.service;

import io.ledgermall.core.model.DistributionModels.DistributionConfig;
import io.ledgermall.core.model.DistributionModels.DistributionOrder;
import io.ledgermall.core.model.DistributionModels.DistributorProfile;
import io.ledgermall.core.model.AnalyticsModels;
import io.ledgermall.core.model.AnalyticsModels.CouponRankItem;
import io.ledgermall.core.model.AnalyticsModels.DailyPoint;
import io.ledgermall.core.model.AnalyticsModels.Funnel;
import io.ledgermall.core.model.AnalyticsModels.GroupBuyRankItem;
import io.ledgermall.core.model.AnalyticsModels.MemberRankItem;
import io.ledgermall.core.model.AnalyticsModels.RecordEventResult;
import io.ledgermall.core.model.AnalyticsModels.RecomputeResult;
import io.ledgermall.core.model.AnalyticsModels.Report;
import io.ledgermall.core.model.FinancialOverview;
import io.ledgermall.core.model.GroupBuyActivity;
import io.ledgermall.core.model.GroupBuyActivityDetail;
import io.ledgermall.core.model.GroupBuyGroup;
import io.ledgermall.core.model.GroupBuyGroupDetail;
import io.ledgermall.core.model.GroupBuyGroupRecord;
import io.ledgermall.core.model.GroupBuyItem;
import io.ledgermall.core.model.GroupBuyMineItem;
import io.ledgermall.core.model.GroupBuyParticipant;
import io.ledgermall.core.model.GroupBuyPendingGroup;
import io.ledgermall.core.model.GroupBuyShareView;
import io.ledgermall.core.model.GuaranteeService;
import io.ledgermall.core.model.InvoiceRequest;
import io.ledgermall.core.model.MemberInvoiceTitle;
import io.ledgermall.core.model.LogisticsTrackNode;
import io.ledgermall.core.model.LogisticsTrackingResult;
import io.ledgermall.core.model.MediaAsset;
import io.ledgermall.core.model.OpsConfigModels.OpsSlot;
import io.ledgermall.core.model.OpsConfigModels.PlatformAgreement;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PickupModels;
import io.ledgermall.core.model.ProductReview;
import io.ledgermall.core.model.ProductSalesRankItem;
import io.ledgermall.core.model.SeckillActivity;
import io.ledgermall.core.model.SeckillActivityDetail;
import io.ledgermall.core.model.SeckillItem;
import io.ledgermall.core.model.StoreReviewPage;
import io.ledgermall.core.spi.ObjectStoragePort.PresignedUpload;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Shared JSON serializers for S1-B media and logistics models across mall-extension and mall-b2b2c.
 */
public final class MallCoreJson {
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    private MallCoreJson() {}

    public static JsonObject presignedUpload(PresignedUpload upload) {
        var headers = new JsonObject();
        upload.headers().forEach(headers::put);
        return new JsonObject()
                .put("objectKey", upload.objectKey())
                .put("uploadUrl", upload.uploadUrl())
                .put("method", upload.method())
                .put("headers", headers)
                .put("publicUrl", upload.publicUrl())
                .put("storageProvider", upload.providerName())
                .put("expiresAt", utc(upload.expiresAt()));
    }

    public static JsonObject mediaAsset(MediaAsset asset) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(asset.id()))
                .put("assetNo", asset.assetNo())
                .put("ownerType", asset.ownerType().name())
                .put("ownerId", Long.toUnsignedString(asset.ownerId()))
                .put("objectKey", asset.objectKey())
                .put("fileName", asset.fileName())
                .put("contentType", asset.contentType())
                .put("sizeBytes", asset.sizeBytes())
                .put("url", asset.url())
                .put("storageProvider", asset.storageProvider())
                .put("status", asset.status())
                .put("createdAt", utc(asset.createdAt()));
    }

    public static JsonObject logisticsTracks(LogisticsTrackingResult res) {
        var tracks = new JsonArray();
        for (LogisticsTrackNode node : res.tracks()) {
            var item = new JsonObject()
                    .put("occurredAt", node.occurredAt())
                    .put("context", node.context())
                    .put("statusCode", node.statusCode());
            if (node.location() != null) {
                item.put("location", node.location());
            }
            tracks.add(item);
        }
        var json = new JsonObject()
                .put("shipmentNo", res.shipmentNo())
                .put("orderNo", res.orderNo())
                .put("carrierCode", res.carrierCode())
                .put("carrierName", res.carrierName())
                .put("trackingNo", res.trackingNo())
                .put("shipmentStatus", res.shipmentStatus().name())
                .put("trackingState", res.trackingState())
                .put("delivered", res.delivered())
                .put("cacheHit", res.cacheHit())
                .put("cacheKey", res.cacheKey())
                .put("tracks", tracks);
        if (res.phoneTail4() != null) {
            json.put("phoneTail4", res.phoneTail4());
        }
        if (res.deliveredAt() != null) {
            json.put("deliveredAt", utc(res.deliveredAt()));
        }
        return json;
    }

    public static JsonObject guaranteeService(GuaranteeService g) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(g.id()))
                .put("serviceCode", g.serviceCode())
                .put("name", g.name())
                .put("sortOrder", g.sortOrder())
                .put("status", g.status().name())
                .put("version", g.version());
        json.put("description", g.description());
        json.put("icon", g.icon());
        return json;
    }

    public static JsonArray guaranteeList(List<GuaranteeService> items) {
        var arr = new JsonArray();
        if (items != null) {
            for (GuaranteeService g : items) {
                arr.add(guaranteeService(g));
            }
        }
        return arr;
    }

    public static JsonObject guaranteeListResponse(List<GuaranteeService> items) {
        return new JsonObject().put("items", guaranteeList(items));
    }

    public static JsonObject productReview(ProductReview r) {
        var images = new JsonArray();
        for (String img : r.images()) {
            images.add(img);
        }
        return new JsonObject()
                .put("id", Long.toUnsignedString(r.id()))
                .put("reviewNo", r.reviewNo())
                .put("orderId", Long.toUnsignedString(r.orderId()))
                .put("orderNo", r.orderNo())
                .put("orderItemId", Long.toUnsignedString(r.orderItemId()))
                .put("memberId", Long.toUnsignedString(r.memberId()))
                .put("memberNickname", r.memberNickname())
                .put("memberAvatarUrl", r.memberAvatarUrl())
                .put("merchantId", Long.toUnsignedString(r.merchantId()))
                .put("spuId", Long.toUnsignedString(r.spuId()))
                .put("spuTitle", r.spuTitle())
                .put("skuId", Long.toUnsignedString(r.skuId()))
                .put("skuName", r.skuName())
                .put("rating", r.rating())
                .put("content", r.content())
                .put("images", images)
                .put("isAnonymous", r.anonymous())
                .put("isAuto", r.auto())
                .put("status", r.status().name())
                .put("merchantReply", r.merchantReply())
                .put("repliedAt", r.repliedAt() == null ? null : utc(r.repliedAt()))
                .put("version", r.version())
                .put("createdAt", utc(r.createdAt()))
                .put("updatedAt", utc(r.updatedAt()));
    }

    public static JsonObject productReviewPage(PageResult<ProductReview> page) {
        var items = new JsonArray();
        for (ProductReview r : page.items()) {
            items.add(productReview(r));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
    }

    public static JsonObject storeReviewPage(StoreReviewPage page) {
        var items = new JsonArray();
        for (ProductReview r : page.items()) {
            items.add(productReview(r));
        }
        var summary = new JsonObject()
                .put("totalCount", page.summary().totalCount())
                .put("avgRatingTimes100", page.summary().avgRatingTimes100())
                .put("positiveCount", page.summary().positiveCount());
        return new JsonObject()
                .put("summary", summary)
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
    }

    public static JsonObject financialOverview(FinancialOverview ov) {
        var trend = new JsonArray();
        for (FinancialOverview.TrendPoint p : ov.trend()) {
            trend.add(new JsonObject()
                    .put("date", p.date())
                    .put("paidGmvCents", p.paidGmvCents())
                    .put("refundTotalCents", p.refundTotalCents())
                    .put("netTurnoverCents", p.netTurnoverCents())
                    .put("orderCount", p.orderCount()));
        }
        return new JsonObject()
                .put("from", utc(ov.from()))
                .put("to", utc(ov.to()))
                .put("merchantId", ov.merchantId() == null ? null : Long.toUnsignedString(ov.merchantId()))
                .put("paidGmvCents", ov.paidGmvCents())
                .put("refundTotalCents", ov.refundTotalCents())
                .put("netTurnoverCents", ov.netTurnoverCents())
                .put("paidOrderCount", ov.paidOrderCount())
                .put("itemPayableAmountCents", ov.itemPayableAmountCents())
                .put("trend", trend);
    }

    public static JsonArray pickupBusinessHours(List<PickupModels.BusinessHours> hours) {
        var arr = new JsonArray();
        if (hours != null) {
            for (PickupModels.BusinessHours h : hours) {
                arr.add(new JsonObject()
                        .put("dayOfWeek", h.dayOfWeek())
                        .put("openTime", h.openTime())
                        .put("closeTime", h.closeTime())
                        .put("closed", h.closed()));
            }
        }
        return arr;
    }

    public static JsonObject pickupSetting(PickupModels.Setting setting) {
        var json = new JsonObject()
                .put("enabled", setting.enabled())
                .put("version", setting.version());
        if (setting.updatedAt() != null) {
            json.put("updatedAt", utc(setting.updatedAt()));
        }
        return json;
    }

    public static JsonObject pickupStaff(PickupModels.Staff staff) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(staff.id()))
                .put("tenantId", staff.tenantId())
                .put("merchantId", Long.toUnsignedString(staff.merchantId()))
                .put("storeId", Long.toUnsignedString(staff.storeId()))
                .put("staffNo", staff.staffNo())
                .put("name", staff.name())
                .put("mobile", staff.mobile())
                .put("roleCode", staff.roleCode().name())
                .put("status", staff.status().name())
                .put("version", staff.version())
                .put("createdAt", utc(staff.createdAt()))
                .put("updatedAt", utc(staff.updatedAt()));
        if (staff.operatorId() != null) {
            json.put("operatorId", Long.toUnsignedString(staff.operatorId()));
        }
        return json;
    }

    public static JsonObject pickupStore(PickupModels.Store store) {
        var products = new JsonArray();
        for (Long spuId : store.productSpuIds()) {
            products.add(Long.toUnsignedString(spuId));
        }
        var staff = new JsonArray();
        for (PickupModels.Staff s : store.staff()) {
            staff.add(pickupStaff(s));
        }
        return new JsonObject()
                .put("id", Long.toUnsignedString(store.id()))
                .put("tenantId", store.tenantId())
                .put("merchantId", Long.toUnsignedString(store.merchantId()))
                .put("storeNo", store.storeNo())
                .put("name", store.name())
                .put("contactName", store.contactName())
                .put("contactMobile", store.contactMobile())
                .put("provinceName", store.provinceName())
                .put("cityName", store.cityName())
                .put("districtName", store.districtName())
                .put("detailAddress", store.detailAddress())
                .put("regionCode", store.regionCode())
                .put("businessHours", pickupBusinessHours(store.businessHours()))
                .put("status", store.status().name())
                .put("version", store.version())
                .put("createdAt", utc(store.createdAt()))
                .put("updatedAt", utc(store.updatedAt()))
                .put("productSpuIds", products)
                .put("staff", staff);
    }

    public static JsonObject pickupStorePage(PageResult<PickupModels.Store> page) {
        var items = new JsonArray();
        for (PickupModels.Store store : page.items()) {
            items.add(pickupStore(store));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
    }

    public static JsonObject pickupStoreSnapshot(PickupModels.StoreSnapshot snapshot) {
        return new JsonObject()
                .put("storeId", Long.toUnsignedString(snapshot.storeId()))
                .put("storeNo", snapshot.storeNo())
                .put("merchantId", Long.toUnsignedString(snapshot.merchantId()))
                .put("name", snapshot.name())
                .put("contactName", snapshot.contactName())
                .put("contactMobile", snapshot.contactMobile())
                .put("provinceName", snapshot.provinceName())
                .put("cityName", snapshot.cityName())
                .put("districtName", snapshot.districtName())
                .put("detailAddress", snapshot.detailAddress())
                .put("regionCode", snapshot.regionCode())
                .put("businessHours", pickupBusinessHours(snapshot.businessHours()));
    }

    public static JsonObject pickupOptions(PickupModels.Options options) {
        var stores = new JsonArray();
        for (PickupModels.Store store : options.stores()) {
            stores.add(pickupStore(store));
        }
        return new JsonObject()
                .put("pickupEnabled", options.pickupEnabled())
                .put("stores", stores);
    }

    public static JsonObject pickupCredential(PickupModels.Credential c) {
        return new JsonObject()
                .put("orderNo", c.orderNo())
                .put("storeId", Long.toUnsignedString(c.storeId()))
                .put("storeName", c.storeName())
                .put("storeAddress", c.storeAddress())
                .put("shortCode", c.shortCode())
                .put("credentialToken", c.credentialToken())
                .put("expiresAt", utc(c.expiresAt()))
                .put("serverTime", utc(c.serverTime()))
                .put("maxAttempts", c.maxAttempts());
    }

    public static JsonObject pickupVerificationPreview(PickupModels.VerificationPreview p) {
        var items = new JsonArray();
        for (PickupModels.VerificationItem item : p.items()) {
            items.add(new JsonObject()
                    .put("id", Long.toUnsignedString(item.id()))
                    .put("spuTitle", item.spuTitle())
                    .put("skuName", item.skuName())
                    .put("quantity", item.quantity())
                    .put("refundedQty", item.refundedQty()));
        }
        var json = new JsonObject()
                .put("orderNo", p.orderNo())
                .put("orderStatus", p.orderStatus())
                .put("fulfillmentType", p.fulfillmentType())
                .put("merchantId", Long.toUnsignedString(p.merchantId()))
                .put("storeId", Long.toUnsignedString(p.storeId()))
                .put("storeName", p.storeName())
                .put("storeAddress", p.storeAddress())
                .put("buyerDisplayName", p.buyerDisplayName())
                .put("payableAmountCents", p.payableAmountCents())
                .put("refundedAmountCents", p.refundedAmountCents())
                .put("items", items)
                .put("previewId", Long.toUnsignedString(p.previewId()))
                .put("serverTime", utc(p.serverTime()))
                .put("credentialExpiresAt", utc(p.credentialExpiresAt()))
                .put("attemptsRemaining", p.attemptsRemaining());
        if (p.paidAt() != null) {
            json.put("paidAt", utc(p.paidAt()));
        }
        return json;
    }

    public static JsonObject pickupVerifyLog(PickupModels.VerifyLog log) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(log.id()))
                .put("tenantId", log.tenantId())
                .put("storeId", Long.toUnsignedString(log.storeId()))
                .put("action", log.action())
                .put("result", log.result())
                .put("channel", log.channel())
                .put("createdAt", utc(log.createdAt()));
        if (log.staffId() != null) {
            json.put("staffId", Long.toUnsignedString(log.staffId()));
        }
        if (log.operatorId() != null) {
            json.put("operatorId", Long.toUnsignedString(log.operatorId()));
        }
        if (log.orderNo() != null) {
            json.put("orderNo", log.orderNo());
        }
        if (log.reasonCode() != null) {
            json.put("reasonCode", log.reasonCode());
        }
        return json;
    }

    public static JsonObject pickupVerifyLogPage(PageResult<PickupModels.VerifyLog> page) {
        var items = new JsonArray();
        for (PickupModels.VerifyLog log : page.items()) {
            items.add(pickupVerifyLog(log));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
    }

    public static JsonObject analyticsEventResult(RecordEventResult r) {
        return new JsonObject()
                .put("eventId", r.eventId())
                .put("eventType", r.eventType().name())
                .put("duplicate", r.duplicate())
                .put("merchantId", r.merchantId())
                .put("occurredAt", utc(r.occurredAt()))
                .put("receivedAt", utc(r.receivedAt()));
    }

    public static JsonObject analyticsDailyPoint(DailyPoint p) {
        return new JsonObject()
                .put("date", p.date())
                .put("paidGmvCents", p.paidGmvCents())
                .put("paidOrderCount", p.paidOrderCount())
                .put("itemPayableCents", p.itemPayableCents())
                .put("paidMemberCount", p.paidMemberCount())
                .put("repeatMemberCount", p.repeatMemberCount())
                .put("refundTotalCents", p.refundTotalCents())
                .put("refundCount", p.refundCount())
                .put("netTurnoverCents", p.netTurnoverCents())
                .put("couponIssuedCount", p.couponIssuedCount())
                .put("couponUsedCount", p.couponUsedCount())
                .put("groupCreatedCount", p.groupCreatedCount())
                .put("groupSucceededCount", p.groupSucceededCount())
                .put("groupFailedCount", p.groupFailedCount())
                .put("productViewVisitors", p.productViewVisitors())
                .put("addToCartVisitors", p.addToCartVisitors())
                .put("checkoutVisitors", p.checkoutVisitors())
                .put("paidVisitors", p.paidVisitors());
    }

    public static JsonObject analyticsFunnel(Funnel f) {
        return new JsonObject()
                .put("productViewVisitors", f.productViewVisitors())
                .put("addToCartVisitors", f.addToCartVisitors())
                .put("checkoutVisitors", f.checkoutVisitors())
                .put("paidVisitors", f.paidVisitors())
                .put("viewToCartRateBps", f.viewToCartRateBps())
                .put("cartToCheckoutRateBps", f.cartToCheckoutRateBps())
                .put("checkoutToPaidRateBps", f.checkoutToPaidRateBps())
                .put("viewToPaidRateBps", f.viewToPaidRateBps());
    }

    public static JsonObject analyticsReport(Report r) {
        var daily = new JsonArray();
        for (DailyPoint p : r.daily()) {
            daily.add(analyticsDailyPoint(p));
        }
        var products = new JsonArray();
        for (ProductSalesRankItem item : r.productRanking()) {
            products.add(new JsonObject()
                    .put("spuId", Long.toUnsignedString(item.spuId()))
                    .put("spuTitle", item.spuTitle())
                    .put("soldQty", item.soldQty())
                    .put("refundedQty", item.refundedQty())
                    .put("payableAmountCents", item.payableAmountCents())
                    .put("refundedAmountCents", item.refundedAmountCents())
                    .put("netSalesCents", item.netSalesCents()));
        }
        var members = new JsonArray();
        for (MemberRankItem item : r.memberRanking()) {
            members.add(new JsonObject()
                    .put("memberId", Long.toUnsignedString(item.memberId()))
                    .put("nickname", item.nickname())
                    .put("paidOrderCount", item.paidOrderCount())
                    .put("paidGmvCents", item.paidGmvCents())
                    .put("refundTotalCents", item.refundTotalCents())
                    .put("netSpendCents", item.netSpendCents())
                    .put("repeatPurchaser", item.repeatPurchaser()));
        }
        var coupons = new JsonArray();
        for (CouponRankItem item : r.couponRanking()) {
            coupons.add(new JsonObject()
                    .put("templateId", Long.toUnsignedString(item.templateId()))
                    .put("templateName", item.templateName())
                    .put("issuedCount", item.issuedCount())
                    .put("usedCount", item.usedCount())
                    .put("redemptionRateBps", item.redemptionRateBps()));
        }
        var groups = new JsonArray();
        for (GroupBuyRankItem item : r.groupBuyRanking()) {
            groups.add(new JsonObject()
                    .put("activityId", Long.toUnsignedString(item.activityId()))
                    .put("activityTitle", item.activityTitle())
                    .put("createdGroups", item.createdGroups())
                    .put("succeededGroups", item.succeededGroups())
                    .put("failedGroups", item.failedGroups())
                    .put("successRateBps", item.successRateBps()));
        }
        return new JsonObject()
                .put("from", utc(r.from()))
                .put("to", utc(r.to()))
                .put("merchantId", r.merchantId() == null ? null : Long.toUnsignedString(r.merchantId()))
                .put("dataUpdatedAt", utc(r.dataUpdatedAt()))
                .put("paidGmvCents", r.paidGmvCents())
                .put("paidOrderCount", r.paidOrderCount())
                .put("itemPayableCents", r.itemPayableCents())
                .put("refundTotalCents", r.refundTotalCents())
                .put("refundCount", r.refundCount())
                .put("netTurnoverCents", r.netTurnoverCents())
                .put("paidMemberCount", r.paidMemberCount())
                .put("repeatMemberCount", r.repeatMemberCount())
                .put("repeatPurchaseRateBps", r.repeatPurchaseRateBps())
                .put("couponIssuedCount", r.couponIssuedCount())
                .put("couponUsedCount", r.couponUsedCount())
                .put("couponRedemptionRateBps", r.couponRedemptionRateBps())
                .put("groupCreatedCount", r.groupCreatedCount())
                .put("groupSucceededCount", r.groupSucceededCount())
                .put("groupFailedCount", r.groupFailedCount())
                .put("groupSuccessRateBps", r.groupSuccessRateBps())
                .put("daily", daily)
                .put("productRanking", products)
                .put("memberRanking", members)
                .put("couponRanking", coupons)
                .put("groupBuyRanking", groups)
                .put("funnel", analyticsFunnel(r.funnel()));
    }

    public static JsonObject analyticsRecomputeResult(RecomputeResult r) {
        return new JsonObject()
                .put("from", utc(r.from()))
                .put("to", utc(r.to()))
                .put("merchantId", r.merchantId() == null ? null : Long.toUnsignedString(r.merchantId()))
                .put("recomputedRows", r.recomputedRows())
                .put("dataUpdatedAt", utc(r.dataUpdatedAt()));
    }

    public static JsonObject productSalesRankResponse(ProductSalesRankItem.RankResponse rank) {
        var items = new JsonArray();
        for (ProductSalesRankItem item : rank.items()) {
            items.add(new JsonObject()
                    .put("spuId", Long.toUnsignedString(item.spuId()))
                    .put("spuTitle", item.spuTitle())
                    .put("soldQty", item.soldQty())
                    .put("refundedQty", item.refundedQty())
                    .put("payableAmountCents", item.payableAmountCents())
                    .put("refundedAmountCents", item.refundedAmountCents())
                    .put("netSalesCents", item.netSalesCents()));
        }
        return new JsonObject()
                .put("from", utc(rank.from()))
                .put("to", utc(rank.to()))
                .put("merchantId", rank.merchantId() == null ? null : Long.toUnsignedString(rank.merchantId()))
                .put("items", items);
    }

    public static String utc(Instant instant) {
        return UTC_MILLIS.format(instant.truncatedTo(ChronoUnit.MILLIS));
    }

    public static JsonObject groupBuyActivity(GroupBuyActivity act) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(act.id()))
                .put("tenantId", act.tenantId())
                .put("merchantId", Long.toUnsignedString(act.merchantId()))
                .put("title", act.title())
                .put("startAt", utc(act.startAt()))
                .put("endAt", utc(act.endAt()))
                .put("buyerEntryEnabled", act.buyerEntryEnabled())
                .put("status", act.status().name())
                .put("version", act.version())
                .put("createdAt", utc(act.createdAt()))
                .put("updatedAt", utc(act.updatedAt()));
    }

    public static JsonObject groupBuyItem(GroupBuyItem item) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(item.id()))
                .put("tenantId", item.tenantId())
                .put("activityId", Long.toUnsignedString(item.activityId()))
                .put("merchantId", Long.toUnsignedString(item.merchantId()))
                .put("spuId", Long.toUnsignedString(item.spuId()))
                .put("skuId", Long.toUnsignedString(item.skuId()))
                .put("groupPriceCents", item.groupPriceCents())
                .put("groupSize", item.groupSize())
                .put("totalStock", item.totalStock())
                .put("remainingStock", item.remainingStock())
                .put("purchaseLimit", item.purchaseLimit())
                .put("groupValidMinutes", item.groupValidMinutes())
                .put("sortOrder", item.sortOrder())
                .put("status", item.status().name())
                .put("version", item.version());
        if (item.spuTitle() != null) {
            json.put("spuTitle", item.spuTitle());
        }
        if (item.skuName() != null) {
            json.put("skuName", item.skuName());
        }
        if (item.salePriceCents() != null) {
            json.put("salePriceCents", item.salePriceCents());
        }
        return json;
    }

    public static JsonObject groupBuyActivityDetail(GroupBuyActivityDetail detail) {
        var items = new JsonArray();
        for (GroupBuyItem item : detail.items()) {
            items.add(groupBuyItem(item));
        }
        return new JsonObject()
                .put("activity", groupBuyActivity(detail.activity()))
                .put("items", items);
    }

    public static JsonObject groupBuyActivityList(List<GroupBuyActivityDetail> details) {
        var items = new JsonArray();
        for (GroupBuyActivityDetail d : details) {
            items.add(groupBuyActivityDetail(d));
        }
        return new JsonObject().put("items", items);
    }

    public static JsonObject groupBuyActivityPage(PageResult<GroupBuyActivity> page) {
        var items = new JsonArray();
        for (GroupBuyActivity act : page.items()) {
            items.add(groupBuyActivity(act));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
    }

    public static JsonObject groupBuyGroup(GroupBuyGroup group) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(group.id()))
                .put("tenantId", group.tenantId())
                .put("groupNo", group.groupNo())
                .put("activityId", Long.toUnsignedString(group.activityId()))
                .put("itemId", Long.toUnsignedString(group.itemId()))
                .put("merchantId", Long.toUnsignedString(group.merchantId()))
                .put("skuId", Long.toUnsignedString(group.skuId()))
                .put("leaderMemberId", Long.toUnsignedString(group.leaderMemberId()))
                .put("requiredMembers", group.requiredMembers())
                .put("joinedMembers", group.joinedMembers())
                .put("paidMembers", group.paidMembers())
                .put("status", group.status().name())
                .put("expiresAt", utc(group.expiresAt()))
                .put("version", group.version())
                .put("createdAt", utc(group.createdAt()))
                .put("updatedAt", utc(group.updatedAt()));
        if (group.succeededAt() != null) {
            json.put("succeededAt", utc(group.succeededAt()));
        }
        if (group.failedAt() != null) {
            json.put("failedAt", utc(group.failedAt()));
        }
        if (group.failureReason() != null) {
            json.put("failureReason", group.failureReason());
        }
        return json;
    }

    public static JsonObject groupBuyParticipant(GroupBuyParticipant participant) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(participant.id()))
                .put("tenantId", participant.tenantId())
                .put("groupId", Long.toUnsignedString(participant.groupId()))
                .put("groupNo", participant.groupNo())
                .put("activityId", Long.toUnsignedString(participant.activityId()))
                .put("itemId", Long.toUnsignedString(participant.itemId()))
                .put("memberId", Long.toUnsignedString(participant.memberId()))
                .put("payOrderNo", participant.payOrderNo())
                .put("quantity", participant.quantity())
                .put("unitPriceCents", participant.unitPriceCents())
                .put("leader", participant.leader())
                .put("status", participant.status().name())
                .put("createdAt", utc(participant.createdAt()))
                .put("updatedAt", utc(participant.updatedAt()));
        if (participant.paidAt() != null) {
            json.put("paidAt", utc(participant.paidAt()));
        }
        if (participant.releasedAt() != null) {
            json.put("releasedAt", utc(participant.releasedAt()));
        }
        if (participant.releaseReason() != null) {
            json.put("releaseReason", participant.releaseReason());
        }
        if (participant.afterSaleNo() != null) {
            json.put("afterSaleNo", participant.afterSaleNo());
        }
        if (participant.refundedAt() != null) {
            json.put("refundedAt", utc(participant.refundedAt()));
        }
        if (participant.refundFailureReason() != null) {
            json.put("refundFailureReason", participant.refundFailureReason());
        }
        return json;
    }

    public static JsonObject groupBuyGroupDetail(GroupBuyGroupDetail detail) {
        var participants = new JsonArray();
        for (GroupBuyParticipant p : detail.participants()) {
            participants.add(groupBuyParticipant(p));
        }
        return new JsonObject()
                .put("group", groupBuyGroup(detail.group()))
                .put("participants", participants);
    }

    public static JsonObject groupBuyPendingGroup(GroupBuyPendingGroup g) {
        var json = new JsonObject()
                .put("groupId", Long.toUnsignedString(g.groupId()))
                .put("groupNo", g.groupNo())
                .put("activityId", Long.toUnsignedString(g.activityId()))
                .put("itemId", Long.toUnsignedString(g.itemId()))
                .put("merchantId", Long.toUnsignedString(g.merchantId()))
                .put("spuId", Long.toUnsignedString(g.spuId()))
                .put("skuId", Long.toUnsignedString(g.skuId()))
                .put("spuTitle", g.spuTitle())
                .put("skuName", g.skuName())
                .put("groupPriceCents", g.groupPriceCents())
                .put("purchaseLimit", g.purchaseLimit())
                .put("remainingStock", g.remainingStock())
                .put("requiredMembers", g.requiredMembers())
                .put("joinedMembers", g.joinedMembers())
                .put("paidMembers", g.paidMembers())
                .put("leaderDisplayName", g.leaderDisplayName())
                .put("expiresAt", utc(g.expiresAt()))
                .put("createdAt", utc(g.createdAt()));
        if (g.salePriceCents() != null) {
            json.put("salePriceCents", g.salePriceCents());
        }
        return json;
    }

    public static JsonObject groupBuyPendingGroupPage(PageResult<GroupBuyPendingGroup> page,
                                                      Instant serverTime) {
        var items = new JsonArray();
        for (GroupBuyPendingGroup g : page.items()) {
            items.add(groupBuyPendingGroup(g));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize())
                .put("serverTime", utc(serverTime));
    }

    public static JsonObject groupBuyShare(GroupBuyShareView v) {
        var json = new JsonObject()
                .put("groupId", Long.toUnsignedString(v.groupId()))
                .put("groupNo", v.groupNo())
                .put("activityId", Long.toUnsignedString(v.activityId()))
                .put("activityTitle", v.activityTitle())
                .put("itemId", Long.toUnsignedString(v.itemId()))
                .put("merchantId", Long.toUnsignedString(v.merchantId()))
                .put("spuId", Long.toUnsignedString(v.spuId()))
                .put("skuId", Long.toUnsignedString(v.skuId()))
                .put("spuTitle", v.spuTitle())
                .put("skuName", v.skuName())
                .put("groupPriceCents", v.groupPriceCents())
                .put("groupSize", v.groupSize())
                .put("purchaseLimit", v.purchaseLimit())
                .put("requiredMembers", v.requiredMembers())
                .put("joinedMembers", v.joinedMembers())
                .put("paidMembers", v.paidMembers())
                .put("status", v.status().name())
                .put("expiresAt", utc(v.expiresAt()))
                .put("leaderDisplayName", v.leaderDisplayName())
                .put("createdAt", utc(v.createdAt()))
                .put("serverTime", utc(v.serverTime()));
        if (v.salePriceCents() != null) {
            json.put("salePriceCents", v.salePriceCents());
        }
        if (v.succeededAt() != null) {
            json.put("succeededAt", utc(v.succeededAt()));
        }
        if (v.failedAt() != null) {
            json.put("failedAt", utc(v.failedAt()));
        }
        if (v.failureReason() != null) {
            json.put("failureReason", v.failureReason());
        }
        return json;
    }

    public static JsonObject groupBuyMineItem(GroupBuyMineItem item) {
        var json = new JsonObject()
                .put("participantId", Long.toUnsignedString(item.participantId()))
                .put("groupId", Long.toUnsignedString(item.groupId()))
                .put("groupNo", item.groupNo())
                .put("activityId", Long.toUnsignedString(item.activityId()))
                .put("activityTitle", item.activityTitle())
                .put("itemId", Long.toUnsignedString(item.itemId()))
                .put("merchantId", Long.toUnsignedString(item.merchantId()))
                .put("spuId", Long.toUnsignedString(item.spuId()))
                .put("skuId", Long.toUnsignedString(item.skuId()))
                .put("spuTitle", item.spuTitle())
                .put("skuName", item.skuName())
                .put("quantity", item.quantity())
                .put("unitPriceCents", item.unitPriceCents())
                .put("leader", item.leader())
                .put("participantStatus", item.participantStatus().name())
                .put("groupStatus", item.groupStatus().name())
                .put("requiredMembers", item.requiredMembers())
                .put("joinedMembers", item.joinedMembers())
                .put("paidMembers", item.paidMembers())
                .put("expiresAt", utc(item.expiresAt()))
                .put("payOrderNo", item.payOrderNo())
                .put("createdAt", utc(item.createdAt()))
                .put("updatedAt", utc(item.updatedAt()));
        if (item.salePriceCents() != null) json.put("salePriceCents", item.salePriceCents());
        if (item.succeededAt() != null) json.put("succeededAt", utc(item.succeededAt()));
        if (item.failedAt() != null) json.put("failedAt", utc(item.failedAt()));
        if (item.failureReason() != null) json.put("failureReason", item.failureReason());
        if (item.orderNo() != null) json.put("orderNo", item.orderNo());
        if (item.orderStatus() != null) json.put("orderStatus", item.orderStatus());
        if (item.paidAt() != null) json.put("paidAt", utc(item.paidAt()));
        if (item.releasedAt() != null) json.put("releasedAt", utc(item.releasedAt()));
        if (item.releaseReason() != null) json.put("releaseReason", item.releaseReason());
        if (item.afterSaleNo() != null) json.put("afterSaleNo", item.afterSaleNo());
        if (item.refundedAt() != null) json.put("refundedAt", utc(item.refundedAt()));
        if (item.refundFailureReason() != null) json.put("refundFailureReason", item.refundFailureReason());
        if (item.afterSaleStatus() != null) json.put("afterSaleStatus", item.afterSaleStatus());
        if (item.refundStatusDetail() != null) json.put("refundStatusDetail", item.refundStatusDetail());
        if (item.refundBuyerCents() != null) json.put("refundBuyerCents", item.refundBuyerCents());
        return json;
    }

    public static JsonObject groupBuyMinePage(PageResult<GroupBuyMineItem> page, Instant serverTime) {
        var items = new JsonArray();
        for (GroupBuyMineItem item : page.items()) {
            items.add(groupBuyMineItem(item));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize())
                .put("serverTime", utc(serverTime));
    }

    public static JsonObject groupBuyGroupRecord(GroupBuyGroupRecord r) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(r.id()))
                .put("groupNo", r.groupNo())
                .put("activityId", Long.toUnsignedString(r.activityId()))
                .put("activityTitle", r.activityTitle())
                .put("itemId", Long.toUnsignedString(r.itemId()))
                .put("merchantId", Long.toUnsignedString(r.merchantId()))
                .put("skuId", Long.toUnsignedString(r.skuId()))
                .put("spuId", Long.toUnsignedString(r.spuId()))
                .put("spuTitle", r.spuTitle())
                .put("skuName", r.skuName())
                .put("groupPriceCents", r.groupPriceCents())
                .put("leaderMemberId", Long.toUnsignedString(r.leaderMemberId()))
                .put("requiredMembers", r.requiredMembers())
                .put("joinedMembers", r.joinedMembers())
                .put("paidMembers", r.paidMembers())
                .put("status", r.status().name())
                .put("expiresAt", utc(r.expiresAt()))
                .put("version", r.version())
                .put("createdAt", utc(r.createdAt()))
                .put("updatedAt", utc(r.updatedAt()));
        if (r.succeededAt() != null) json.put("succeededAt", utc(r.succeededAt()));
        if (r.failedAt() != null) json.put("failedAt", utc(r.failedAt()));
        if (r.failureReason() != null) json.put("failureReason", r.failureReason());
        return json;
    }

    public static JsonObject groupBuyGroupRecordPage(PageResult<GroupBuyGroupRecord> page,
                                                     Instant serverTime) {
        var items = new JsonArray();
        for (GroupBuyGroupRecord r : page.items()) {
            items.add(groupBuyGroupRecord(r));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize())
                .put("serverTime", utc(serverTime));
    }

    public static JsonObject seckillItem(SeckillItem item) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(item.id()))
                .put("tenantId", item.tenantId())
                .put("activityId", Long.toUnsignedString(item.activityId()))
                .put("merchantId", Long.toUnsignedString(item.merchantId()))
                .put("spuId", Long.toUnsignedString(item.spuId()))
                .put("skuId", Long.toUnsignedString(item.skuId()))
                .put("seckillPriceCents", item.seckillPriceCents())
                .put("totalStock", item.totalStock())
                .put("remainingStock", item.remainingStock())
                .put("onceLimit", item.onceLimit())
                .put("userTotalLimit", item.userTotalLimit())
                .put("sortOrder", item.sortOrder())
                .put("status", item.status().name())
                .put("version", item.version());
        if (item.spuTitle() != null) {
            json.put("spuTitle", item.spuTitle());
        }
        if (item.skuName() != null) {
            json.put("skuName", item.skuName());
        }
        if (item.salePriceCents() != null) {
            json.put("salePriceCents", item.salePriceCents());
        }
        return json;
    }

    public static JsonObject seckillActivity(SeckillActivity act) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(act.id()))
                .put("tenantId", act.tenantId())
                .put("merchantId", Long.toUnsignedString(act.merchantId()))
                .put("title", act.title())
                .put("startAt", utc(act.startAt()))
                .put("endAt", utc(act.endAt()))
                .put("status", act.status().name())
                .put("version", act.version())
                .put("createdAt", utc(act.createdAt()))
                .put("updatedAt", utc(act.updatedAt()));
    }

    public static JsonObject seckillActivityDetail(SeckillActivityDetail detail) {
        var items = new JsonArray();
        for (SeckillItem item : detail.items()) {
            items.add(seckillItem(item));
        }
        return new JsonObject()
                .put("activity", seckillActivity(detail.activity()))
                .put("items", items);
    }

    public static JsonObject seckillActivityList(List<SeckillActivityDetail> details) {
        var items = new JsonArray();
        for (SeckillActivityDetail d : details) {
            items.add(seckillActivityDetail(d));
        }
        return new JsonObject().put("items", items);
    }

    public static JsonObject seckillActivityPage(PageResult<SeckillActivity> page) {
        var items = new JsonArray();
        for (SeckillActivity act : page.items()) {
            items.add(seckillActivity(act));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
    }

    public static JsonObject distributorProfile(DistributorProfile p) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(p.id()))
                .put("tenantId", p.tenantId())
                .put("memberId", Long.toUnsignedString(p.memberId()))
                .put("inviteCode", p.inviteCode())
                .put("status", p.status())
                .put("totalCommissionCents", p.totalCommissionCents())
                .put("frozenCommissionCents", p.frozenCommissionCents())
                .put("availableCommissionCents", p.availableCommissionCents())
                .put("ledgerAvailableCents", p.ledgerAvailableCents())
                .put("createdAt", utc(p.createdAt()))
                .put("updatedAt", utc(p.updatedAt()));
        if (p.parentMemberId() != null) {
            json.put("parentMemberId", Long.toUnsignedString(p.parentMemberId()));
        }
        if (p.grandparentMemberId() != null) {
            json.put("grandparentMemberId", Long.toUnsignedString(p.grandparentMemberId()));
        }
        return json;
    }

    public static JsonObject distributorPage(PageResult<DistributorProfile> page) {
        var items = new JsonArray();
        for (DistributorProfile p : page.items()) {
            items.add(distributorProfile(p));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
    }

    public static JsonObject distributionOrder(DistributionOrder o) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(o.id()))
                .put("tenantId", o.tenantId())
                .put("orderId", Long.toUnsignedString(o.orderId()))
                .put("orderNo", o.orderNo())
                .put("payOrderNo", o.payOrderNo())
                .put("buyerMemberId", Long.toUnsignedString(o.buyerMemberId()))
                .put("beneficiaryMemberId", Long.toUnsignedString(o.beneficiaryMemberId()))
                .put("level", o.level())
                .put("commissionBaseCents", o.commissionBaseCents())
                .put("commissionBps", o.commissionBps())
                .put("commissionCents", o.commissionCents())
                .put("ledgerHoldId", o.ledgerHoldId())
                .put("status", o.status())
                .put("freezeUntil", utc(o.freezeUntil()))
                .put("createdAt", utc(o.createdAt()));
        if (o.settledAt() != null) {
            json.put("settledAt", utc(o.settledAt()));
        }
        if (o.releasedAt() != null) {
            json.put("releasedAt", utc(o.releasedAt()));
        }
        if (o.releaseReason() != null) {
            json.put("releaseReason", o.releaseReason());
        }
        return json;
    }

    public static JsonObject distributionOrderPage(PageResult<DistributionOrder> page) {
        var items = new JsonArray();
        for (DistributionOrder o : page.items()) {
            items.add(distributionOrder(o));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
    }

    public static JsonObject distributionConfig(DistributionConfig cfg) {
        return new JsonObject()
                .put("tenantId", cfg.tenantId())
                .put("enabled", cfg.enabled())
                .put("level1Bps", cfg.level1Bps())
                .put("level2Bps", cfg.level2Bps())
                .put("freezeDays", cfg.freezeDays())
                .put("updatedAt", utc(cfg.updatedAt()));
    }

    public static JsonObject opsSlot(OpsSlot slot) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(slot.id()))
                .put("tenantId", slot.tenantId())
                .put("slotType", slot.slotType().name())
                .put("title", slot.title())
                .put("sortOrder", slot.sortOrder())
                .put("status", slot.status())
                .put("version", slot.version())
                .put("createdAt", utc(slot.createdAt()))
                .put("updatedAt", utc(slot.updatedAt()));
        if (slot.subtitle() != null) {
            json.put("subtitle", slot.subtitle());
        }
        if (slot.imageUrl() != null) {
            json.put("imageUrl", slot.imageUrl());
        }
        if (slot.linkUrl() != null) {
            json.put("linkUrl", slot.linkUrl());
        }
        if (slot.spuId() != null) {
            json.put("spuId", Long.toUnsignedString(slot.spuId()));
        }
        if (slot.startAt() != null) {
            json.put("startAt", utc(slot.startAt()));
        }
        if (slot.endAt() != null) {
            json.put("endAt", utc(slot.endAt()));
        }
        return json;
    }

    public static JsonObject opsSlotList(List<OpsSlot> slots) {
        var items = new JsonArray();
        for (OpsSlot slot : slots) {
            items.add(opsSlot(slot));
        }
        return new JsonObject().put("items", items);
    }

    public static JsonObject opsSlotPage(PageResult<OpsSlot> page) {
        var items = new JsonArray();
        for (OpsSlot slot : page.items()) {
            items.add(opsSlot(slot));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
    }

    public static JsonObject platformAgreement(PlatformAgreement a) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(a.id()))
                .put("tenantId", a.tenantId())
                .put("agreementCode", a.agreementCode())
                .put("title", a.title())
                .put("content", a.content())
                .put("versionNo", a.versionNo())
                .put("status", a.status())
                .put("updatedAt", utc(a.updatedAt()));
        if (a.publishedAt() != null) {
            json.put("publishedAt", utc(a.publishedAt()));
        }
        return json;
    }

    public static JsonObject platformAgreementList(List<PlatformAgreement> agreements) {
        var items = new JsonArray();
        for (PlatformAgreement a : agreements) {
            items.add(platformAgreement(a));
        }
        return new JsonObject().put("items", items);
    }

    public static JsonObject invoiceTitle(MemberInvoiceTitle t) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(t.id()))
                .put("memberId", Long.toUnsignedString(t.memberId()))
                .put("titleType", t.titleType().name())
                .put("titleName", t.titleName())
                .put("isDefault", t.isDefault())
                .put("version", t.version())
                .put("createdAt", utc(t.createdAt()))
                .put("updatedAt", utc(t.updatedAt()));
        putIfNonNull(json, "taxNo", t.taxNo());
        putIfNonNull(json, "registerAddress", t.registerAddress());
        putIfNonNull(json, "registerPhone", t.registerPhone());
        putIfNonNull(json, "bankName", t.bankName());
        putIfNonNull(json, "bankAccount", t.bankAccount());
        return json;
    }

    public static JsonObject invoiceTitleList(List<MemberInvoiceTitle> titles) {
        var items = new JsonArray();
        for (MemberInvoiceTitle t : titles) {
            items.add(invoiceTitle(t));
        }
        return new JsonObject().put("items", items);
    }

    public static JsonObject invoiceRequest(InvoiceRequest inv) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(inv.id()))
                .put("invoiceNo", inv.invoiceNo())
                .put("orderId", Long.toUnsignedString(inv.orderId()))
                .put("orderNo", inv.orderNo())
                .put("memberId", Long.toUnsignedString(inv.memberId()))
                .put("merchantId", Long.toUnsignedString(inv.merchantId()))
                .put("titleType", inv.titleType().name())
                .put("titleName", inv.titleName())
                .put("amountCents", inv.amountCents())
                .put("status", inv.status().name())
                .put("version", inv.version())
                .put("createdAt", utc(inv.createdAt()))
                .put("updatedAt", utc(inv.updatedAt()));
        putIfNonNull(json, "taxNo", inv.taxNo());
        putIfNonNull(json, "registerAddress", inv.registerAddress());
        putIfNonNull(json, "registerPhone", inv.registerPhone());
        putIfNonNull(json, "bankName", inv.bankName());
        putIfNonNull(json, "bankAccount", inv.bankAccount());
        putIfNonNull(json, "buyerEmail", inv.buyerEmail());
        putIfNonNull(json, "pdfObjectKey", inv.pdfObjectKey());
        putIfNonNull(json, "pdfUrl", inv.pdfUrl());
        putIfNonNull(json, "invoiceCode", inv.invoiceCode());
        putIfNonNull(json, "invoiceNumber", inv.invoiceNumber());
        putIfNonNull(json, "redInvoiceCode", inv.redInvoiceCode());
        putIfNonNull(json, "redInvoiceNumber", inv.redInvoiceNumber());
        putIfNonNull(json, "redPdfObjectKey", inv.redPdfObjectKey());
        putIfNonNull(json, "redPdfUrl", inv.redPdfUrl());
        putIfNonNull(json, "gatewayCode", inv.gatewayCode());
        putIfNonNull(json, "gatewaySerialNo", inv.gatewaySerialNo());
        putIfNonNull(json, "rejectReason", inv.rejectReason());
        putIfNonNull(json, "issuedAt", inv.issuedAt());
        putIfNonNull(json, "redFlushRequiredAt", inv.redFlushRequiredAt());
        putIfNonNull(json, "redFlushedAt", inv.redFlushedAt());
        putIfNonNull(json, "rejectedAt", inv.rejectedAt());
        return json;
    }

    private static void putIfNonNull(JsonObject json, String key, String value) {
        if (value != null) {
            json.put(key, value);
        }
    }

    private static void putIfNonNull(JsonObject json, String key, Instant value) {
        if (value != null) {
            json.put(key, utc(value));
        }
    }

    public static JsonObject invoiceRequestPage(PageResult<InvoiceRequest> page) {
        var items = new JsonArray();
        for (InvoiceRequest inv : page.items()) {
            items.add(invoiceRequest(inv));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
    }
}
