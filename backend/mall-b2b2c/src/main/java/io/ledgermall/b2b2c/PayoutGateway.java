package io.ledgermall.b2b2c;

import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import java.util.Objects;

/**
 * SPI for executing external merchant enterprise payouts without holding database locks.
 */
public interface PayoutGateway {
    enum PayoutStatus {
        SUCCEEDED,
        PENDING,
        UNKNOWN,
        FAILED
    }

    String channelCode();

    default boolean isConfigured() {
        return true;
    }

    Future<PayoutResult> payout(MallScope scope, PayoutRequest request);

    default Future<PayoutResult> queryPayout(MallScope scope, String payoutRequestNo, String gatewayPayoutNo) {
        return Future.succeededFuture(new PayoutResult(
                PayoutStatus.UNKNOWN, false, gatewayPayoutNo, null,
                "UNSUPPORTED_QUERY", "Query not supported by payout channel " + channelCode(), null));
    }

    record PayoutRequest(
            String withdrawalNo,
            String payoutRequestNo,
            long merchantId,
            long amountCents,
            String currency,
            String bankName,
            String bankAccountHolder,
            String bankAccountPlain,
            String channelType,
            int attemptNo,
            String extraMetaJson) {
        public PayoutRequest(String withdrawalNo, String payoutRequestNo, long merchantId,
                             long amountCents, String currency, String bankName,
                             String bankAccountHolder, String bankAccountPlain) {
            this(withdrawalNo, payoutRequestNo, merchantId, amountCents, currency,
                    bankName, bankAccountHolder, bankAccountPlain, null, 1, null);
        }
    }

    record PayoutResult(
            PayoutStatus status,
            boolean succeeded,
            String gatewayPayoutNo,
            String subStatus,
            String failureCode,
            String failureReason,
            String rawResponse) {
        public PayoutResult {
            Objects.requireNonNull(status, "status");
        }

        public PayoutResult(boolean succeeded, String gatewayPayoutNo, String failureReason) {
            this(succeeded ? PayoutStatus.SUCCEEDED : PayoutStatus.FAILED,
                    succeeded, gatewayPayoutNo, null, null, failureReason, null);
        }

        public PayoutResult(PayoutStatus status, String gatewayPayoutNo, String subStatus,
                            String failureCode, String failureReason, String rawResponse) {
            this(status, status == PayoutStatus.SUCCEEDED, gatewayPayoutNo,
                    subStatus, failureCode, failureReason, rawResponse);
        }
    }
}
