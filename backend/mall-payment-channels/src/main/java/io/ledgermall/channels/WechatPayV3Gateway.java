package io.ledgermall.channels;

import io.ledgermall.channels.PaymentChannelConfigLoader.WechatPayConfig;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.PaymentGateway;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.zip.GZIPInputStream;

/**
 * Pure non-blocking WeChat Pay V3 PaymentGateway implementation (JSON + RSA-SHA256 + AEAD_AES_256_GCM).
 * Supports NATIVE, H5, and JSAPI (with openId), PUB_KEY_ID_ priority + platform cert rotation,
 * 4-state async refunds, order/refund inquiry, order close, and T+1 bill download.
 */
public final class WechatPayV3Gateway implements PaymentGateway {
    public static final String CHANNEL_CODE = "WECHAT_PAY";
    private static final DateTimeFormatter WX_TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
    private static final DateTimeFormatter RFC3339_FMT = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private final WebClient webClient;
    private final WechatPayConfig config;

    public WechatPayV3Gateway(Vertx vertx, WechatPayConfig config) {
        Objects.requireNonNull(vertx, "vertx");
        this.config = Objects.requireNonNull(config, "config");
        this.webClient = WebClient.create(vertx, new WebClientOptions()
                .setConnectTimeout(5_000)
                .setIdleTimeout(15));
    }

    @Override
    public String channelCode() {
        return CHANNEL_CODE;
    }

    @Override
    public boolean isConfigured() {
        return config.isConfigured();
    }

    @Override
    public String credentialMode() {
        return config.credentialMode();
    }

    @Override
    public List<String> supportedTradeTypes() {
        return List.of("NATIVE", "H5", "JSAPI");
    }

    @Override
    public Future<PaymentInitiation> createPayment(MallScope scope, CreatePaymentRequest request) {
        if (!isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel", "WECHAT_PAY is not configured"));
        }
        String tradeType = request.tradeType() == null || request.tradeType().isBlank()
                ? "NATIVE"
                : request.tradeType().strip().toUpperCase(Locale.ROOT);
        if ("JSAPI".equals(tradeType) && (request.openId() == null || request.openId().isBlank())) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "openId", "openId is required for WeChat JSAPI payment"));
        }
        String path = switch (tradeType) {
            case "NATIVE" -> "/v3/pay/transactions/native";
            case "H5" -> "/v3/pay/transactions/h5";
            case "JSAPI" -> "/v3/pay/transactions/jsapi";
            default -> throw new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "tradeType", "Unsupported WECHAT_PAY tradeType: " + tradeType);
        };

        var payload = new JsonObject()
                .put("appid", config.appId())
                .put("mchid", config.mchId())
                .put("description", request.subject() == null || request.subject().isBlank()
                        ? "LedgerMall Order " + request.payOrderNo() : request.subject())
                .put("out_trade_no", request.payOrderNo())
                .put("time_expire", RFC3339_FMT.format(request.expiresAt().atOffset(ZoneOffset.UTC)))
                .put("amount", new JsonObject()
                        .put("total", request.amountCents())
                        .put("currency", request.currency()));
        if (config.notifyUrl() != null && !config.notifyUrl().isBlank()) {
            payload.put("notify_url", config.notifyUrl());
        }
        if ("JSAPI".equals(tradeType)) {
            payload.put("payer", new JsonObject().put("openid", request.openId().strip()));
        } else if ("H5".equals(tradeType)) {
            payload.put("scene_info", new JsonObject()
                    .put("payer_client_ip", request.clientIp() == null || request.clientIp().isBlank()
                            ? "127.0.0.1" : request.clientIp().strip())
                    .put("h5_info", new JsonObject().put("type", "Wap")));
        }

        return sendSignedJson(HttpMethod.POST, path, payload.encode()).compose(resp -> {
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.CONFLICT, "payChannel",
                        "WeChat Pay createPayment failed (" + resp.statusCode() + "): " + resp.bodyAsString()));
            }
            JsonObject json = resp.bodyAsJsonObject();
            if ("NATIVE".equals(tradeType)) {
                String codeUrl = json.getString("code_url", "");
                return Future.succeededFuture(new PaymentInitiation(
                        CHANNEL_CODE, request.payOrderNo(), codeUrl,
                        Map.of("tradeType", "NATIVE", "codeUrl", codeUrl)));
            }
            if ("H5".equals(tradeType)) {
                String h5Url = json.getString("h5_url", "");
                return Future.succeededFuture(new PaymentInitiation(
                        CHANNEL_CODE, request.payOrderNo(), h5Url,
                        Map.of("tradeType", "H5", "h5Url", h5Url)));
            }
            String prepayId = json.getString("prepay_id");
            if (prepayId == null || prepayId.isBlank()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.CONFLICT, "payChannel", "WeChat JSAPI response missing prepay_id"));
            }
            Map<String, Object> jsapiParams = WechatPayV3Crypto.signJsapiPayParams(
                    config.appId(), prepayId, config.merchantPrivateKey());
            return Future.succeededFuture(new PaymentInitiation(
                    CHANNEL_CODE, prepayId, "", jsapiParams));
        });
    }

    @Override
    public Future<VerifiedPaymentCallback> verifyAndParseCallback(MallScope scope, RawPaymentCallback callback) {
        if (!isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel", "WECHAT_PAY is not configured"));
        }
        return verifyAndDecryptEnvelope(callback).map(decrypted -> {
            JsonObject tx = new JsonObject(decrypted.plaintext());
            String payOrderNo = tx.getString("out_trade_no");
            String tradeNo = tx.getString("transaction_id");
            String tradeState = tx.getString("trade_state", "");
            JsonObject amt = tx.getJsonObject("amount");
            long total = amt == null ? 0L : amt.getLong("total", 0L);
            String currency = amt == null ? "CNY" : amt.getString("currency", "CNY");
            String successTime = tx.getString("success_time");
            Instant paidAt = parseTimeOrNow(successTime);
            CallbackPaymentStatus status = switch (tradeState.toUpperCase(Locale.ROOT)) {
                case "SUCCESS" -> CallbackPaymentStatus.SUCCEEDED;
                case "CLOSED", "REVOKED", "PAYERROR" -> CallbackPaymentStatus.FAILED;
                default -> CallbackPaymentStatus.PENDING;
            };
            if ((tradeNo == null || tradeNo.isBlank()) && status != CallbackPaymentStatus.SUCCEEDED) {
                tradeNo = "WX-" + payOrderNo;
            }
            return new VerifiedPaymentCallback(
                    payOrderNo, tradeNo, total, currency, status, paidAt,
                    decrypted.plaintext(), decrypted.eventId());
        });
    }

    @Override
    public Future<GatewayOrderQueryResult> queryOrder(MallScope scope, GatewayOrderQueryRequest request) {
        if (!isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel", "WECHAT_PAY is not configured"));
        }
        String path = "/v3/pay/transactions/out-trade-no/" + request.payOrderNo() + "?mchid=" + config.mchId();
        return sendSignedJson(HttpMethod.GET, path, null).compose(resp -> {
            if (resp.statusCode() == 404) {
                return Future.succeededFuture(new GatewayOrderQueryResult(
                        request.payOrderNo(), request.gatewayTradeNo(), CallbackPaymentStatus.FAILED,
                        0L, "CNY", null, "ORDER_NOT_FOUND"));
            }
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return Future.failedFuture(new IllegalStateException(
                        "WeChat queryOrder HTTP " + resp.statusCode() + ": " + resp.bodyAsString()));
            }
            JsonObject tx = resp.bodyAsJsonObject();
            String tradeState = tx.getString("trade_state", "");
            String tradeNo = tx.getString("transaction_id", request.gatewayTradeNo());
            JsonObject amt = tx.getJsonObject("amount");
            long total = amt == null ? 0L : amt.getLong("total", 0L);
            String currency = amt == null ? "CNY" : amt.getString("currency", "CNY");
            CallbackPaymentStatus status = switch (tradeState.toUpperCase(Locale.ROOT)) {
                case "SUCCESS" -> CallbackPaymentStatus.SUCCEEDED;
                case "CLOSED", "REVOKED", "PAYERROR" -> CallbackPaymentStatus.FAILED;
                default -> CallbackPaymentStatus.PENDING;
            };
            return Future.succeededFuture(new GatewayOrderQueryResult(
                    request.payOrderNo(), tradeNo, status, total, currency,
                    parseTimeOrNull(tx.getString("success_time")), tx.getString("trade_state_desc")));
        });
    }

    @Override
    public Future<GatewayCloseResult> closeOrder(MallScope scope, GatewayCloseRequest request) {
        if (!isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel", "WECHAT_PAY is not configured"));
        }
        String path = "/v3/pay/transactions/out-trade-no/" + request.payOrderNo() + "/close";
        String body = new JsonObject().put("mchid", config.mchId()).encode();
        return sendSignedJson(HttpMethod.POST, path, body).map(resp -> {
            if (resp.statusCode() == 204 || (resp.statusCode() >= 200 && resp.statusCode() < 300)) {
                return new GatewayCloseResult(request.payOrderNo(), true, null);
            }
            return new GatewayCloseResult(request.payOrderNo(), false,
                    "HTTP " + resp.statusCode() + ": " + resp.bodyAsString());
        });
    }

    @Override
    public Future<GatewayRefundResult> refund(MallScope scope, GatewayRefundRequest request) {
        if (!isConfigured()) {
            return Future.succeededFuture(new GatewayRefundResult(
                    request.refundNo(), null, GatewayStatus.FAILED,
                    "CHANNEL_UNCONFIGURED", "WECHAT_PAY is not configured", null));
        }
        var payload = new JsonObject()
                .put("out_trade_no", request.payOrderNo())
                .put("out_refund_no", request.refundNo())
                .put("amount", new JsonObject()
                        .put("refund", request.refundAmountCents())
                        .put("total", request.totalOrderAmountCents())
                        .put("currency", "CNY"));
        if (request.reason() != null && !request.reason().isBlank()) {
            payload.put("reason", request.reason());
        }
        if (config.refundNotifyUrl() != null && !config.refundNotifyUrl().isBlank()) {
            payload.put("notify_url", config.refundNotifyUrl());
        }
        return sendSignedJson(HttpMethod.POST, "/v3/refund/domestic/refunds", payload.encode())
                .map(resp -> parseRefundResponse(request.refundNo(), resp))
                .recover(cause -> Future.succeededFuture(new GatewayRefundResult(
                        request.refundNo(), null, GatewayStatus.UNKNOWN,
                        "NETWORK_OR_TIMEOUT", cause.getMessage(), null)));
    }

    @Override
    public Future<GatewayRefundResult> queryRefund(MallScope scope, GatewayRefundQueryRequest request) {
        if (!isConfigured()) {
            return Future.succeededFuture(new GatewayRefundResult(
                    request.refundNo(), request.gatewayRefundNo(), GatewayStatus.UNKNOWN,
                    "CHANNEL_UNCONFIGURED", "WECHAT_PAY is not configured", null));
        }
        String path = "/v3/refund/domestic/refunds/" + request.refundNo();
        return sendSignedJson(HttpMethod.GET, path, null)
                .map(resp -> parseRefundResponse(request.refundNo(), resp))
                .recover(cause -> Future.succeededFuture(new GatewayRefundResult(
                        request.refundNo(), request.gatewayRefundNo(), GatewayStatus.UNKNOWN,
                        "NETWORK_OR_TIMEOUT", cause.getMessage(), null)));
    }

    @Override
    public Future<VerifiedRefundCallback> verifyAndParseRefundCallback(MallScope scope, RawPaymentCallback callback) {
        if (!isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel", "WECHAT_PAY is not configured"));
        }
        return verifyAndDecryptEnvelope(callback).map(decrypted -> {
            JsonObject rf = new JsonObject(decrypted.plaintext());
            String payOrderNo = rf.getString("out_trade_no");
            String refundNo = rf.getString("out_refund_no");
            String gwRefundNo = rf.getString("refund_id");
            String refundStatus = rf.getString("refund_status", "");
            JsonObject amt = rf.getJsonObject("amount");
            long refundCents = amt == null ? 0L : amt.getLong("refund", 0L);
            String currency = amt == null ? "CNY" : amt.getString("currency", "CNY");
            GatewayStatus status = switch (refundStatus.toUpperCase(Locale.ROOT)) {
                case "SUCCESS" -> GatewayStatus.SUCCEEDED;
                case "ABNORMAL", "CLOSED" -> GatewayStatus.FAILED;
                default -> GatewayStatus.PENDING;
            };
            return new VerifiedRefundCallback(
                    payOrderNo, refundNo, null, gwRefundNo, refundCents, currency,
                    status, parseTimeOrNull(rf.getString("success_time")),
                    decrypted.plaintext(), decrypted.eventId());
        });
    }

    @Override
    public Future<GatewayBillResult> downloadBill(MallScope scope, GatewayBillRequest request) {
        if (!isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel", "WECHAT_PAY is not configured"));
        }
        String billType = switch (request.billType().toUpperCase(Locale.ROOT)) {
            case "TRADE" -> "SUCCESS";
            case "REFUND" -> "REFUND";
            default -> "ALL";
        };
        String path = "/v3/bill/tradebill?bill_date=" + request.billDate() + "&bill_type=" + billType;
        return sendSignedJson(HttpMethod.GET, path, null).compose(resp -> {
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.CONFLICT, "billDate",
                        "WeChat tradebill failed (" + resp.statusCode() + "): " + resp.bodyAsString()));
            }
            JsonObject json = resp.bodyAsJsonObject();
            String downloadUrl = json.getString("download_url");
            if (downloadUrl == null || downloadUrl.isBlank()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.CONFLICT, "billDate", "WeChat tradebill missing download_url"));
            }
            URI uri = URI.create(downloadUrl);
            String canonical = uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
            String auth = WechatPayV3Crypto.buildAuthorizationHeader(
                    "GET", canonical, "", config.mchId(), config.mchSerialNo(), config.merchantPrivateKey());
            return webClient.requestAbs(HttpMethod.GET, downloadUrl)
                    .timeout(15_000L)
                    .putHeader("Authorization", auth)
                    .putHeader("Accept", "*/*")
                    .send()
                    .map(dlResp -> {
                        if (dlResp.statusCode() < 200 || dlResp.statusCode() >= 300) {
                            throw new MallException(MallErrorCode.CONFLICT, "billDate",
                                    "WeChat bill download failed (" + dlResp.statusCode() + ")");
                        }
                        String csv = decodeMaybeGzipUtf8(dlResp.body());
                        List<GatewayBillItem> items = parseWechatBillCsv(csv);
                        return new GatewayBillResult(CHANNEL_CODE, request.billDate(), request.billType(), items,
                                "rows=" + items.size());
                    });
        });
    }

    private Future<DecryptedEnvelope> verifyAndDecryptEnvelope(RawPaymentCallback callback) {
        if (callback == null || callback.rawBody() == null) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "body", "Callback payload is required"));
        }
        if (!WechatPayV3Crypto.verifySignature(callback.headers(), callback.rawBody(), config)) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_SIGNATURE_INVALID, "Wechatpay-Signature",
                    "Invalid WeChat Pay V3 callback signature"));
        }
        try {
            JsonObject envelope = new JsonObject(callback.rawBody());
            String eventId = envelope.getString("id");
            JsonObject resource = envelope.getJsonObject("resource");
            if (resource == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "resource", "Missing WeChat callback resource object"));
            }
            String associatedData = resource.getString("associated_data", "");
            String nonce = resource.getString("nonce");
            String ciphertext = resource.getString("ciphertext");
            String plaintext = WechatPayV3Crypto.decryptAesGcm(
                    config.apiV3Key(), associatedData, nonce, ciphertext);
            return Future.succeededFuture(new DecryptedEnvelope(eventId, plaintext));
        } catch (MallException mall) {
            return Future.failedFuture(mall);
        } catch (Exception ex) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_SIGNATURE_INVALID, "resource",
                    "Failed to decrypt WeChat Pay V3 callback payload: " + ex.getMessage()));
        }
    }

    private GatewayRefundResult parseRefundResponse(String refundNo, HttpResponse<Buffer> resp) {
        int code = resp.statusCode();
        if (code >= 500) {
            return new GatewayRefundResult(refundNo, null, GatewayStatus.UNKNOWN,
                    "HTTP_" + code, "WeChat refund upstream 5xx: " + resp.bodyAsString(), null);
        }
        if (code >= 400) {
            return new GatewayRefundResult(refundNo, null, GatewayStatus.FAILED,
                    "HTTP_" + code, "WeChat refund rejected: " + resp.bodyAsString(), null);
        }
        JsonObject json = resp.bodyAsJsonObject();
        String gwRefundNo = json.getString("refund_id");
        String statusStr = json.getString("status", "PROCESSING").toUpperCase(Locale.ROOT);
        GatewayStatus status = switch (statusStr) {
            case "SUCCESS" -> GatewayStatus.SUCCEEDED;
            case "ABNORMAL", "CLOSED" -> GatewayStatus.FAILED;
            default -> GatewayStatus.PENDING;
        };
        Instant refundedAt = status == GatewayStatus.SUCCEEDED ? parseTimeOrNow(json.getString("success_time")) : null;
        return new GatewayRefundResult(refundNo, gwRefundNo, status,
                status == GatewayStatus.FAILED ? statusStr : null,
                status == GatewayStatus.FAILED ? "WeChat refund status=" + statusStr : null,
                refundedAt);
    }

    private Future<HttpResponse<Buffer>> sendSignedJson(HttpMethod method, String pathWithQuery, String body) {
        String url = config.baseUrl() + pathWithQuery;
        String auth = WechatPayV3Crypto.buildAuthorizationHeader(
                method.name(), pathWithQuery, body == null ? "" : body,
                config.mchId(), config.mchSerialNo(), config.merchantPrivateKey());
        var req = webClient.requestAbs(method, url)
                .timeout(10_000L)
                .putHeader("Authorization", auth)
                .putHeader("Accept", "application/json")
                .putHeader("User-Agent", "LedgerMall-Vertx/1.0");
        if (config.hasPublicKey()) {
            req.putHeader("Wechatpay-Serial", config.publicKeyId());
        }
        Future<HttpResponse<Buffer>> future;
        if (body != null) {
            req.putHeader("Content-Type", "application/json");
            future = req.sendBuffer(Buffer.buffer(body, StandardCharsets.UTF_8.name()));
        } else {
            future = req.send();
        }
        return future.compose(resp -> {
            String sig = resp.getHeader(WechatPayV3Crypto.HEADER_SIGNATURE);
            if (sig != null && !sig.isBlank()) {
                var headersMap = new LinkedHashMap<String, String>();
                resp.headers().forEach(e -> headersMap.put(e.getKey(), e.getValue()));
                String rawRespBody = resp.bodyAsString();
                if (!WechatPayV3Crypto.verifySignature(headersMap, rawRespBody == null ? "" : rawRespBody, config)) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PAYMENT_SIGNATURE_INVALID, "Wechatpay-Signature",
                            "Invalid WeChat Pay V3 response signature"));
                }
            }
            return Future.succeededFuture(resp);
        });
    }

    private static String decodeMaybeGzipUtf8(Buffer body) {
        if (body == null || body.length() == 0) {
            return "";
        }
        byte[] bytes = body.getBytes();
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B) {
            try (var gis = new GZIPInputStream(new ByteArrayInputStream(bytes));
                 var out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = gis.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                }
                return out.toString(StandardCharsets.UTF_8);
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to decompress gzip WeChat bill", ex);
            }
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    static List<GatewayBillItem> parseWechatBillCsv(String csv) {
        var items = new ArrayList<GatewayBillItem>();
        if (csv == null || csv.isBlank()) {
            return items;
        }
        String[] lines = csv.split("\\r?\\n");
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.isEmpty() || line.startsWith("总交易单数") || !line.startsWith("`")) {
                continue;
            }
            String[] cols = splitWechatCsvLine(line);
            if (cols.length < 23) {
                continue;
            }
            Instant tradeTime = parseWxCsvTime(cols[0]);
            String wxOrderNo = cols[5];
            String mchOrderNo = cols[6];
            String tradeState = cols[9].toUpperCase(Locale.ROOT);
            long feeCents = Math.abs(AlipayRsa2Crypto.yuanStringToCents(cols[22]));
            if ("REFUND".equals(tradeState)) {
                String wxRefundNo = cols[14];
                String mchRefundNo = cols[15];
                long refundCents = AlipayRsa2Crypto.yuanStringToCents(cols[16]);
                items.add(new GatewayBillItem("REFUND", mchRefundNo, wxRefundNo, refundCents, feeCents, tradeTime));
            } else {
                long paidCents = AlipayRsa2Crypto.yuanStringToCents(cols[12]);
                items.add(new GatewayBillItem("PAY", mchOrderNo, wxOrderNo, paidCents, feeCents, tradeTime));
            }
        }
        return items;
    }

    private static String[] splitWechatCsvLine(String line) {
        String[] raw = line.split(",");
        for (int i = 0; i < raw.length; i++) {
            String s = raw[i].strip();
            if (s.startsWith("`")) {
                s = s.substring(1);
            }
            raw[i] = s;
        }
        return raw;
    }

    private static Instant parseWxCsvTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(raw.strip(), WX_TIME_FMT).toInstant(ZoneOffset.UTC);
        } catch (Exception ignored) {
            return parseTimeOrNull(raw);
        }
    }

    private static Instant parseTimeOrNow(String raw) {
        Instant parsed = parseTimeOrNull(raw);
        return parsed != null ? parsed : Instant.now();
    }

    private static Instant parseTimeOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.from(RFC3339_FMT.parse(raw.strip()));
        } catch (Exception ignored) {
            try {
                return Instant.parse(raw.strip());
            } catch (Exception ignored2) {
                return null;
            }
        }
    }

    private record DecryptedEnvelope(String eventId, String plaintext) {}
}
