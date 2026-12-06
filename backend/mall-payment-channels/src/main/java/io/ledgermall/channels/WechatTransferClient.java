package io.ledgermall.channels;

import io.ledgermall.channels.ChannelTransferOutcome.Status;
import io.ledgermall.channels.ChannelTransferOutcome.VerifiedTransferCallback;
import io.ledgermall.channels.PaymentChannelConfigLoader.WechatPayConfig;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Pure non-blocking WeChat Pay V3 new merchant transfer client
 * ({@code /v3/fund-app/mch-transfer/transfer-bills}), supporting user-authorized direct transfer,
 * {@code WAIT_USER_CONFIRM} state, and 4-state convergence.
 */
public final class WechatTransferClient {
    private final WebClient webClient;
    private final WechatPayConfig config;

    public WechatTransferClient(Vertx vertx, WechatPayConfig config) {
        Objects.requireNonNull(vertx, "vertx");
        this.config = Objects.requireNonNull(config, "config");
        this.webClient = WebClient.create(vertx, new WebClientOptions()
                .setConnectTimeout(5_000)
                .setIdleTimeout(15));
    }

    public boolean isConfigured() {
        return config.isConfigured();
    }

    public Future<ChannelTransferOutcome> transfer(String outBillNo, long amountCents,
                                                   String openId, String userName, String remark) {
        if (!isConfigured()) {
            return Future.succeededFuture(new ChannelTransferOutcome(
                    Status.FAILED, null, null, "CHANNEL_UNCONFIGURED",
                    "WECHAT_TRANSFER is not configured", null));
        }
        if (openId == null || openId.isBlank()) {
            return Future.succeededFuture(new ChannelTransferOutcome(
                    Status.FAILED, null, null, "MISSING_OPENID",
                    "Merchant WeChat openId is required", null));
        }
        var payload = new JsonObject()
                .put("appid", config.appId())
                .put("out_bill_no", outBillNo)
                .put("transfer_scene_id", config.transferSceneId())
                .put("openid", openId.strip())
                .put("transfer_amount", amountCents)
                .put("transfer_remark", remark == null || remark.isBlank()
                        ? "Merchant settlement payout " + outBillNo : remark);
        if (userName != null && !userName.isBlank() && amountCents >= 200_000L) {
            payload.put("user_name", userName.strip());
        }
        if (config.transferNotifyUrl() != null && !config.transferNotifyUrl().isBlank()) {
            payload.put("notify_url", config.transferNotifyUrl());
        }
        return sendSigned(HttpMethod.POST, "/v3/fund-app/mch-transfer/transfer-bills", payload.encode())
                .map(WechatTransferClient::mapResponse)
                .recover(cause -> Future.succeededFuture(new ChannelTransferOutcome(
                        Status.UNKNOWN, null, null, "NETWORK_OR_TIMEOUT", cause.getMessage(), null)));
    }

    public Future<ChannelTransferOutcome> queryTransfer(String outBillNo) {
        if (!isConfigured()) {
            return Future.succeededFuture(new ChannelTransferOutcome(
                    Status.UNKNOWN, null, null, "CHANNEL_UNCONFIGURED",
                    "WECHAT_TRANSFER is not configured", null));
        }
        String path = "/v3/fund-app/mch-transfer/transfer-bills/out-bill-no/" + outBillNo;
        return sendSigned(HttpMethod.GET, path, null)
                .map(WechatTransferClient::mapResponse)
                .recover(cause -> Future.succeededFuture(new ChannelTransferOutcome(
                        Status.UNKNOWN, null, null, "NETWORK_OR_TIMEOUT", cause.getMessage(), null)));
    }

    public Future<VerifiedTransferCallback> verifyAndParseCallback(Map<String, String> headers, String rawBody) {
        if (!isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "payoutChannel", "WECHAT_TRANSFER is not configured"));
        }
        if (!WechatPayV3Crypto.verifySignature(headers, rawBody, config)) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_SIGNATURE_INVALID, "Wechatpay-Signature",
                    "Invalid WeChat transfer webhook signature"));
        }
        try {
            JsonObject envelope = new JsonObject(rawBody);
            String eventId = envelope.getString("id");
            JsonObject resource = envelope.getJsonObject("resource");
            if (resource == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "resource", "Missing resource in WeChat transfer webhook"));
            }
            String plaintext = WechatPayV3Crypto.decryptAesGcm(
                    config.apiV3Key(),
                    resource.getString("associated_data", ""),
                    resource.getString("nonce"),
                    resource.getString("ciphertext"));
            JsonObject body = new JsonObject(plaintext);
            String outBillNo = body.getString("out_bill_no");
            String transferBillNo = body.getString("transfer_bill_no");
            String state = body.getString("state", "").toUpperCase(Locale.ROOT);
            String failReason = body.getString("fail_reason");
            Status status = mapState(state);
            String subStatus = "WAIT_USER_CONFIRM".equals(state) ? "WAIT_USER_CONFIRM" : null;
            return Future.succeededFuture(new VerifiedTransferCallback(
                    outBillNo, transferBillNo, status, subStatus, failReason, eventId, plaintext));
        } catch (MallException mall) {
            return Future.failedFuture(mall);
        } catch (Exception ex) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_SIGNATURE_INVALID, "resource",
                    "Failed to decrypt WeChat transfer webhook: " + ex.getMessage()));
        }
    }

    private Future<HttpResponse<Buffer>> sendSigned(HttpMethod method, String path, String body) {
        String url = config.baseUrl() + path;
        String auth = WechatPayV3Crypto.buildAuthorizationHeader(
                method.name(), path, body == null ? "" : body,
                config.mchId(), config.mchSerialNo(), config.merchantPrivateKey());
        var req = webClient.requestAbs(method, url)
                .timeout(10_000L)
                .putHeader("Authorization", auth)
                .putHeader("Accept", "application/json");
        if (body != null) {
            req.putHeader("Content-Type", "application/json");
            return req.sendBuffer(Buffer.buffer(body, StandardCharsets.UTF_8.name()));
        }
        return req.send();
    }

    private static ChannelTransferOutcome mapResponse(HttpResponse<Buffer> resp) {
        int code = resp.statusCode();
        String raw = resp.bodyAsString();
        if (code >= 500) {
            return new ChannelTransferOutcome(Status.UNKNOWN, null, null,
                    "HTTP_" + code, "WeChat transfer upstream 5xx: " + raw, raw);
        }
        if (code >= 400) {
            return new ChannelTransferOutcome(Status.FAILED, null, null,
                    "HTTP_" + code, "WeChat transfer rejected: " + raw, raw);
        }
        JsonObject json = new JsonObject(raw);
        String state = json.getString("state", "ACCEPTED").toUpperCase(Locale.ROOT);
        String transferBillNo = json.getString("transfer_bill_no");
        String failReason = json.getString("fail_reason");
        Status status = mapState(state);
        String subStatus = "WAIT_USER_CONFIRM".equals(state) ? "WAIT_USER_CONFIRM" : null;
        return new ChannelTransferOutcome(
                status, transferBillNo, subStatus,
                status == Status.FAILED ? state : null,
                failReason, raw);
    }

    private static Status mapState(String state) {
        return switch (state) {
            case "SUCCESS" -> Status.SUCCEEDED;
            case "CANCELLED", "FAIL" -> Status.FAILED;
            case "ACCEPTED", "PROCESSING", "WAIT_USER_CONFIRM", "CANCELING" -> Status.PENDING;
            default -> Status.UNKNOWN;
        };
    }
}
