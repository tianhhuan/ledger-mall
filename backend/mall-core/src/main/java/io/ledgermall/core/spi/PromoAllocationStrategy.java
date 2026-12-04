package io.ledgermall.core.spi;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import java.util.List;
import java.util.Objects;

/**
 * SPI governing line-level discount allocation and platform/merchant cost-bearing split.
 */
public interface PromoAllocationStrategy {
    Future<PromoAllocationResult> allocate(MallScope scope, PromoAllocationInput input);

    enum FundingParty {
        PLATFORM,
        MERCHANT,
        SHARED
    }

    record PromoTargetLine(long lineId, long merchantId, long subtotalCents, boolean eligible) {
        public PromoTargetLine {
            if (lineId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "lineId", "lineId must be positive");
            }
            if (merchantId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
            }
            if (subtotalCents < 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "subtotalCents", "subtotalCents must be >= 0");
            }
        }
    }

    record PromoAllocationInput(long totalDiscountCents, FundingParty fundingParty, int platformShareBps,
                                List<PromoTargetLine> lines) {
        public PromoAllocationInput {
            if (totalDiscountCents < 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "totalDiscountCents",
                        "totalDiscountCents must be >= 0");
            }
            Objects.requireNonNull(fundingParty, "fundingParty");
            if (platformShareBps < 0 || platformShareBps > 10_000) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "platformShareBps",
                        "platformShareBps must be between 0 and 10000");
            }
            lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
            if (lines.isEmpty()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "lines", "lines must not be empty");
            }
        }
    }

    record AllocatedLineDiscount(long lineId, long merchantId, long discountCents,
                                 long platformBearCents, long merchantBearCents) {
        public AllocatedLineDiscount {
            if (lineId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "lineId", "lineId must be positive");
            }
            if (merchantId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
            }
            if (discountCents < 0 || platformBearCents < 0 || merchantBearCents < 0) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH, "discount amounts must be >= 0");
            }
            if (Math.addExact(platformBearCents, merchantBearCents) != discountCents) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH,
                        "platformBearCents + merchantBearCents must equal discountCents");
            }
        }
    }

    record PromoAllocationResult(long totalDiscountCents, long platformBearCents, long merchantBearCents,
                                 List<AllocatedLineDiscount> lineAllocations) {
        public PromoAllocationResult {
            if (totalDiscountCents < 0 || platformBearCents < 0 || merchantBearCents < 0) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH, "discount totals must be >= 0");
            }
            if (Math.addExact(platformBearCents, merchantBearCents) != totalDiscountCents) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH,
                        "platformBearCents + merchantBearCents must equal totalDiscountCents");
            }
            lineAllocations = List.copyOf(Objects.requireNonNull(lineAllocations, "lineAllocations"));
            long sumDiscount = 0L;
            long sumPlatform = 0L;
            long sumMerchant = 0L;
            for (AllocatedLineDiscount line : lineAllocations) {
                sumDiscount = Math.addExact(sumDiscount, line.discountCents());
                sumPlatform = Math.addExact(sumPlatform, line.platformBearCents());
                sumMerchant = Math.addExact(sumMerchant, line.merchantBearCents());
            }
            if (sumDiscount != totalDiscountCents || sumPlatform != platformBearCents || sumMerchant != merchantBearCents) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH,
                        "Line discount allocations do not sum to total allocation");
            }
        }
    }
}
