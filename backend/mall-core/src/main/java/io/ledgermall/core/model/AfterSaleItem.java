package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record AfterSaleItem(long id, String tenantId, long afterSaleId, String afterSaleNo, long orderId,
                            long orderItemId, long skuId, int quantity, long refundBuyerCents,
                            long refundPlatformPromoCents, long refundMerchantPromoCents, Instant createdAt) {
    public AfterSaleItem {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(afterSaleNo, "afterSaleNo");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
