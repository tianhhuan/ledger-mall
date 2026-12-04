package io.ledgermall.core.command;

import io.ledgermall.core.model.CouponDiscountType;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import java.time.Instant;

/**
 * Command to create a coupon template.
 */
public record CreateCouponTemplateCommand(Long merchantId, String templateCode, String name,
                                          CouponDiscountType discountType,
                                          PromoAllocationStrategy.FundingParty fundingParty,
                                          int platformShareBps, long thresholdCents, long discountValue,
                                          long maxDiscountCents, int totalQuota, int perMemberLimit,
                                          Instant validFrom, Instant validTo) {}
