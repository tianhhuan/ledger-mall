package io.ledgermall.extension;

import io.ledgermall.core.service.NotificationTemplateService;
import io.ledgermall.core.spi.NotificationChannelSender;
import io.ledgermall.core.spi.NotificationDeliveryException;
import io.ledgermall.extension.NotificationChannelConfigLoader.WebhookConfig;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Webhook notification adapter supporting {@code MOCK}, {@code DINGTALK}, {@code WECOM}, {@code FEISHU},
 * and {@code GENERIC} HMAC-SHA256 signed webhooks.
 */
public final class WebhookNotificationSender implements NotificationChannelSender {

    private final WebClient webClient;
    private final WebhookConfig config;

    public WebhookNotificationSender(Vertx vertx, WebhookConfig config) {
        this(WebClient.create(
                Objects.requireNonNull(vertx, "vertx"),
                new WebClientOptions().setConnectTimeout(config.timeoutMs())), config);
    }

    WebhookNotificationSender(WebClient webClient, WebhookConfig config) {
        this.webClient = Objects.requireNonNull(webClient, "webClient");
        this.config = Objects.requireNonNull(config, "config");
    }

    @Override
    public String channelCode() {
        return NotificationTemplateService.CHANNEL_WEBHOOK;
    }

    @Override
    public String provider() {
        return config.provider();
    }

    @Override
    public boolean isConfigured() {
        return config.isConfigured();
    }

    @Override
    public boolean isSandboxMode() {
        return config.isSandboxMode();
    }

    @Override
    public String maskedEndpoint() {
        return config.isSandboxMode()
                ? "mock://webhook-sandbox"
                : NotificationChannelConfigLoader.maskEndpoint(config.webhookUrl());
    }

    String resolveTargetHint(NotificationDispatchCommand command) {
        String provider = resolveTargetProvider(command);
        return config.isSandboxMode()
                ? "MOCK:" + provider
                : provider + ":" + NotificationChannelConfigLoader.maskEndpoint(config.webhookUrl());
    }

    @Override
    public Future<Void> send(NotificationDispatchCommand command) {
        if (command == null) {
            return Future.failedFuture(new NotificationDeliveryException("INVALID_COMMAND", "command is required", false));
        }
        if (config.isSandboxMode()) {
            return Future.succeededFuture();
        }
        if (!config.isConfigured()) {
            return Future.failedFuture(new NotificationDeliveryException(
                    "WEBHOOK_NOT_CONFIGURED", "Webhook URL is not configured", false));
        }
        String targetProvider = resolveTargetProvider(command);
        long timestampMs = Instant.now().toEpochMilli();
        String url = config.webhookUrl();
        JsonObject body;
        var req = webClient.postAbs(url)
                .timeout(config.timeoutMs())
                .putHeader("Content-Type", "application/json; charset=utf-8");

        switch (targetProvider) {
            case "DINGTALK" -> {
                if (config.secret() != null) {
                    String sign = URLEncoder.encode(
                            hmacBase64(config.secret(), timestampMs + "\n" + config.secret()),
                            StandardCharsets.UTF_8);
                    String sep = url.contains("?") ? "&" : "?";
                    url = url + sep + "timestamp=" + timestampMs + "&sign=" + sign;
                    req = webClient.postAbs(url)
                            .timeout(config.timeoutMs())
                            .putHeader("Content-Type", "application/json; charset=utf-8");
                }
                body = new JsonObject()
                        .put("msgtype", "markdown")
                        .put("markdown", new JsonObject()
                                .put("title", command.title())
                                .put("text", "### " + command.title() + "\n\n" + command.content()));
            }
            case "WECOM" -> body = new JsonObject()
                    .put("msgtype", "markdown")
                    .put("markdown", new JsonObject()
                            .put("content", "### " + command.title() + "\n" + command.content()));
            case "FEISHU" -> {
                long tsSec = timestampMs / 1000L;
                body = new JsonObject()
                        .put("msg_type", "text")
                        .put("content", new JsonObject().put("text", command.title() + "\n" + command.content()));
                if (config.secret() != null) {
                    String stringToSign = tsSec + "\n" + config.secret();
                    body.put("timestamp", Long.toString(tsSec))
                            .put("sign", hmacBase64(stringToSign, ""));
                }
            }
            default -> {
                body = new JsonObject()
                        .put("eventType", command.eventType())
                        .put("bizNo", command.bizNo())
                        .put("tenantId", command.tenantId())
                        .put("recipientRealm", command.recipientRealm())
                        .put("recipientId", Long.toUnsignedString(command.recipientId()))
                        .put("title", command.title())
                        .put("content", command.content())
                        .put("idempotencyKey", command.idempotencyKey())
                        .put("timestampMs", timestampMs);
                req.putHeader("X-LedgerMall-Timestamp", Long.toString(timestampMs));
                if (config.secret() != null) {
                    String sig = hmacHex(config.secret(), timestampMs + "." + body.encode());
                    req.putHeader("X-LedgerMall-Signature", sig);
                }
            }
        }

        return req.sendJsonObject(body)
                .recover(err -> Future.failedFuture(mapTransportError(err)))
                .compose(resp -> {
                    int code = resp.statusCode();
                    if (code >= 200 && code < 300) {
                        return Future.succeededFuture();
                    }
                    return Future.failedFuture(new NotificationDeliveryException(
                            "HTTP_" + code,
                            "Webhook returned HTTP " + code,
                            code >= 500 || code == 429));
                });
    }

    private String resolveTargetProvider(NotificationDispatchCommand command) {
        JsonObject payload = command.payloadJson();
        if (payload != null) {
            String override = payload.getString("_webhookTarget");
            if (override != null && !override.isBlank()) {
                return override.trim().toUpperCase(Locale.ROOT);
            }
        }
        return config.provider();
    }

    private static NotificationDeliveryException mapTransportError(Throwable err) {
        if (err instanceof NotificationDeliveryException nde) {
            return nde;
        }
        String msg = err.getMessage() == null ? err.getClass().getSimpleName() : err.getMessage();
        String code = msg.toLowerCase(Locale.ROOT).contains("timeout") ? "TIMEOUT" : "TRANSPORT_ERROR";
        return new NotificationDeliveryException(code, msg, true, err);
    }

    private static String hmacBase64(String secret, String data) {
        return Base64.getEncoder().encodeToString(hmacBytes(secret, data));
    }

    private static String hmacHex(String secret, String data) {
        return HexFormat.of().formatHex(hmacBytes(secret, data));
    }

    private static byte[] hmacBytes(String secret, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("HmacSHA256 failure", ex);
        }
    }
}
