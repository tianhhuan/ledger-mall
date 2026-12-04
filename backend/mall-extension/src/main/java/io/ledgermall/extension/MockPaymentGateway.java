package io.ledgermall.extension;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.PaymentGateway;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Built-in HMAC-SHA256 signed mock payment gateway for Slice 1.3 integration and local verification.
 */
public final class MockPaymentGateway implements PaymentGateway {
    public static final String CHANNEL_CODE = "MOCK_GATEWAY";
    public static final String SIGNATURE_HEADER = "X-Mall-Signature";
    public static final String DEFAULT_SECRET = "mall-mock-payment-secret-dev-only-32b";

    private final byte[] secretBytes;

    public MockPaymentGateway(String secret) {
        String effective = (secret == null || secret.isBlank()) ? DEFAULT_SECRET : secret.strip();
        this.secretBytes = effective.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public String channelCode() {
        return CHANNEL_CODE;
    }

    @Override
    public Future<PaymentInitiation> createPayment(MallScope scope, CreatePaymentRequest request) {
        if (scope == null || request == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "request is required"));
        }
        String gatewayOrderNo = "MGW-" + request.payOrderNo();
        String payUrl = "https://mock-pay.ledgermall.local/checkout/" + request.payOrderNo();
        return Future.succeededFuture(new PaymentInitiation(
                CHANNEL_CODE,
                gatewayOrderNo,
                payUrl,
                Map.of(
                        "amountCents", request.amountCents(),
                        "currency", request.currency(),
                        "expiresAt", request.expiresAt().toString())));
    }

    @Override
    public Future<VerifiedPaymentCallback> verifyAndParseCallback(MallScope scope, RawPaymentCallback callback) {
        if (scope == null || callback == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "callback is required"));
        }
        String signature = resolveSignature(callback);
        if (signature == null || signature.isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_SIGNATURE_INVALID, SIGNATURE_HEADER,
                    "Missing payment callback signature"));
        }
        String expectedHex = hmacSha256Hex(secretBytes, callback.rawBody());
        byte[] expectedBytes = expectedHex.getBytes(StandardCharsets.US_ASCII);
        byte[] actualBytes = signature.strip().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
        if (!MessageDigest.isEqual(expectedBytes, actualBytes)) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_SIGNATURE_INVALID, SIGNATURE_HEADER,
                    "Invalid payment callback HMAC-SHA256 signature"));
        }

        final JsonObject json;
        try {
            json = new JsonObject(callback.rawBody());
        } catch (RuntimeException parseErr) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "body", "Malformed callback JSON payload"));
        }

        String payOrderNo = json.getString("payOrderNo");
        String gatewayTradeNo = json.getString("gatewayTradeNo");
        Long paidAmountCents = json.getLong("paidAmountCents");
        String currency = json.getString("currency", "CNY");
        String statusRaw = json.getString("status");
        String paidAtRaw = json.getString("paidAt");

        if (payOrderNo == null || payOrderNo.isBlank()
                || gatewayTradeNo == null || gatewayTradeNo.isBlank()
                || paidAmountCents == null || paidAmountCents < 0
                || statusRaw == null || statusRaw.isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "body", "Missing required payment callback fields"));
        }
        CallbackPaymentStatus status;
        try {
            status = CallbackPaymentStatus.valueOf(statusRaw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException badStatus) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "status", "Unsupported callback status: " + statusRaw));
        }
        Instant paidAt = Instant.now();
        if (paidAtRaw != null && !paidAtRaw.isBlank()) {
            try {
                paidAt = Instant.parse(paidAtRaw.strip());
            } catch (RuntimeException badTime) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "paidAt", "Invalid paidAt timestamp"));
            }
        }
        return Future.succeededFuture(new VerifiedPaymentCallback(
                payOrderNo.strip(),
                gatewayTradeNo.strip(),
                paidAmountCents,
                currency.strip(),
                status,
                paidAt,
                callback.rawBody()));
    }

    @Override
    public Future<GatewayRefundResult> refund(MallScope scope, GatewayRefundRequest request) {
        if (scope == null || request == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "request is required"));
        }
        return Future.succeededFuture(new GatewayRefundResult(
                request.refundNo(),
                "MGW-REF-" + request.refundNo(),
                true));
    }

    public static String sign(String secret, String rawBody) {
        String effective = (secret == null || secret.isBlank()) ? DEFAULT_SECRET : secret.strip();
        return hmacSha256Hex(effective.getBytes(StandardCharsets.UTF_8), rawBody);
    }

    private static String resolveSignature(RawPaymentCallback callback) {
        if (callback.signature() != null && !callback.signature().isBlank()) {
            return callback.signature();
        }
        for (Map.Entry<String, String> entry : callback.headers().entrySet()) {
            if (SIGNATURE_HEADER.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static String hmacSha256Hex(byte[] secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", ex);
        }
    }
}
