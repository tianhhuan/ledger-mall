package io.ledgermall.b2b2c;

import java.time.Instant;

/**
 * Merchant multi-channel payout account ({@code BANK_CARD}, {@code WECHAT_TRANSFER}, {@code ALIPAY_TRANSFER}).
 * Plaintext identifier is stored encrypted at rest via {@link BankAccountCipher} and never serialized to HTTP views.
 */
public record MerchantPayoutAccount(
        long id,
        String tenantId,
        String accountNo,
        long merchantId,
        String channelType,
        String accountName,
        String accountHolder,
        String accountIdentifierMasked,
        String extraMetaJson,
        boolean isDefault,
        String status,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    public enum ChannelType {
        BANK_CARD,
        WECHAT_TRANSFER,
        ALIPAY_TRANSFER
    }

    public record DecryptedAccount(
            MerchantPayoutAccount account,
            String plainIdentifier) {}
}
