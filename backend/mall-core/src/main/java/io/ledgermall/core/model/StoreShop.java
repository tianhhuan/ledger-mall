package io.ledgermall.core.model;

import java.util.Objects;

public record StoreShop(
        long merchantId,
        String merchantCode,
        String merchantName,
        String merchantType,
        String status,
        String logoUrl,
        String bannerUrl,
        String shopDescription,
        long onSaleSpuCount,
        long totalSoldQty) {
    public StoreShop {
        Objects.requireNonNull(merchantCode, "merchantCode");
        Objects.requireNonNull(merchantName, "merchantName");
        Objects.requireNonNull(merchantType, "merchantType");
        Objects.requireNonNull(status, "status");
    }
}
