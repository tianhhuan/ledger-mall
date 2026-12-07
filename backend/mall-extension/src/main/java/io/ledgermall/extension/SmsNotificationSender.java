package io.ledgermall.extension;

import io.ledgermall.core.service.NotificationService;
import io.ledgermall.core.service.NotificationTemplateService;
import io.ledgermall.core.spi.NotificationChannelSender;
import io.ledgermall.core.spi.NotificationDeliveryException;
import io.ledgermall.extension.NotificationChannelConfigLoader.SmsConfig;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Tuple;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * SMS notification adapter supporting {@code MOCK}, generic {@code HTTP}, {@code ALIYUN}, and {@code TENCENT}.
 */
public final class SmsNotificationSender implements NotificationChannelSender {

    private static final DateTimeFormatter ALIYUN_TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

    private final Pool pool;
    private final WebClient webClient;
    private final SmsConfig config;

    public SmsNotificationSender(Vertx vertx, Pool pool, SmsConfig config) {
        this(pool,
                WebClient.create(
                        Objects.requireNonNull(vertx, "vertx"),
                        new WebClientOptions().setConnectTimeout(config.timeoutMs())),
                config);
    }

    SmsNotificationSender(Pool pool, WebClient webClient, SmsConfig config) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.webClient = Objects.requireNonNull(webClient, "webClient");
        this.config = Objects.requireNonNull(config, "config");
    }

    @Override
    public String channelCode() {
        return NotificationTemplateService.CHANNEL_SMS;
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
        return config.isSandboxMode() ? "mock://sms-sandbox" : NotificationChannelConfigLoader.maskEndpoint(config.endpoint());
    }

    @Override
    public Future<Void> send(NotificationDispatchCommand command) {
        if (command == null) {
            return Future.failedFuture(new NotificationDeliveryException("INVALID_COMMAND", "command is required", false));
        }
        return resolvePhone(command).compose(phone -> {
            if (config.isSandboxMode()) {
                return Future.succeededFuture();
            }
            if (!config.isConfigured()) {
                return Future.failedFuture(new NotificationDeliveryException(
                        "SMS_NOT_CONFIGURED", "SMS endpoint or credentials are not configured", false));
            }
            if (phone == null || phone.isBlank()) {
                return Future.failedFuture(new NotificationDeliveryException(
                        "SMS_TARGET_MISSING", "Recipient mobile phone is missing", false));
            }
            return switch (config.provider()) {
                case "ALIYUN" -> sendAliyun(command, phone);
                case "TENCENT" -> sendTencent(command, phone);
                default -> sendGenericHttp(command, phone);
            };
        });
    }

    Future<String> resolveTargetHint(NotificationDispatchCommand command) {
        return resolvePhone(command).map(phone -> {
            if (phone != null && !phone.isBlank()) {
                return NotificationChannelConfigLoader.maskPhone(phone);
            }
            return config.isSandboxMode() ? "mock:" + command.recipientRealm() + ":" + command.recipientId() : null;
        });
    }

    private Future<String> resolvePhone(NotificationDispatchCommand command) {
        JsonObject payload = command.payloadJson();
        if (payload != null) {
            String direct = firstNonBlank(payload.getString("phone"), payload.getString("mobile"), payload.getString("_target"));
            if (direct != null) {
                return Future.succeededFuture(direct);
            }
        }
        if (NotificationService.REALM_MALL.equals(command.recipientRealm()) && command.recipientId() > 0L) {
            return pool.preparedQuery("SELECT mobile FROM mall_member WHERE tenant_id = ? AND id = ? LIMIT 1")
                    .execute(Tuple.of(command.tenantId(), command.recipientId()))
                    .map(rs -> rs.iterator().hasNext() ? rs.iterator().next().getString("mobile") : null);
        }
        return Future.succeededFuture(null);
    }

    private Future<Void> sendGenericHttp(NotificationDispatchCommand command, String phone) {
        JsonObject payload = command.payloadJson() == null ? new JsonObject() : command.payloadJson();
        JsonObject body = new JsonObject()
                .put("phone", phone)
                .put("signName", firstNonBlank(payload.getString("_signName"), config.signName()))
                .put("templateCode", payload.getString("_smsTemplateCode"))
                .put("eventType", command.eventType())
                .put("bizNo", command.bizNo())
                .put("title", command.title())
                .put("content", command.content())
                .put("idempotencyKey", command.idempotencyKey());
        return postJson(config.endpoint(), body, Map.of(
                "Authorization", "Bearer " + config.accessKeySecret(),
                "X-Api-Key", config.accessKeyId()));
    }

    private Future<Void> sendAliyun(NotificationDispatchCommand command, String phone) {
        JsonObject payload = command.payloadJson() == null ? new JsonObject() : command.payloadJson();
        String signName = firstNonBlank(payload.getString("_signName"), config.signName());
        String templateCode = firstNonBlank(payload.getString("_smsTemplateCode"), command.eventType());
        TreeMap<String, String> params = new TreeMap<>();
        params.put("AccessKeyId", config.accessKeyId());
        params.put("Action", "SendSms");
        params.put("Format", "JSON");
        params.put("PhoneNumbers", phone);
        params.put("RegionId", "cn-hangzhou");
        params.put("SignName", signName);
        params.put("SignatureMethod", "HMAC-SHA1");
        params.put("SignatureNonce", UUID.randomUUID().toString());
        params.put("SignatureVersion", "1.0");
        params.put("TemplateCode", templateCode);
        params.put("TemplateParam", new JsonObject().put("bizNo", command.bizNo()).put("content", command.content()).encode());
        params.put("Timestamp", ALIYUN_TS.format(Instant.now()));
        params.put("Version", "2017-05-25");

        StringBuilder canonical = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (!canonical.isEmpty()) {
                canonical.append('&');
            }
            canonical.append(percentEncode(e.getKey())).append('=').append(percentEncode(e.getValue()));
        }
        String stringToSign = "POST&%2F&" + percentEncode(canonical.toString());
        String signature = hmacBase64("HmacSHA1", config.accessKeySecret() + "&", stringToSign);
        params.put("Signature", signature);

        StringBuilder form = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (!form.isEmpty()) {
                form.append('&');
            }
            form.append(percentEncode(e.getKey())).append('=').append(percentEncode(e.getValue()));
        }

        return webClient.postAbs(config.endpoint())
                .timeout(config.timeoutMs())
                .putHeader("Content-Type", "application/x-www-form-urlencoded")
                .sendBuffer(Buffer.buffer(form.toString()))
                .recover(err -> Future.failedFuture(mapTransportError(err)))
                .compose(resp -> {
                    int code = resp.statusCode();
                    if (code >= 200 && code < 300) {
                        return Future.succeededFuture();
                    }
                    return Future.failedFuture(new NotificationDeliveryException(
                            "HTTP_" + code,
                            "Aliyun SMS gateway returned HTTP " + code,
                            code >= 500 || code == 429));
                });
    }

    private Future<Void> sendTencent(NotificationDispatchCommand command, String phone) {
        JsonObject payload = command.payloadJson() == null ? new JsonObject() : command.payloadJson();
        String signName = firstNonBlank(payload.getString("_signName"), config.signName());
        String templateId = firstNonBlank(payload.getString("_smsTemplateCode"), command.eventType());
        String bodyStr = new JsonObject()
                .put("PhoneNumberSet", new io.vertx.core.json.JsonArray().add(phone))
                .put("SignName", signName)
                .put("TemplateId", templateId)
                .put("TemplateParamSet", new io.vertx.core.json.JsonArray().add(command.bizNo()))
                .encode();
        long timestamp = Instant.now().getEpochSecond();
        String date = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC)
                .format(Instant.ofEpochSecond(timestamp));
        String hashedPayload = sha256Hex(bodyStr);
        String canonicalRequest = "POST\n/\n\ncontent-type:application/json; charset=utf-8\nhost:sms.tencentcloudapi.com\n\n"
                + "content-type;host\n" + hashedPayload;
        String credentialScope = date + "/sms/tc3_request";
        String stringToSign = "TC3-HMAC-SHA256\n" + timestamp + "\n" + credentialScope + "\n" + sha256Hex(canonicalRequest);
        byte[] secretDate = hmacBytes("HmacSHA256", ("TC3" + config.accessKeySecret()).getBytes(StandardCharsets.UTF_8), date);
        byte[] secretService = hmacBytes("HmacSHA256", secretDate, "sms");
        byte[] secretSigning = hmacBytes("HmacSHA256", secretService, "tc3_request");
        String signature = HexFormat.of().formatHex(hmacBytes("HmacSHA256", secretSigning, stringToSign));
        String authorization = "TC3-HMAC-SHA256 Credential=" + config.accessKeyId() + "/" + credentialScope
                + ", SignedHeaders=content-type;host, Signature=" + signature;

        return postJson(config.endpoint(), new JsonObject(bodyStr), Map.of(
                "Authorization", authorization,
                "X-TC-Action", "SendSms",
                "X-TC-Version", "2021-01-11",
                "X-TC-Timestamp", Long.toString(timestamp)));
    }

    private Future<Void> postJson(String url, JsonObject body, Map<String, String> headers) {
        var req = webClient.postAbs(url)
                .timeout(config.timeoutMs())
                .putHeader("Content-Type", "application/json; charset=utf-8");
        headers.forEach(req::putHeader);
        return req.sendJsonObject(body)
                .recover(err -> Future.failedFuture(mapTransportError(err)))
                .compose(resp -> {
                    int code = resp.statusCode();
                    if (code >= 200 && code < 300) {
                        return Future.succeededFuture();
                    }
                    return Future.failedFuture(new NotificationDeliveryException(
                            "HTTP_" + code,
                            "SMS gateway returned HTTP " + code,
                            code >= 500 || code == 429));
                });
    }

    private static NotificationDeliveryException mapTransportError(Throwable err) {
        if (err instanceof NotificationDeliveryException nde) {
            return nde;
        }
        String msg = err.getMessage() == null ? err.getClass().getSimpleName() : err.getMessage();
        String code = msg.toLowerCase().contains("timeout") ? "TIMEOUT" : "TRANSPORT_ERROR";
        return new NotificationDeliveryException(code, msg, true, err);
    }

    private static String percentEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~");
    }

    private static String hmacBase64(String algo, String secret, String data) {
        byte[] raw = hmacBytes(algo, secret.getBytes(StandardCharsets.UTF_8), data);
        return Base64.getEncoder().encodeToString(raw);
    }

    private static byte[] hmacBytes(String algo, byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance(algo);
            mac.init(new SecretKeySpec(key, algo));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("HMAC signing failure: " + algo, ex);
        }
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }
}
