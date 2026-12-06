package io.ledgermall.b2b2c;

import io.ledgermall.channels.AlipayTransferClient;
import io.ledgermall.channels.ChannelTransferOutcome;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import java.util.Objects;

/**
 * {@link PayoutGateway} implementation backed by Alipay {@code alipay.fund.trans.uni.transfer}.
 */
public final class AlipayTransferPayoutGateway implements PayoutGateway {
    public static final String CHANNEL_CODE = "ALIPAY_TRANSFER";

    private final AlipayTransferClient client;

    public AlipayTransferPayoutGateway(AlipayTransferClient client) {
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
        String identityType = extractIdentityType(request.extraMetaJson());
        return client.transfer(
                        request.payoutRequestNo(),
                        request.amountCents(),
                        request.bankAccountPlain(),
                        identityType,
                        request.bankAccountHolder(),
                        "Merchant settlement withdrawal " + request.withdrawalNo())
                .map(WechatTransferPayoutGateway::toPayoutResult);
    }

    @Override
    public Future<PayoutResult> queryPayout(MallScope scope, String payoutRequestNo, String gatewayPayoutNo) {
        return client.queryTransfer(payoutRequestNo).map(WechatTransferPayoutGateway::toPayoutResult);
    }

    private static String extractIdentityType(String extraMetaJson) {
        if (extraMetaJson == null || extraMetaJson.isBlank()) {
            return "ALIPAY_LOGON_ID";
        }
        try {
            JsonObject json = new JsonObject(extraMetaJson);
            String val = json.getString("identityType");
            if (val != null && !val.isBlank()) {
                return val.strip();
            }
        } catch (RuntimeException ignored) {
            // Fall back to default identity type when metadata JSON is absent or malformed
        }
        return "ALIPAY_LOGON_ID";
    }
}
