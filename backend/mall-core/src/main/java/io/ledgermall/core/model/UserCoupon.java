package io.ledgermall.core.model;

import io.ledgermall.core.spi.PromoAllocationStrategy;
import java.time.Instant;
import java.util.Objects;

/**
 * Immutable member-claimed coupon instance enriched with template discount rules.
 */
public record UserCoupon(long id, String tenantId, String couponNo, long templateId, long memberId,
                         long merchantId, PromoAllocationStrategy.FundingParty fundingParty,
                         int platformShareBps, CouponDiscountType discountType, long thresholdCents,
                         long discountValue, long maxDiscountCents, String templateName,
                         UserCouponStatus status, String lockedPayOrderNo, String usedPayOrderNo,
                         Instant lockedAt, Instant usedAt, Instant validFrom, Instant validTo,
                         long version, Instant createdAt, Instant updatedAt) {
    public UserCoupon {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(couponNo, "couponNo");
        Objects.requireNonNull(fundingParty, "fundingParty");
        Objects.requireNonNull(discountType, "discountType");
        Objects.requireNonNull(templateName, "templateName");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(validFrom, "validFrom");
        Objects.requireNonNull(validTo, "validTo");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
