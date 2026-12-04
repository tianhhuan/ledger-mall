package io.ledgermall.b2b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import io.ledgermall.core.spi.ProportionalPromoAllocator;
import io.vertx.core.Future;
import java.math.BigInteger;
import java.util.ArrayList;

/**
 * B2B2C promo allocation strategy: allocates line discounts proportionally (tail remainder to last eligible line)
 * and splits platform vs. merchant cost-bearing per {@link FundingParty} and {@code platformShareBps}.
 */
public final class B2b2cPromoAllocationStrategy implements PromoAllocationStrategy {
    private static final BigInteger BPS_SCALE = BigInteger.valueOf(10_000L);

    @Override
    public Future<PromoAllocationResult> allocate(MallScope scope, PromoAllocationInput input) {
        if (scope == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope", "scope is required"));
        }
        if (input == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "input", "input is required"));
        }
        long[] lineDiscounts = ProportionalPromoAllocator.allocateBySubtotal(input.totalDiscountCents(), input.lines());
        var allocations = new ArrayList<AllocatedLineDiscount>(input.lines().size());
        long totalPlatform = 0L;
        long totalMerchant = 0L;
        for (int i = 0; i < input.lines().size(); i++) {
            PromoTargetLine line = input.lines().get(i);
            long discount = lineDiscounts[i];
            long platformBear = switch (input.fundingParty()) {
                case PLATFORM -> discount;
                case MERCHANT -> 0L;
                case SHARED -> BigInteger.valueOf(discount)
                        .multiply(BigInteger.valueOf(input.platformShareBps()))
                        .divide(BPS_SCALE)
                        .longValueExact();
            };
            long merchantBear = discount - platformBear;
            totalPlatform = Math.addExact(totalPlatform, platformBear);
            totalMerchant = Math.addExact(totalMerchant, merchantBear);
            allocations.add(new AllocatedLineDiscount(
                    line.lineId(),
                    line.merchantId(),
                    discount,
                    platformBear,
                    merchantBear));
        }
        return Future.succeededFuture(new PromoAllocationResult(
                input.totalDiscountCents(),
                totalPlatform,
                totalMerchant,
                allocations));
    }
}
