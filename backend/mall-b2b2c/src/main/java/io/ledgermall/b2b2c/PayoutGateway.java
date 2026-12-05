package io.ledgermall.b2b2c;

import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;

/**
 * SPI for executing external merchant bank payouts without holding database locks.
 */
public interface PayoutGateway {
    String channelCode();

    Future<PayoutResult> payout(MallScope scope, PayoutRequest request);

    record PayoutRequest(
            String withdrawalNo,
            String payoutRequestNo,
            long merchantId,
            long amountCents,
            String currency,
            String bankName,
            String bankAccountHolder,
            String bankAccountPlain) {}

    record PayoutResult(
            boolean succeeded,
            String gatewayPayoutNo,
            String failureReason) {}
}
