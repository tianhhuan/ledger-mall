package io.ledgermall.extension;

import io.ledgermall.core.internal.DefaultLogisticsService;
import io.ledgermall.core.model.LogisticsTrackNode;
import io.ledgermall.core.spi.LogisticsTrackingPort;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Stateless async WebClient-based logistics tracking adapter with deterministic offline mock fallback.
 */
public final class WebClientLogisticsProvider implements LogisticsTrackingPort {
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    public record LogisticsConfig(String endpoint, String apiKey, String customer) {
        public boolean isRemoteConfigured() {
            return endpoint != null && !endpoint.isBlank();
        }
    }

    private final WebClient webClient;
    private final LogisticsConfig config;

    public WebClientLogisticsProvider(Vertx vertx, LogisticsConfig config) {
        Objects.requireNonNull(vertx, "vertx");
        this.config = Objects.requireNonNull(config, "config");
        this.webClient = WebClient.create(vertx, new WebClientOptions()
                .setConnectTimeout(5_000)
                .setIdleTimeout(10));
    }

    @Override
    public Future<UpstreamTrackResult> queryTracks(String carrierCode, String trackingNo, String phoneTail4) {
        if (!config.isRemoteConfigured()) {
            return Future.succeededFuture(offlineMockTracks(carrierCode, trackingNo, phoneTail4));
        }

        JsonObject payload = new JsonObject()
                .put("carrierCode", carrierCode)
                .put("trackingNo", trackingNo);
        if (phoneTail4 != null && !phoneTail4.isBlank()) {
            payload.put("phoneTail4", phoneTail4);
        }
        if (config.customer() != null && !config.customer().isBlank()) {
            payload.put("customer", config.customer().strip());
        }

        var req = webClient.postAbs(config.endpoint().strip())
                .putHeader("Content-Type", "application/json");
        if (config.apiKey() != null && !config.apiKey().isBlank()) {
            req.putHeader("X-Logistics-Key", config.apiKey().strip());
        }
        return req.sendJsonObject(payload).compose(resp -> {
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return Future.failedFuture(new IllegalStateException(
                        "Upstream logistics API returned HTTP " + resp.statusCode()));
            }
            JsonObject body = resp.bodyAsJsonObject();
            if (body == null) {
                return Future.failedFuture(new IllegalStateException("Upstream logistics API returned empty JSON"));
            }
            return Future.succeededFuture(parseUpstreamResponse(body));
        });
    }

    private static UpstreamTrackResult parseUpstreamResponse(JsonObject body) {
        boolean delivered = body.getBoolean("delivered", false)
                || "1".equals(String.valueOf(body.getValue("ischeck")))
                || "3".equals(String.valueOf(body.getValue("state")))
                || "DELIVERED".equalsIgnoreCase(body.getString("trackingState"));
        String trackingState = body.getString("trackingState");
        if (trackingState == null || trackingState.isBlank()) {
            trackingState = delivered ? "DELIVERED" : "IN_TRANSIT";
        }
        JsonArray arr = body.getJsonArray("tracks");
        if (arr == null) {
            arr = body.getJsonArray("data", new JsonArray());
        }
        var nodes = new ArrayList<LogisticsTrackNode>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonObject item = arr.getJsonObject(i);
            String occurredAt = item.getString("occurredAt",
                    item.getString("ftime", item.getString("time", UTC_MILLIS.format(Instant.now()))));
            String context = item.getString("context", item.getString("status", ""));
            String location = item.getString("location", item.getString("areaName"));
            String statusCode = item.getString("statusCode", delivered && i == 0 ? "DELIVERED" : "IN_TRANSIT");
            nodes.add(new LogisticsTrackNode(occurredAt, context, location, statusCode));
        }
        return new UpstreamTrackResult(trackingState, delivered, nodes);
    }

    private static UpstreamTrackResult offlineMockTracks(String carrierCode, String trackingNo, String phoneTail4) {
        String upper = trackingNo == null ? "" : trackingNo.toUpperCase(Locale.ROOT);
        boolean delivered = upper.contains("DELIVERED") || upper.endsWith("SIGN") || upper.endsWith("DLV");
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        String sfNote = DefaultLogisticsService.isShunfengFamily(carrierCode) && phoneTail4 != null
                ? "（收件人手机尾号" + phoneTail4 + "核验通过）"
                : "";
        var nodes = new ArrayList<LogisticsTrackNode>();
        if (delivered) {
            nodes.add(new LogisticsTrackNode(
                    UTC_MILLIS.format(now.minus(1, ChronoUnit.HOURS)),
                    "快件已签收，签收人：本人" + sfNote,
                    "杭州市西湖区网点",
                    "DELIVERED"));
            nodes.add(new LogisticsTrackNode(
                    UTC_MILLIS.format(now.minus(5, ChronoUnit.HOURS)),
                    "快件正在派送中，请保持电话畅通",
                    "杭州市西湖区营业部",
                    "OUT_FOR_DELIVERY"));
        }
        nodes.add(new LogisticsTrackNode(
                UTC_MILLIS.format(now.minus(12, ChronoUnit.HOURS)),
                "快件已到达杭州转运中心" + sfNote,
                "杭州转运中心",
                "IN_TRANSIT"));
        nodes.add(new LogisticsTrackNode(
                UTC_MILLIS.format(now.minus(24, ChronoUnit.HOURS)),
                "商家已发货，揽收员已揽件",
                "上海市青浦区揽收部",
                "PICKED_UP"));
        return new UpstreamTrackResult(delivered ? "DELIVERED" : "IN_TRANSIT", delivered, List.copyOf(nodes));
    }
}
