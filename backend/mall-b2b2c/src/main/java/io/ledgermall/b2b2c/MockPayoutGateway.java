package io.ledgermall.b2b2c;

import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;

/**
 * Stateless deterministic mock payout gateway supporting idempotent success,
 * attempt-based transient {@code FAIL_ONCE}, {@code UNKNOWN_ONCE}, and {@code FAIL_ALWAYS}.
 * Attempt counts are persisted in {@code mall_merchant_payout_attempt} (zero in-memory state).
 */
public final class MockPayoutGateway implements PayoutGateway {
    public static final String CHANNEL_CODE = "MOCK_PAYOUT";

    @Override
    public String channelCode() {
        return CHANNEL_CODE;
    }

    @Override
    public Future<PayoutResult> payout(MallScope scope, PayoutRequest request) {
        if (request == null || request.withdrawalNo() == null || request.payoutRequestNo() == null) {
            return Future.succeededFuture(new PayoutResult(false, null, "Invalid payout request"));
        }
        String holder = request.bankAccountHolder() == null ? "" : request.bankAccountHolder();
        if (holder.contains("FAIL_ALWAYS")) {
            return Future.succeededFuture(new PayoutResult(
                    PayoutStatus.FAILED, null, null, "MOCK_FAIL_ALWAYS",
                    "Simulated permanent payout failure (FAIL_ALWAYS)", null));
        }
        if (holder.contains("UNKNOWN_ONCE") && request.attemptNo() <= 1) {
            return Future.succeededFuture(new PayoutResult(
                    PayoutStatus.UNKNOWN, null, null, "MOCK_UNKNOWN_ONCE",
                    "Simulated indeterminate payout outcome (UNKNOWN_ONCE)", null));
        }
        if (holder.contains("FAIL_ONCE") && request.attemptNo() <= 1) {
            return Future.succeededFuture(new PayoutResult(
                    PayoutStatus.FAILED, null, null, "MOCK_FAIL_ONCE",
                    "Simulated transient payout failure (FAIL_ONCE)", null));
        }
        return Future.succeededFuture(new PayoutResult(
                PayoutStatus.SUCCEEDED, "GWPAYOUT-" + request.payoutRequestNo(),
                null, null, null, null));
    }

    @Override
    public Future<PayoutResult> queryPayout(MallScope scope, String payoutRequestNo, String gatewayPayoutNo) {
        if (payoutRequestNo == null || payoutRequestNo.isBlank()) {
            return Future.succeededFuture(new PayoutResult(
                    PayoutStatus.FAILED, null, null, "INVALID_REQUEST_NO",
                    "payoutRequestNo is required", null));
        }
        if (gatewayPayoutNo != null && !gatewayPayoutNo.isBlank()) {
            return Future.succeededFuture(new PayoutResult(
                    PayoutStatus.SUCCEEDED, gatewayPayoutNo, null, null, null, null));
        }
        return Future.succeededFuture(new PayoutResult(
                PayoutStatus.SUCCEEDED, "GWPAYOUT-" + payoutRequestNo, null, null, null, null));
    }
}
