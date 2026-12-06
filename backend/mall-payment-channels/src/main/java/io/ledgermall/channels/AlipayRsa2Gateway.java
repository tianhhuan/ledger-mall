package io.ledgermall.channels;

import io.ledgermall.channels.PaymentChannelConfigLoader.AlipayConfig;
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
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Pure non-blocking Alipay RSA2 PaymentGateway implementation (PC / WAP / QR face-to-face).
 * Enforces strict rsaCheckV1 signature verification BEFORE reading or dispatching payment/refund fields
 * (never processes refund_fee without prior rsaCheckV1 pass) and passes out_request_no = afterSaleNo on refunds.
 */
public final class AlipayRsa2Gateway implements PaymentGateway {
    public static final String CHANNEL_CODE = "ALIPAY";
    private static final DateTimeFormatter ALIPAY_TS_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);

    private final WebClient webClient;
    private final AlipayConfig config;

    public AlipayRsa2Gateway(Vertx vertx, AlipayConfig config) {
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
        return List.of("PC", "WAP", "QR");
    }

    @Override
    public Future<PaymentInitiation> createPayment(MallScope scope, CreatePaymentRequest request) {
        if (!isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel", "ALIPAY is not configured"));
        }
        String tradeType = normalizeTradeType(request.tradeType());
        if ("QR".equals(tradeType)) {
            var biz = new JsonObject()
                    .put("out_trade_no", request.payOrderNo())
                    .put("total_amount", AlipayRsa2Crypto.centsToYuanString(request.amountCents()))
                    .put("subject", request.subject() == null || request.subject().isBlank()
                            ? "LedgerMall Order " + request.payOrderNo() : request.subject())
                    .put("time_expire", formatAlipayTime(request.expiresAt()));
            return executeGatewayMethod("alipay.trade.precreate", biz, config.notifyUrl(), null).compose(resp -> {
                JsonObject node = extractResponseNode(resp, "alipay_trade_precreate_response");
                if (!"10000".equals(node.getString("code"))) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.CONFLICT, "payChannel",
                            "Alipay precreate failed: " + node.getString("sub_msg", node.getString("msg"))));
                }
                String qrCode = node.getString("qr_code", "");
                return Future.succeededFuture(new PaymentInitiation(
                        CHANNEL_CODE, request.payOrderNo(), qrCode,
                        Map.of("tradeType", "QR", "qrCode", qrCode)));
            });
        }

        String method = "WAP".equals(tradeType) ? "alipay.trade.wap.pay" : "alipay.trade.page.pay";
        String productCode = "WAP".equals(tradeType) ? "QUICK_WAP_WAY" : "FAST_INSTANT_TRADE_PAY";
        var biz = new JsonObject()
                .put("out_trade_no", request.payOrderNo())
                .put("total_amount", AlipayRsa2Crypto.centsToYuanString(request.amountCents()))
                .put("subject", request.subject() == null || request.subject().isBlank()
                        ? "LedgerMall Order " + request.payOrderNo() : request.subject())
                .put("product_code", productCode)
                .put("time_expire", formatAlipayTime(request.expiresAt()));

        String effectiveReturnUrl = request.returnUrl() != null && !request.returnUrl().isBlank()
                ? request.returnUrl().strip() : config.returnUrl();
        Map<String, String> signedParams = buildSignedParams(method, biz, config.notifyUrl(), effectiveReturnUrl);
        String redirectUrl = AlipayRsa2Crypto.buildRedirectUrl(config.gatewayUrl(), signedParams);
        String formHtml = AlipayRsa2Crypto.buildAutoSubmitFormHtml(config.gatewayUrl(), signedParams);
        return Future.succeededFuture(new PaymentInitiation(
                CHANNEL_CODE, request.payOrderNo(), redirectUrl,
                Map.of("tradeType", tradeType, "payUrl", redirectUrl, "formHtml", formHtml)));
    }

    @Override
    public Future<VerifiedPaymentCallback> verifyAndParseCallback(MallScope scope, RawPaymentCallback callback) {
        if (!isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel", "ALIPAY is not configured"));
        }
        Map<String, String> params = AlipayRsa2Crypto.parseFormUrlEncoded(callback == null ? "" : callback.rawBody());
        // CRITICAL: rsaCheckV1 MUST succeed BEFORE inspecting any business parameter (including refund_fee).
        if (!AlipayRsa2Crypto.rsaCheckV1(params, config.alipayPublicKey())) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_SIGNATURE_INVALID, "sign", "Invalid Alipay RSA2 callback signature"));
        }
        String appId = params.get("app_id");
        if (appId != null && !appId.isBlank() && !config.appId().equals(appId.strip())) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_SIGNATURE_INVALID, "app_id", "Alipay app_id mismatch"));
        }
        if (params.containsKey("refund_fee") && !params.get("refund_fee").isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "refund_fee",
                    "Refund notification should be routed via refund callback handler"));
        }
        String payOrderNo = params.get("out_trade_no");
        String tradeNo = params.get("trade_no");
        String tradeStatus = params.getOrDefault("trade_status", "");
        long totalCents = AlipayRsa2Crypto.yuanStringToCents(params.get("total_amount"));
        Instant paidAt = parseAlipayTimeOrNow(params.get("gmt_payment"));
        CallbackPaymentStatus status = switch (tradeStatus.toUpperCase(Locale.ROOT)) {
            case "TRADE_SUCCESS", "TRADE_FINISHED" -> CallbackPaymentStatus.SUCCEEDED;
            case "TRADE_CLOSED" -> CallbackPaymentStatus.FAILED;
            default -> CallbackPaymentStatus.PENDING;
        };
        if ((tradeNo == null || tradeNo.isBlank()) && status != CallbackPaymentStatus.SUCCEEDED) {
            tradeNo = "ALI-" + payOrderNo;
        }
        return Future.succeededFuture(new VerifiedPaymentCallback(
                payOrderNo, tradeNo, totalCents, "CNY", status, paidAt,
                callback.rawBody(), params.get("notify_id")));
    }

    @Override
    public Future<VerifiedRefundCallback> verifyAndParseRefundCallback(MallScope scope, RawPaymentCallback callback) {
        if (!isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel", "ALIPAY is not configured"));
        }
        Map<String, String> params = AlipayRsa2Crypto.parseFormUrlEncoded(callback == null ? "" : callback.rawBody());
        // CRITICAL: rsaCheckV1 MUST succeed BEFORE inspecting refund_fee or any other field!
        if (!AlipayRsa2Crypto.rsaCheckV1(params, config.alipayPublicKey())) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_SIGNATURE_INVALID, "sign", "Invalid Alipay RSA2 refund callback signature"));
        }
        String appId = params.get("app_id");
        if (appId != null && !appId.isBlank() && !config.appId().equals(appId.strip())) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_SIGNATURE_INVALID, "app_id", "Alipay app_id mismatch"));
        }
        String refundFee = params.get("refund_fee");
        if (refundFee == null || refundFee.isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "refund_fee", "Missing refund_fee in Alipay refund callback"));
        }
        String payOrderNo = params.get("out_trade_no");
        String afterSaleNo = params.get("out_biz_no");
        String tradeNo = params.get("trade_no");
        long refundCents = AlipayRsa2Crypto.yuanStringToCents(refundFee);
        Instant refundedAt = parseAlipayTimeOrNow(params.get("gmt_refund"));
        return Future.succeededFuture(new VerifiedRefundCallback(
                payOrderNo, null, afterSaleNo, tradeNo, refundCents, "CNY",
                refundCents > 0 ? GatewayStatus.SUCCEEDED : GatewayStatus.PENDING,
                refundedAt, callback.rawBody(), params.get("notify_id")));
    }

    @Override
    public Future<GatewayOrderQueryResult> queryOrder(MallScope scope, GatewayOrderQueryRequest request) {
        if (!isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel", "ALIPAY is not configured"));
        }
        var biz = new JsonObject().put("out_trade_no", request.payOrderNo());
        return executeGatewayMethod("alipay.trade.query", biz, null, null).map(resp -> {
            JsonObject node = extractResponseNode(resp, "alipay_trade_query_response");
            String code = node.getString("code", "");
            if ("40004".equals(code) && "ACQ.TRADE_NOT_EXIST".equals(node.getString("sub_code"))) {
                return new GatewayOrderQueryResult(
                        request.payOrderNo(), request.gatewayTradeNo(), CallbackPaymentStatus.FAILED,
                        0L, "CNY", null, "TRADE_NOT_EXIST");
            }
            if (!"10000".equals(code)) {
                throw new IllegalStateException("Alipay queryOrder error: " + node.encode());
            }
            String tradeStatus = node.getString("trade_status", "");
            String tradeNo = node.getString("trade_no", request.gatewayTradeNo());
            long totalCents = AlipayRsa2Crypto.yuanStringToCents(node.getString("total_amount", "0.00"));
            CallbackPaymentStatus status = switch (tradeStatus.toUpperCase(Locale.ROOT)) {
                case "TRADE_SUCCESS", "TRADE_FINISHED" -> CallbackPaymentStatus.SUCCEEDED;
                case "TRADE_CLOSED" -> CallbackPaymentStatus.FAILED;
                default -> CallbackPaymentStatus.PENDING;
            };
            return new GatewayOrderQueryResult(
                    request.payOrderNo(), tradeNo, status, totalCents, "CNY",
                    parseAlipayTimeOrNull(node.getString("send_pay_date")), node.getString("sub_msg"));
        });
    }

    @Override
    public Future<GatewayCloseResult> closeOrder(MallScope scope, GatewayCloseRequest request) {
        if (!isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel", "ALIPAY is not configured"));
        }
        var biz = new JsonObject().put("out_trade_no", request.payOrderNo());
        return executeGatewayMethod("alipay.trade.close", biz, null, null).map(resp -> {
            JsonObject node = extractResponseNode(resp, "alipay_trade_close_response");
            String code = node.getString("code", "");
            String subCode = node.getString("sub_code", "");
            boolean closed = "10000".equals(code) || "ACQ.TRADE_NOT_EXIST".equals(subCode);
            return new GatewayCloseResult(request.payOrderNo(), closed,
                    closed ? null : node.getString("sub_msg", node.getString("msg")));
        });
    }

    @Override
    public Future<GatewayRefundResult> refund(MallScope scope, GatewayRefundRequest request) {
        if (!isConfigured()) {
            return Future.succeededFuture(new GatewayRefundResult(
                    request.refundNo(), null, GatewayStatus.FAILED,
                    "CHANNEL_UNCONFIGURED", "ALIPAY is not configured", null));
        }
        // Mandatory: out_request_no MUST equal afterSaleNo for partial refund & idempotency.
        String outRequestNo = request.afterSaleNo();
        var biz = new JsonObject()
                .put("out_trade_no", request.payOrderNo())
                .put("refund_amount", AlipayRsa2Crypto.centsToYuanString(request.refundAmountCents()))
                .put("out_request_no", outRequestNo);
        if (request.reason() != null && !request.reason().isBlank()) {
            biz.put("refund_reason", request.reason());
        }
        return executeGatewayMethod("alipay.trade.refund", biz, null, null).map(resp -> {
            JsonObject node = extractResponseNode(resp, "alipay_trade_refund_response");
            String code = node.getString("code", "");
            if (!"10000".equals(code)) {
                return new GatewayRefundResult(
                        request.refundNo(), null, GatewayStatus.FAILED,
                        node.getString("sub_code", code),
                        node.getString("sub_msg", node.getString("msg", "Alipay refund failed")),
                        null);
            }
            String fundChange = node.getString("fund_change", "");
            String gwRefundNo = node.getString("trade_no");
            if ("Y".equalsIgnoreCase(fundChange)) {
                return new GatewayRefundResult(
                        request.refundNo(), gwRefundNo, GatewayStatus.SUCCEEDED,
                        null, null, parseAlipayTimeOrNow(node.getString("gmt_refund_pay")));
            }
            // code == 10000 without fund_change=Y: treat as PENDING and verify via refund query.
            return new GatewayRefundResult(
                    request.refundNo(), gwRefundNo, GatewayStatus.PENDING,
                    null, "Awaiting refund settlement confirmation", null);
        }).recover(cause -> {
            if (cause instanceof MallException mall && mall.code() == MallErrorCode.PAYMENT_SIGNATURE_INVALID) {
                return Future.succeededFuture(new GatewayRefundResult(
                        request.refundNo(), null, GatewayStatus.FAILED,
                        "SIGNATURE_INVALID", mall.getMessage(), null));
            }
            return Future.succeededFuture(new GatewayRefundResult(
                    request.refundNo(), null, GatewayStatus.UNKNOWN,
                    "NETWORK_OR_TIMEOUT", cause.getMessage(), null));
        });
    }

    @Override
    public Future<GatewayRefundResult> queryRefund(MallScope scope, GatewayRefundQueryRequest request) {
        if (!isConfigured()) {
            return Future.succeededFuture(new GatewayRefundResult(
                    request.refundNo(), request.gatewayRefundNo(), GatewayStatus.UNKNOWN,
                    "CHANNEL_UNCONFIGURED", "ALIPAY is not configured", null));
        }
        var biz = new JsonObject()
                .put("out_trade_no", request.payOrderNo())
                .put("out_request_no", request.afterSaleNo());
        return executeGatewayMethod("alipay.trade.fastpay.refund.query", biz, null, null).map(resp -> {
            JsonObject node = extractResponseNode(resp, "alipay_trade_fastpay_refund_query_response");
            String code = node.getString("code", "");
            if (!"10000".equals(code)) {
                String subCode = node.getString("sub_code", code);
                if ("ACQ.TRADE_NOT_EXIST".equals(subCode) || "ACQ.REFUND_NOT_EXIST".equals(subCode)) {
                    return new GatewayRefundResult(request.refundNo(), request.gatewayRefundNo(),
                            GatewayStatus.FAILED, subCode, node.getString("sub_msg"), null);
                }
                return new GatewayRefundResult(request.refundNo(), request.gatewayRefundNo(),
                        GatewayStatus.FAILED, subCode, node.getString("sub_msg", node.getString("msg")), null);
            }
            String refundStatus = node.getString("refund_status", "");
            String gwRefundNo = node.getString("trade_no", request.gatewayRefundNo());
            if ("REFUND_SUCCESS".equalsIgnoreCase(refundStatus)
                    || (refundStatus.isBlank() && node.getString("refund_amount") != null)) {
                return new GatewayRefundResult(
                        request.refundNo(), gwRefundNo, GatewayStatus.SUCCEEDED,
                        null, null, parseAlipayTimeOrNow(node.getString("gmt_refund_pay")));
            }
            return new GatewayRefundResult(
                    request.refundNo(), gwRefundNo, GatewayStatus.PENDING,
                    null, "Refund status=" + refundStatus, null);
        }).recover(cause -> Future.succeededFuture(new GatewayRefundResult(
                request.refundNo(), request.gatewayRefundNo(), GatewayStatus.UNKNOWN,
                "NETWORK_OR_TIMEOUT", cause.getMessage(), null)));
    }

    @Override
    public Future<GatewayBillResult> downloadBill(MallScope scope, GatewayBillRequest request) {
        if (!isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payChannel", "ALIPAY is not configured"));
        }
        String billType = "trade";
        var biz = new JsonObject()
                .put("bill_type", billType)
                .put("bill_date", request.billDate());
        return executeGatewayMethod("alipay.data.dataservice.bill.downloadurl.query", biz, null, null)
                .compose(resp -> {
                    JsonObject node = extractResponseNode(resp, "alipay_data_dataservice_bill_downloadurl_query_response");
                    if (!"10000".equals(node.getString("code"))) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.CONFLICT, "billDate",
                                "Alipay bill query failed: " + node.getString("sub_msg", node.getString("msg"))));
                    }
                    String downloadUrl = node.getString("bill_download_url");
                    if (downloadUrl == null || downloadUrl.isBlank()) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.CONFLICT, "billDate", "Alipay response missing bill_download_url"));
                    }
                    return webClient.requestAbs(HttpMethod.GET, downloadUrl)
                            .timeout(15_000L)
                            .send()
                            .map(dlResp -> {
                                if (dlResp.statusCode() < 200 || dlResp.statusCode() >= 300) {
                                    throw new MallException(MallErrorCode.CONFLICT, "billDate",
                                            "Alipay bill download failed (" + dlResp.statusCode() + ")");
                                }
                                String csv = extractCsvFromZipOrPlain(dlResp.body());
                                List<GatewayBillItem> items = parseAlipayBillCsv(csv, request.billType());
                                return new GatewayBillResult(CHANNEL_CODE, request.billDate(),
                                        request.billType(), items, "rows=" + items.size());
                            });
                });
    }

    Future<JsonObject> executeGatewayMethod(String method, JsonObject bizContent,
                                            String notifyUrl, String returnUrl) {
        Map<String, String> params = buildSignedParams(method, bizContent, notifyUrl, returnUrl);
        String formBody = AlipayRsa2Crypto.encodeFormUrlEncoded(params);
        return webClient.requestAbs(HttpMethod.POST, config.gatewayUrl())
                .timeout(10_000L)
                .putHeader("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                .sendBuffer(Buffer.buffer(formBody, StandardCharsets.UTF_8.name()))
                .map(resp -> {
                    if (resp.statusCode() >= 500) {
                        throw new IllegalStateException("Alipay gateway HTTP " + resp.statusCode());
                    }
                    if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                        throw new MallException(MallErrorCode.CONFLICT, "payChannel",
                                "Alipay gateway HTTP " + resp.statusCode() + ": " + resp.bodyAsString());
                    }
                    String raw = resp.bodyAsString();
                    JsonObject json = new JsonObject(raw);
                    String responseKey = method.replace('.', '_') + "_response";
                    String sign = json.getString("sign");
                    if (sign != null && !sign.isBlank()) {
                        String rawNode = extractRawJsonObjectSlice(raw, responseKey);
                        if (rawNode == null || !AlipayRsa2Crypto.verifyResponseJsonNodeSignature(
                                rawNode, sign, config.alipayPublicKey())) {
                            throw new MallException(MallErrorCode.PAYMENT_SIGNATURE_INVALID, "sign",
                                    "Invalid Alipay response RSA2 signature for " + method);
                        }
                    }
                    return json;
                });
    }

    private Map<String, String> buildSignedParams(String method, JsonObject bizContent,
                                                  String notifyUrl, String returnUrl) {
        var params = new LinkedHashMap<String, String>();
        params.put("app_id", config.appId());
        params.put("method", method);
        params.put("format", "JSON");
        params.put("charset", "utf-8");
        params.put("sign_type", "RSA2");
        params.put("timestamp", LocalDateTime.now(ZoneOffset.UTC).format(ALIPAY_TS_FMT));
        params.put("version", "1.0");
        if (notifyUrl != null && !notifyUrl.isBlank()) {
            params.put("notify_url", notifyUrl);
        }
        if (returnUrl != null && !returnUrl.isBlank()) {
            params.put("return_url", returnUrl);
        }
        params.put("biz_content", bizContent.encode());
        String sign = AlipayRsa2Crypto.signParams(params, config.merchantPrivateKey());
        params.put("sign", sign);
        return params;
    }

    static JsonObject extractResponseNode(JsonObject json, String responseKey) {
        JsonObject node = json.getJsonObject(responseKey);
        return node == null ? json : node;
    }

    /**
     * Extracts exact raw JSON object substring for Alipay synchronous response RSA2 verification.
     */
    static String extractRawJsonObjectSlice(String rawJson, String key) {
        if (rawJson == null || key == null) {
            return null;
        }
        String quotedKey = "\"" + key + "\"";
        int keyIdx = rawJson.indexOf(quotedKey);
        if (keyIdx < 0) {
            return null;
        }
        int braceStart = rawJson.indexOf('{', keyIdx + quotedKey.length());
        if (braceStart < 0) {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = braceStart; i < rawJson.length(); i++) {
            char c = rawJson.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return rawJson.substring(braceStart, i + 1);
                }
            }
        }
        return null;
    }

    private static String extractCsvFromZipOrPlain(Buffer body) {
        if (body == null || body.length() == 0) {
            return "";
        }
        byte[] bytes = body.getBytes();
        if (bytes.length >= 2 && bytes[0] == 'P' && bytes[1] == 'K') {
            try (var zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
                ZipEntry entry;
                String fallback = "";
                while ((entry = zis.getNextEntry()) != null) {
                    if (entry.isDirectory()) {
                        continue;
                    }
                    String name = entry.getName();
                    var out = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = zis.read(buf)) >= 0) {
                        out.write(buf, 0, n);
                    }
                    String content = out.toString(StandardCharsets.UTF_8);
                    if (name.contains("业务明细") && !name.contains("汇总")) {
                        return content;
                    }
                    if (!name.contains("汇总") && fallback.isEmpty()) {
                        fallback = content;
                    }
                }
                return fallback;
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to extract ZIP Alipay bill", ex);
            }
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    static List<GatewayBillItem> parseAlipayBillCsv(String csv, String requestedBillType) {
        var items = new ArrayList<GatewayBillItem>();
        if (csv == null || csv.isBlank()) {
            return items;
        }
        String[] lines = csv.split("\\r?\\n");
        Map<String, Integer> colIndex = null;
        for (String rawLine : lines) {
            String line = rawLine.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] cols = splitCsv(line);
            if (colIndex == null) {
                colIndex = new LinkedHashMap<>();
                for (int i = 0; i < cols.length; i++) {
                    colIndex.put(cols[i].strip(), i);
                }
                continue;
            }
            if (cols.length < 12) {
                continue;
            }
            String tradeNo = col(cols, colIndex, "支付宝交易号", 0);
            String outTradeNo = col(cols, colIndex, "商户订单号", 1);
            String bizType = col(cols, colIndex, "业务类型", 2);
            String finishTime = col(cols, colIndex, "完成时间", 5);
            String orderAmtStr = col(cols, colIndex, "订单金额（元）", 11);
            String refundReqNo = col(cols, colIndex, "退款批次号/请求号", 21);
            String feeStr = col(cols, colIndex, "服务费（元）", 22);
            boolean isRefund = "退款".equals(bizType) || "REFUND".equalsIgnoreCase(bizType);
            if ("TRADE".equalsIgnoreCase(requestedBillType) && isRefund) {
                continue;
            }
            if ("REFUND".equalsIgnoreCase(requestedBillType) && !isRefund) {
                continue;
            }
            long amountCents = Math.abs(AlipayRsa2Crypto.yuanStringToCents(orderAmtStr));
            long feeCents = Math.abs(AlipayRsa2Crypto.yuanStringToCents(feeStr));
            String bizNo = isRefund && refundReqNo != null && !refundReqNo.isBlank() ? refundReqNo : outTradeNo;
            items.add(new GatewayBillItem(
                    isRefund ? "REFUND" : "PAY",
                    bizNo,
                    tradeNo,
                    amountCents,
                    feeCents,
                    parseAlipayTimeOrNull(finishTime)));
        }
        return items;
    }

    private static String col(String[] cols, Map<String, Integer> idxMap, String name, int fallbackIdx) {
        Integer idx = idxMap.get(name);
        int i = idx != null ? idx : fallbackIdx;
        if (i < 0 || i >= cols.length) {
            return "";
        }
        return cols[i].strip();
    }

    private static String[] splitCsv(String line) {
        String[] parts = line.split(",", -1);
        for (int i = 0; i < parts.length; i++) {
            parts[i] = parts[i].strip();
        }
        return parts;
    }

    private static String normalizeTradeType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "PC";
        }
        String norm = raw.strip().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case "PC", "PAGE" -> "PC";
            case "WAP", "H5" -> "WAP";
            case "QR", "FACE_TO_FACE", "PRECREATE" -> "QR";
            default -> throw new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "tradeType", "Unsupported ALIPAY tradeType: " + raw);
        };
    }

    private static String formatAlipayTime(Instant instant) {
        return ALIPAY_TS_FMT.format(instant.atZone(ZoneOffset.UTC));
    }

    private static Instant parseAlipayTimeOrNow(String raw) {
        Instant parsed = parseAlipayTimeOrNull(raw);
        return parsed != null ? parsed : Instant.now();
    }

    private static Instant parseAlipayTimeOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(raw.strip(), ALIPAY_TS_FMT).toInstant(ZoneOffset.UTC);
        } catch (Exception ignored) {
            try {
                return Instant.parse(raw.strip());
            } catch (Exception ignored2) {
                return null;
            }
        }
    }
}
