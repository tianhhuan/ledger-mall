package io.ledgermall.core.spi;

import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;

/**
 * Optional SPI hook implemented by Path B extensions to converge in-flight payouts during compensation patrols.
 */
public interface PayoutCompensatorHook {
    PayoutCompensatorHook NOOP = scope -> Future.succeededFuture(new CompensateCounts(0, 0));

    Future<CompensateCounts> compensatePendingPayouts(MallScope scope);

    record CompensateCounts(int checkedCount, int convergedCount) {}
}
