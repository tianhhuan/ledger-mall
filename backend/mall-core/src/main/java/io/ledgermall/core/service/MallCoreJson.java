package io.ledgermall.core.service;

import io.ledgermall.core.model.LogisticsTrackNode;
import io.ledgermall.core.model.LogisticsTrackingResult;
import io.ledgermall.core.model.MediaAsset;
import io.ledgermall.core.spi.ObjectStoragePort.PresignedUpload;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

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

    public static String utc(Instant instant) {
        return UTC_MILLIS.format(instant.truncatedTo(ChronoUnit.MILLIS));
    }
}
