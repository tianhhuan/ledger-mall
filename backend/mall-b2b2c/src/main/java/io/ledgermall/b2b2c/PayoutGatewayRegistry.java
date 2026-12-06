package io.ledgermall.b2b2c;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry of pluggable {@link PayoutGateway} implementations keyed by channel code
 * ({@code MOCK_PAYOUT}, {@code WECHAT_TRANSFER}, {@code ALIPAY_TRANSFER}).
 */
public final class PayoutGatewayRegistry {
    private final Map<String, PayoutGateway> gateways = new ConcurrentHashMap<>();
    private final String defaultChannelCode;

    public PayoutGatewayRegistry(String defaultChannelCode, PayoutGateway... initial) {
        this.defaultChannelCode = normalizeCode(defaultChannelCode);
        if (initial != null) {
            for (PayoutGateway gw : initial) {
                if (gw != null) {
                    register(gw);
                }
            }
        }
    }

    public PayoutGatewayRegistry register(PayoutGateway gateway) {
        Objects.requireNonNull(gateway, "gateway");
        gateways.put(normalizeCode(gateway.channelCode()), gateway);
        return this;
    }

    public PayoutGateway get(String channelCode) {
        String code = normalizeCode(channelCode);
        PayoutGateway gw = gateways.get(code);
        if (gw == null) {
            throw new B2b2cException(B2b2cErrorCode.PAYOUT_CHANNEL_FAILED, "payoutChannel",
                    "Unsupported payout channel: " + channelCode);
        }
        return gw;
    }

    public PayoutGateway find(String channelCode) {
        if (channelCode == null || channelCode.isBlank()) {
            return null;
        }
        return gateways.get(normalizeCode(channelCode));
    }

    public PayoutGateway defaultGateway() {
        return get(defaultChannelCode);
    }

    public String defaultChannelCode() {
        return defaultChannelCode;
    }

    /**
     * Resolves the payout channel code for an account channelType ({@code BANK_CARD},
     * {@code WECHAT_TRANSFER}, {@code ALIPAY_TRANSFER}) or legacy {@code MOCK_PAYOUT}.
     */
    public String resolveChannelCodeForType(String channelType) {
        if (channelType == null || channelType.isBlank() || "BANK_CARD".equalsIgnoreCase(channelType.strip())) {
            return defaultChannelCode;
        }
        String normalized = normalizeCode(channelType);
        if (!gateways.containsKey(normalized)) {
            throw new B2b2cException(B2b2cErrorCode.PAYOUT_CHANNEL_FAILED, "channelType",
                    "Unsupported payout channel type: " + channelType);
        }
        return normalized;
    }

    public Map<String, PayoutGateway> snapshot() {
        return Map.copyOf(new LinkedHashMap<>(gateways));
    }

    public Collection<PayoutGateway> listAll() {
        return ListCopyHelper.copy(gateways.values());
    }

    private static String normalizeCode(String code) {
        if (code == null || code.isBlank()) {
            throw new B2b2cException(B2b2cErrorCode.INVALID_ARGUMENT, "payoutChannel",
                    "payoutChannel is required");
        }
        return code.strip().toUpperCase(Locale.ROOT);
    }

    private static final class ListCopyHelper {
        private static Collection<PayoutGateway> copy(Collection<PayoutGateway> values) {
            return java.util.List.copyOf(values);
        }
    }
}
