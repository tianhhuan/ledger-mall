package io.ledgermall.core.spi;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Registry resolving {@link PaymentGateway} implementations by channel code.
 */
public interface PaymentGatewayRegistry {
    Optional<PaymentGateway> find(String channelCode);

    default List<PaymentGateway> listAll() {
        return List.of();
    }

    default PaymentGateway require(String channelCode) {
        if (channelCode == null || channelCode.isBlank()) {
            throw new MallException(MallErrorCode.PAYMENT_CHANNEL_NOT_FOUND, "channel", "Payment channel is required");
        }
        return find(channelCode).orElseThrow(() -> new MallException(
                MallErrorCode.PAYMENT_CHANNEL_NOT_FOUND, "channel",
                "Unsupported payment channel: " + channelCode));
    }

    static PaymentGatewayRegistry of(List<PaymentGateway> gateways) {
        Objects.requireNonNull(gateways, "gateways");
        var map = new LinkedHashMap<String, PaymentGateway>();
        for (PaymentGateway gw : gateways) {
            Objects.requireNonNull(gw, "gateway");
            String code = Objects.requireNonNull(gw.channelCode(), "channelCode");
            if (map.putIfAbsent(code, gw) != null) {
                throw new IllegalStateException("Duplicate PaymentGateway for channel: " + code);
            }
        }
        Map<String, PaymentGateway> immutable = Map.copyOf(map);
        List<PaymentGateway> all = List.copyOf(map.values());
        return new PaymentGatewayRegistry() {
            @Override
            public Optional<PaymentGateway> find(String channelCode) {
                return channelCode == null ? Optional.empty() : Optional.ofNullable(immutable.get(channelCode));
            }

            @Override
            public List<PaymentGateway> listAll() {
                return all;
            }
        };
    }
}
