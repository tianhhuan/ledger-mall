package io.ledgermall.b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import io.ledgermall.core.spi.ProportionalPromoAllocator;
import io.vertx.core.Future;
import java.util.ArrayList;

/**
 * B2C promo allocation strategy: allocates discounts proportionally with all cost borne by platform/self-operated.
 */
public final class B2cPromoAllocationStrategy implements PromoAllocationStrategy {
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
        for (int i = 0; i < input.lines().size(); i++) {
            PromoTargetLine line = input.lines().get(i);
            long discount = lineDiscounts[i];
            allocations.add(new AllocatedLineDiscount(
                    line.lineId(),
                    B2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID,
                    discount,
                    discount,
                    0L));
        }
        return Future.succeededFuture(new PromoAllocationResult(
                input.totalDiscountCents(),
                input.totalDiscountCents(),
                0L,
                allocations));
    }
}
