package io.ledgermall.b2b2c;

import io.ledgermall.channels.ChannelTransferOutcome;
import io.ledgermall.channels.ChannelTransferOutcome.Status;
import io.ledgermall.channels.WechatTransferClient;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import java.util.Objects;

/**
 * {@link PayoutGateway} implementation backed by WeChat Pay V3 merchant transfer bills.
 */
public final class WechatTransferPayoutGateway implements PayoutGateway {
    public static final String CHANNEL_CODE = "WECHAT_TRANSFER";

    private final WechatTransferClient client;

    public WechatTransferPayoutGateway(WechatTransferClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public String channelCode() {
        return CHANNEL_CODE;
    }

    @Override
    public boolean isConfigured() {
        return client.isConfigured();
    }

    @Override
    public Future<PayoutResult> payout(MallScope scope, PayoutRequest request) {
        if (request == null || request.withdrawalNo() == null || request.payoutRequestNo() == null) {
            return Future.succeededFuture(new PayoutResult(
                    PayoutStatus.FAILED, null, null, "INVALID_REQUEST", "Invalid payout request", null));
        }
        return client.transfer(
                        request.payoutRequestNo(),
                        request.amountCents(),
                        request.bankAccountPlain(),
                        request.bankAccountHolder(),
                        "Merchant settlement withdrawal " + request.withdrawalNo())
                .map(WechatTransferPayoutGateway::toPayoutResult);
    }

    @Override
    public Future<PayoutResult> queryPayout(MallScope scope, String payoutRequestNo, String gatewayPayoutNo) {
        return client.queryTransfer(payoutRequestNo).map(WechatTransferPayoutGateway::toPayoutResult);
    }

    static PayoutResult toPayoutResult(ChannelTransferOutcome outcome) {
        PayoutStatus status = switch (outcome.status()) {
            case SUCCEEDED -> PayoutStatus.SUCCEEDED;
            case PENDING -> PayoutStatus.PENDING;
            case UNKNOWN -> PayoutStatus.UNKNOWN;
            case FAILED -> PayoutStatus.FAILED;
        };
        if (status == PayoutStatus.PENDING && outcome.subStatus() == null) {
            return new PayoutResult(status, outcome.gatewayPayoutNo(), "PENDING",
                    outcome.failureCode(), outcome.failureReason(), outcome.rawResponse());
        }
        return new PayoutResult(
                status,
                outcome.gatewayPayoutNo(),
                outcome.subStatus(),
                outcome.failureCode(),
                outcome.failureReason(),
                outcome.rawResponse());
    }
}
