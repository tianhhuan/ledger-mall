package io.ledgermall.core.spi;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * SPI port abstracting payment channel initiation, signed callback verification, order/refund inquiry,
 * order closing, T+1 bill downloading, and refunds.
 */
public interface PaymentGateway {
    String channelCode();

    default boolean isConfigured() {
        return true;
    }

    default String credentialMode() {
        return null;
    }

    default List<String> supportedTradeTypes() {
        return List.of("DEFAULT");
    }

    Future<PaymentInitiation> createPayment(MallScope scope, CreatePaymentRequest request);

    Future<VerifiedPaymentCallback> verifyAndParseCallback(MallScope scope, RawPaymentCallback callback);

    Future<GatewayRefundResult> refund(MallScope scope, GatewayRefundRequest request);

    default Future<GatewayOrderQueryResult> queryOrder(MallScope scope, GatewayOrderQueryRequest request) {
        return Future.succeededFuture(new GatewayOrderQueryResult(
                request.payOrderNo(), request.gatewayTradeNo(), CallbackPaymentStatus.PENDING,
                0L, "CNY", null, null));
    }

    default Future<GatewayCloseResult> closeOrder(MallScope scope, GatewayCloseRequest request) {
        return Future.succeededFuture(new GatewayCloseResult(request.payOrderNo(), true, null));
    }

    default Future<GatewayRefundResult> queryRefund(MallScope scope, GatewayRefundQueryRequest request) {
        return Future.succeededFuture(new GatewayRefundResult(
                request.refundNo(), request.gatewayRefundNo(), GatewayStatus.UNKNOWN,
                "UNSUPPORTED", "Refund query not implemented for channel " + channelCode(), null));
    }

    default Future<VerifiedRefundCallback> verifyAndParseRefundCallback(MallScope scope, RawPaymentCallback callback) {
        return Future.failedFuture(new MallException(
                MallErrorCode.INVALID_ARGUMENT, "channel",
                "Refund callback not supported for channel " + channelCode()));
    }

    default Future<GatewayBillResult> downloadBill(MallScope scope, GatewayBillRequest request) {
        return Future.failedFuture(new MallException(
                MallErrorCode.INVALID_ARGUMENT, "channel",
                "Channel bill download not supported for channel " + channelCode()));
    }

    enum CallbackPaymentStatus {
        SUCCEEDED,
        FAILED,
        PENDING
    }

    enum GatewayStatus {
        SUCCEEDED,
        PENDING,
        UNKNOWN,
        FAILED
    }

    record CreatePaymentRequest(String payOrderNo, long amountCents, String currency, String subject,
                                Instant expiresAt, String tradeType, String openId,
                                String clientIp, String returnUrl) {
        public CreatePaymentRequest(String payOrderNo, long amountCents, String currency, String subject,
                                    Instant expiresAt) {
            this(payOrderNo, amountCents, currency, subject, expiresAt, null, null, null, null);
        }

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
                                   String rawPayload, String eventId) {
        public VerifiedPaymentCallback(String payOrderNo, String gatewayTradeNo, long paidAmountCents,
                                       String currency, CallbackPaymentStatus status, Instant paidAt,
                                       String rawPayload) {
            this(payOrderNo, gatewayTradeNo, paidAmountCents, currency, status, paidAt, rawPayload, null);
        }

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
                                String afterSaleNo, long refundAmountCents,
                                long totalOrderAmountCents, String reason) {
        public GatewayRefundRequest(String payOrderNo, String gatewayTradeNo, String refundNo,
                                    long refundAmountCents, String reason) {
            this(payOrderNo, gatewayTradeNo, refundNo, refundNo, refundAmountCents, refundAmountCents, reason);
        }

        public GatewayRefundRequest {
            if (payOrderNo == null || payOrderNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "payOrderNo", "payOrderNo is required");
            }
            if (refundNo == null || refundNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "refundNo", "refundNo is required");
            }
            if (afterSaleNo == null || afterSaleNo.isBlank()) {
                afterSaleNo = refundNo;
            }
            if (refundAmountCents <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "refundAmountCents",
                        "refundAmountCents must be positive");
            }
            if (totalOrderAmountCents <= 0) {
                totalOrderAmountCents = refundAmountCents;
            }
        }
    }

    record GatewayRefundResult(String refundNo, String gatewayRefundNo, GatewayStatus status,
                                      String failureCode, String failureReason, Instant refundedAt) {
        public GatewayRefundResult(String refundNo, String gatewayRefundNo, boolean succeeded) {
            this(refundNo, gatewayRefundNo, succeeded ? GatewayStatus.SUCCEEDED : GatewayStatus.FAILED,
                    null, null, succeeded ? Instant.now() : null);
        }

        public GatewayRefundResult {
            Objects.requireNonNull(status, "status");
        }

        public boolean succeeded() {
            return status == GatewayStatus.SUCCEEDED;
        }
    }

    record GatewayOrderQueryRequest(String payOrderNo, String gatewayTradeNo) {
        public GatewayOrderQueryRequest {
            if (payOrderNo == null || payOrderNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "payOrderNo", "payOrderNo is required");
            }
        }
    }

    record GatewayOrderQueryResult(String payOrderNo, String gatewayTradeNo, CallbackPaymentStatus status,
                                   long paidAmountCents, String currency, Instant paidAt, String failureReason) {
        public GatewayOrderQueryResult {
            Objects.requireNonNull(status, "status");
        }
    }

    record GatewayCloseRequest(String payOrderNo, String gatewayTradeNo) {
        public GatewayCloseRequest {
            if (payOrderNo == null || payOrderNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "payOrderNo", "payOrderNo is required");
            }
        }
    }

    record GatewayCloseResult(String payOrderNo, boolean closed, String failureReason) {}

    record GatewayRefundQueryRequest(String payOrderNo, String gatewayTradeNo, String refundNo,
                                     String afterSaleNo, String gatewayRefundNo) {
        public GatewayRefundQueryRequest {
            if (refundNo == null || refundNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "refundNo", "refundNo is required");
            }
            if (afterSaleNo == null || afterSaleNo.isBlank()) {
                afterSaleNo = refundNo;
            }
        }
    }

    record VerifiedRefundCallback(String payOrderNo, String refundNo, String afterSaleNo,
                                  String gatewayRefundNo, long refundAmountCents, String currency,
                                  GatewayStatus status, Instant refundedAt, String rawPayload, String eventId) {
        public VerifiedRefundCallback {
            if (refundAmountCents < 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "refundAmountCents",
                        "refundAmountCents must be >= 0");
            }
            Objects.requireNonNull(status, "status");
        }
    }

    record GatewayBillRequest(String billDate, String billType) {
        public GatewayBillRequest {
            if (billDate == null || billDate.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "billDate", "billDate is required");
            }
            if (billType == null || billType.isBlank()) {
                billType = "ALL";
            }
        }
    }

    record GatewayBillItem(String tradeType, String bizNo, String gatewayTradeNo,
                           long amountCents, long feeCents, Instant tradeTime) {
        public GatewayBillItem {
            Objects.requireNonNull(tradeType, "tradeType");
        }
    }

    record GatewayBillResult(String channelCode, String billDate, String billType,
                             List<GatewayBillItem> items, String rawSummary) {
        public GatewayBillResult {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }
}
