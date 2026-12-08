package io.ledgermall.channels;

import io.ledgermall.core.spi.MallCachePort;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Pure non-blocking WeChat MiniProgram Shipping Information Upload client
 * ({@code /wxa/sec/order/upload_shipping_info}) with Redis {@code access_token} caching
 * strictly isolated by {@code REDIS_KEY_PREFIX}.
 */
public final class WechatShippingClient {
    private static final DateTimeFormatter RFC3339_FMT = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private static final int MAX_ITEM_DESC_LEN = 120;

    private static final Map<String, String> EXPRESS_COMPANY_MAP = Map.ofEntries(
            Map.entry("shunfeng", "SF"),
            Map.entry("sf", "SF"),
            Map.entry("yuantong", "YTO"),
            Map.entry("yto", "YTO"),
            Map.entry("zhongtong", "ZTO"),
            Map.entry("zto", "ZTO"),
            Map.entry("shentong", "STO"),
            Map.entry("sto", "STO"),
            Map.entry("yunda", "YD"),
            Map.entry("yd", "YD"),
            Map.entry("jd", "JD"),
            Map.entry("jingdong", "JD"),
            Map.entry("jtexpress", "JT"),
            Map.entry("jt", "JT"),
            Map.entry("ems", "EMS"),
            Map.entry("youzhengguonei", "YZPY"),
            Map.entry("yzpy", "YZPY"),
            Map.entry("debangwuliu", "DBL"),
            Map.entry("debangkuaidi", "DBL"),
            Map.entry("dbl", "DBL"),
            Map.entry("huitongkuaidi", "HTKY"),
            Map.entry("baishiwuliu", "HTKY"),
            Map.entry("htky", "HTKY"),
            Map.entry("tiantian", "TTKDEX"),
            Map.entry("ttkdex", "TTKDEX"),
            Map.entry("zhaijisong", "ZJS"),
            Map.entry("zjs", "ZJS"),
            Map.entry("kuayue", "KY"),
            Map.entry("ky", "KY"),
            Map.entry("annengwuliu", "ANE"),
            Map.entry("ane", "ANE"),
            Map.entry("youshuwuliu", "UC"),
            Map.entry("uc", "UC"),
            Map.entry("suer", "SURE"),
            Map.entry("sure", "SURE"),
            Map.entry("guotongkuaidi", "GTO"),
            Map.entry("gto", "GTO"),
            Map.entry("lianbangkuaidi", "FEDEX"),
            Map.entry("fedex", "FEDEX"),
            Map.entry("dhl", "DHL"),
            Map.entry("ups", "UPS")
    );

    private static final Set<String> KNOWN_WECHAT_CODES = Set.copyOf(EXPRESS_COMPANY_MAP.values());

    public record WechatMiniAppShippingConfig(
            String miniAppId,
            String miniAppSecret,
            String mchId,
            String baseUrl) {
        public boolean isConfigured() {
            return miniAppId != null && !miniAppId.isBlank()
                    && miniAppSecret != null && !miniAppSecret.isBlank();
        }
    }

    public record UploadShippingCommand(
            String transactionId,
            String outTradeNo,
            String openId,
            String carrierCode,
            String trackingNo,
            String receiverMobile,
            String itemDesc,
            boolean isAllDelivered) {}

    public record UploadShippingResult(
            boolean success,
            int errcode,
            String errmsg,
            String requestJson,
            String responseJson) {}

    private final WebClient webClient;
    private final WechatMiniAppShippingConfig config;
    private final MallCachePort cachePort;

    public WechatShippingClient(Vertx vertx, WechatMiniAppShippingConfig config, MallCachePort cachePort) {
        Objects.requireNonNull(vertx, "vertx");
        this.config = Objects.requireNonNull(config, "config");
        this.cachePort = cachePort == null ? MallCachePort.NOOP : cachePort;
        this.webClient = WebClient.create(vertx, new WebClientOptions()
                .setConnectTimeout(5_000)
                .setIdleTimeout(15));
    }

    public static WechatMiniAppShippingConfig loadConfig(Function<String, String> lookup) {
        Objects.requireNonNull(lookup, "lookup");
        String miniAppId = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_MINIAPP_APP_ID"));
        if (miniAppId == null) {
            miniAppId = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_APP_ID"));
        }
        String miniAppSecret = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_MINIAPP_APP_SECRET"));
        String mchId = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_MCH_ID"));
        String baseUrl = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_API_BASE_URL"));
        if (baseUrl == null) {
            baseUrl = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_OAUTH_BASE_URL"));
        }
        if (baseUrl == null) {
            baseUrl = "https://api.weixin.qq.com";
        }
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        return new WechatMiniAppShippingConfig(miniAppId, miniAppSecret, mchId, baseUrl);
    }

    public boolean isConfigured() {
        return config.isConfigured();
    }

    public String accessTokenCacheKey() {
        return cachePort.prefix() + "wechat:miniapp:access_token:" + config.miniAppId();
    }

    public static String mapExpressCompany(String carrierCode) {
        if (carrierCode == null || carrierCode.isBlank()) {
            return "OTHERS";
        }
        String normalized = carrierCode.strip().toLowerCase(Locale.ROOT);
        String mapped = EXPRESS_COMPANY_MAP.get(normalized);
        if (mapped != null) {
            return mapped;
        }
        String upper = carrierCode.strip().toUpperCase(Locale.ROOT);
        return KNOWN_WECHAT_CODES.contains(upper) ? upper : "OTHERS";
    }

    public static String maskReceiverMobile(String mobile) {
        if (mobile == null || mobile.isBlank()) {
            return "";
        }
        String trimmed = mobile.strip();
        int len = trimmed.length();
        if (len <= 4) {
            return "*".repeat(len);
        }
        if (len <= 7) {
            return trimmed.substring(0, 2) + "*".repeat(len - 4) + trimmed.substring(len - 2);
        }
        return trimmed.substring(0, 3) + "*".repeat(len - 7) + trimmed.substring(len - 4);
    }

    public static String buildItemDesc(List<String> titles) {
        if (titles == null || titles.isEmpty()) {
            return "商城商品";
        }
        var sb = new StringBuilder();
        for (String title : titles) {
            if (title == null || title.isBlank()) {
                continue;
            }
            String clean = title.replaceAll("[\\r\\n\\t]+", " ").strip();
            if (clean.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append("; ");
            }
            sb.append(clean);
            if (sb.length() >= MAX_ITEM_DESC_LEN) {
                break;
            }
        }
        if (sb.isEmpty()) {
            return "商城商品";
        }
        if (sb.length() > MAX_ITEM_DESC_LEN) {
            return sb.substring(0, MAX_ITEM_DESC_LEN - 3) + "...";
        }
        return sb.toString();
    }

    public Future<UploadShippingResult> uploadShippingInfo(UploadShippingCommand cmd) {
        Objects.requireNonNull(cmd, "cmd");
        if (!isConfigured()) {
            return Future.failedFuture(new IllegalStateException("WeChat MiniApp shipping client is not configured"));
        }
        JsonObject payload = buildRequestPayload(cmd);
        String requestJson = payload.encode();
        return getAccessToken(false).compose(token -> postUpload(token, payload, requestJson).compose(result -> {
            if (!result.success() && (result.errcode() == 40001 || result.errcode() == 42001)) {
                return cachePort.delete(accessTokenCacheKey())
                        .recover(ignored -> Future.succeededFuture())
                        .compose(v -> getAccessToken(true))
                        .compose(freshToken -> postUpload(freshToken, payload, requestJson));
            }
            return Future.succeededFuture(result);
        }));
    }

    private Future<UploadShippingResult> postUpload(String accessToken, JsonObject payload, String requestJson) {
        String url = config.baseUrl() + "/wxa/sec/order/upload_shipping_info?access_token=" + urlEncode(accessToken);
        return webClient.postAbs(url)
                .putHeader("Content-Type", "application/json")
                .sendJsonObject(payload)
                .compose(resp -> {
                    String body = resp.bodyAsString();
                    if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                        return Future.succeededFuture(new UploadShippingResult(
                                false, resp.statusCode(),
                                "HTTP " + resp.statusCode() + ": " + truncate(body, 256),
                                requestJson, body));
                    }
                    JsonObject json = parseJsonObject(body);
                    int errcode = json.getInteger("errcode", -1);
                    String errmsg = json.getString("errmsg", "");
                    return Future.succeededFuture(new UploadShippingResult(
                            errcode == 0, errcode, errmsg, requestJson, body));
                });
    }

    private Future<String> getAccessToken(boolean forceRefresh) {
        String cacheKey = accessTokenCacheKey();
        Future<String> cachedFuture = forceRefresh
                ? Future.succeededFuture(null)
                : cachePort.get(cacheKey).recover(ignored -> Future.succeededFuture(null));

        return cachedFuture.compose(cached -> {
            if (cached != null && !cached.isBlank()) {
                return Future.succeededFuture(cached);
            }
            String url = config.baseUrl()
                    + "/cgi-bin/token?grant_type=client_credential"
                    + "&appid=" + urlEncode(config.miniAppId())
                    + "&secret=" + urlEncode(config.miniAppSecret());
            return webClient.getAbs(url)
                    .send()
                    .compose(resp -> {
                        String body = resp.bodyAsString();
                        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                            return Future.failedFuture(new IllegalStateException(
                                    "WeChat token HTTP " + resp.statusCode() + ": " + truncate(body, 256)));
                        }
                        JsonObject json = parseJsonObject(body);
                        String token = json.getString("access_token");
                        if (token == null || token.isBlank()) {
                            int errcode = json.getInteger("errcode", -1);
                            String errmsg = json.getString("errmsg", "missing access_token");
                            return Future.failedFuture(new IllegalStateException(
                                    "WeChat token error " + errcode + ": " + errmsg));
                        }
                        long expiresIn = json.getLong("expires_in", 7200L);
                        long ttlSeconds = Math.max(60L, expiresIn - 300L);
                        return cachePort.set(cacheKey, token, ttlSeconds)
                                .recover(ignored -> Future.succeededFuture())
                                .map(token);
                    });
        });
    }

    private JsonObject buildRequestPayload(UploadShippingCommand cmd) {
        var orderKey = new JsonObject();
        if (cmd.transactionId() != null && !cmd.transactionId().isBlank()) {
            orderKey.put("order_number_type", 2)
                    .put("transaction_id", cmd.transactionId().strip());
        } else {
            orderKey.put("order_number_type", 1)
                    .put("out_trade_no", cmd.outTradeNo().strip());
            if (config.mchId() != null && !config.mchId().isBlank()) {
                orderKey.put("mchid", config.mchId().strip());
            }
        }

        var shippingItem = new JsonObject()
                .put("tracking_no", cmd.trackingNo().strip())
                .put("express_company", mapExpressCompany(cmd.carrierCode()))
                .put("item_desc", cmd.itemDesc() == null || cmd.itemDesc().isBlank() ? "商城商品" : cmd.itemDesc());
        String maskedMobile = maskReceiverMobile(cmd.receiverMobile());
        if (!maskedMobile.isEmpty()) {
            shippingItem.put("contact", new JsonObject().put("receiver_contact", maskedMobile));
        }

        var payload = new JsonObject()
                .put("order_key", orderKey)
                .put("logistics_type", 1)
                .put("delivery_mode", cmd.isAllDelivered() ? 1 : 2)
                .put("shipping_list", new JsonArray().add(shippingItem))
                .put("upload_time", RFC3339_FMT.format(Instant.now().atOffset(ZoneOffset.UTC)))
                .put("payer", new JsonObject().put("openid", cmd.openId().strip()));
        if (!cmd.isAllDelivered()) {
            payload.put("is_all_delivered", false);
        }
        return payload;
    }

    private static JsonObject parseJsonObject(String body) {
        if (body == null || body.isBlank()) {
            return new JsonObject();
        }
        try {
            return new JsonObject(body);
        } catch (Exception ex) {
            return new JsonObject().put("errcode", -1).put("errmsg", truncate(body, 256));
        }
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String trimOrNull(String val) {
        if (val == null) {
            return null;
        }
        String trimmed = val.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncate(String val, int maxLen) {
        if (val == null) {
            return "";
        }
        return val.length() <= maxLen ? val : val.substring(0, maxLen);
    }
}
