package io.ledgermall.channels;

import java.util.Objects;

/**
 * Channel-neutral four-state transfer outcome returned by WeChat/Alipay enterprise payout clients.
 */
public record ChannelTransferOutcome(
        Status status,
        String gatewayPayoutNo,
        String subStatus,
        String failureCode,
        String failureReason,
        String rawResponse) {
    public enum Status {
        SUCCEEDED,
        PENDING,
        UNKNOWN,
        FAILED
    }

    public ChannelTransferOutcome {
        Objects.requireNonNull(status, "status");
    }

    public record VerifiedTransferCallback(
            String outBillNo,
            String transferBillNo,
            Status status,
            String subStatus,
            String failReason,
            String eventId,
            String rawPayload) {}
}
