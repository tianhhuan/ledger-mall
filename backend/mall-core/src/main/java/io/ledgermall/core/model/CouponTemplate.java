package io.ledgermall.core.model;

import io.ledgermall.core.spi.PromoAllocationStrategy;
import java.time.Instant;
import java.util.Objects;

/**
 * Immutable coupon template definition.
 */
public record CouponTemplate(long id, String tenantId, long merchantId, String templateCode, String name,
                             CouponDiscountType discountType, PromoAllocationStrategy.FundingParty fundingParty,
                             int platformShareBps, long thresholdCents, long discountValue, long maxDiscountCents,
                             int totalQuota, int issuedQty, int perMemberLimit, Instant validFrom,
                             Instant validTo, CouponTemplateStatus status, long version,
                             Instant createdAt, Instant updatedAt) {
    public CouponTemplate {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(templateCode, "templateCode");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(discountType, "discountType");
        Objects.requireNonNull(fundingParty, "fundingParty");
        Objects.requireNonNull(validFrom, "validFrom");
        Objects.requireNonNull(validTo, "validTo");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
