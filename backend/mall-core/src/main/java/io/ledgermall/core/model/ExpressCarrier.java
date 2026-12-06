package io.ledgermall.core.model;

import java.util.Objects;

public record ExpressCarrier(
        long id,
        String code,
        String name,
        boolean requiresPhoneTail4,
        boolean isShow,
        boolean enabled) {
    public ExpressCarrier {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(name, "name");
    }
}
