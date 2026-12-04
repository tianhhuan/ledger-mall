package io.ledgermall.core.spi;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * SPI port abstracting payment channel initiation, signed callback verification, and refunds.
 */
public interface PaymentGateway {
    String channelCode();

    Future<PaymentInitiation> createPayment(MallScope scope, CreatePaymentRequest request);

    Future<VerifiedPaymentCallback> verifyAndParseCallback(MallScope scope, RawPaymentCallback callback);

    Future<GatewayRefundResult> refund(MallScope scope, GatewayRefundRequest request);

    enum CallbackPaymentStatus {
        SUCCEEDED,
        FAILED,
        PENDING
    }

    record CreatePaymentRequest(String payOrderNo, long amountCents, String currency, String subject,
                                Instant expiresAt) {
        public CreatePaymentRequest {
            if (payOrderNo == null || payOrderNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "payOrderNo", "payOrderNo is required");
            }
            if (amountCents <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "amountCents", "amountCents must be positive");
            }
            if (currency == null || currency.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "currency", "currency is required");
            }
            Objects.requireNonNull(expiresAt, "expiresAt");
        }
    }

    record PaymentInitiation(String payChannel, String gatewayOrderNo, String payUrl,
                             Map<String, Object> extraParams) {
        public PaymentInitiation {
            if (payChannel == null || payChannel.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "payChannel", "payChannel is required");
            }
            if (gatewayOrderNo == null || gatewayOrderNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "gatewayOrderNo", "gatewayOrderNo is required");
            }
            extraParams = extraParams == null ? Map.of() : Map.copyOf(extraParams);
        }
    }

    record RawPaymentCallback(String rawBody, String signature, Map<String, String> headers) {
        public RawPaymentCallback {
            Objects.requireNonNull(rawBody, "rawBody");
            headers = headers == null ? Map.of() : Map.copyOf(headers);
        }
    }

    record VerifiedPaymentCallback(String payOrderNo, String gatewayTradeNo, long paidAmountCents,
                                   String currency, CallbackPaymentStatus status, Instant paidAt,
                                   String rawPayload) {
        public VerifiedPaymentCallback {
            if (payOrderNo == null || payOrderNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "payOrderNo", "payOrderNo is required");
            }
            if (gatewayTradeNo == null || gatewayTradeNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "gatewayTradeNo", "gatewayTradeNo is required");
            }
            if (paidAmountCents < 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "paidAmountCents", "paidAmountCents must be >= 0");
            }
            if (currency == null || currency.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "currency", "currency is required");
            }
            Objects.requireNonNull(status, "status");
        }
    }

    record GatewayRefundRequest(String payOrderNo, String gatewayTradeNo, String refundNo,
                                long refundAmountCents, String reason) {
        public GatewayRefundRequest {
            if (payOrderNo == null || payOrderNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "payOrderNo", "payOrderNo is required");
            }
            if (refundNo == null || refundNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "refundNo", "refundNo is required");
            }
            if (refundAmountCents <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "refundAmountCents",
                        "refundAmountCents must be positive");
            }
        }
    }

    record GatewayRefundResult(String refundNo, String gatewayRefundNo, boolean succeeded) {}
}
