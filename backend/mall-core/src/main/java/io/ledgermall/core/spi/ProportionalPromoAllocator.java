package io.ledgermall.core.spi;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.spi.PromoAllocationStrategy.PromoTargetLine;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;

/**
 * Shared proportional allocation helper distributing cent amounts without rounding drift.
 */
public final class ProportionalPromoAllocator {
    private ProportionalPromoAllocator() {}

    public static long[] allocateBySubtotal(long totalDiscountCents, List<PromoTargetLine> lines) {
        long[] allocations = new long[lines.size()];
        if (totalDiscountCents == 0L) {
            return allocations;
        }
        long eligibleSubtotal = 0L;
        int lastEligibleIndex = -1;
        for (int i = 0; i < lines.size(); i++) {
            PromoTargetLine line = lines.get(i);
            if (line.eligible() && line.subtotalCents() > 0L) {
                eligibleSubtotal = Math.addExact(eligibleSubtotal, line.subtotalCents());
                lastEligibleIndex = i;
            }
        }
        if (lastEligibleIndex < 0 || totalDiscountCents > eligibleSubtotal) {
            throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH,
                    "Total discount (" + totalDiscountCents + ") exceeds eligible subtotal (" + eligibleSubtotal + ")");
        }
        BigInteger totalDiscBig = BigInteger.valueOf(totalDiscountCents);
        BigInteger totalSubBig = BigInteger.valueOf(eligibleSubtotal);
        long distributed = 0L;
        for (int i = 0; i < lines.size(); i++) {
            PromoTargetLine line = lines.get(i);
            if (!line.eligible() || line.subtotalCents() <= 0L) {
                continue;
            }
            if (i == lastEligibleIndex) {
                long remainder = totalDiscountCents - distributed;
                long capped = Math.min(remainder, line.subtotalCents());
                allocations[i] = capped;
                distributed += capped;
            } else {
                long share = totalDiscBig.multiply(BigInteger.valueOf(line.subtotalCents()))
                        .divide(totalSubBig)
                        .longValueExact();
                long capped = Math.min(share, line.subtotalCents());
                allocations[i] = capped;
                distributed += capped;
            }
        }
        long leftover = totalDiscountCents - distributed;
        if (leftover > 0L) {
            for (int i = lines.size() - 1; i >= 0 && leftover > 0L; i--) {
                PromoTargetLine line = lines.get(i);
                if (!line.eligible() || line.subtotalCents() <= 0L) {
                    continue;
                }
                long headroom = line.subtotalCents() - allocations[i];
                if (headroom > 0L) {
                    long add = Math.min(headroom, leftover);
                    allocations[i] += add;
                    leftover -= add;
                }
            }
        }
        if (leftover != 0L) {
            throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH,
                    "Unable to distribute promo discount without exceeding line subtotals: " + Arrays.toString(allocations));
        }
        return allocations;
    }
}
