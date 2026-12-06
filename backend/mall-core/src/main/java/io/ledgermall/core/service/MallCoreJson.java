package io.ledgermall.core.service;

import io.ledgermall.core.model.FinancialOverview;
import io.ledgermall.core.model.GuaranteeService;
import io.ledgermall.core.model.LogisticsTrackNode;
import io.ledgermall.core.model.LogisticsTrackingResult;
import io.ledgermall.core.model.MediaAsset;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ProductReview;
import io.ledgermall.core.model.ProductSalesRankItem;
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
}
