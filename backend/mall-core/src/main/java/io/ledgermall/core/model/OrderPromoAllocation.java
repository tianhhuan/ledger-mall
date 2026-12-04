package io.ledgermall.core.model;

import io.ledgermall.core.spi.PromoAllocationStrategy;
import java.time.Instant;
import java.util.Objects;

/**
 * Line-level promotional discount and cost-bearing audit record.
 */
public record OrderPromoAllocation(long id, String tenantId, String payOrderNo, String orderNo, long orderItemId,
                                   long merchantId, String promoType, long promoId, String couponNo,
                                   PromoAllocationStrategy.FundingParty fundingParty, int platformShareBps,
                                   long totalDiscountCents, long platformBearCents, long merchantBearCents,
                                   Instant createdAt) {
    public OrderPromoAllocation {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(payOrderNo, "payOrderNo");
        Objects.requireNonNull(orderNo, "orderNo");
        Objects.requireNonNull(promoType, "promoType");
        Objects.requireNonNull(fundingParty, "fundingParty");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
