package io.ledgermall.core.spi;

/**
 * Lightweight, non-blocking metrics hook for mall-core domain events.
 */
public interface MallMetricsPort {
    MallMetricsPort NOOP = new MallMetricsPort() {};

    default void recordOrderCreated() {}

    default void recordPaymentResult(boolean success) {}

    default void recordSeckillHit() {}

    default void recordSeckillRateLimited() {}

    default void recordAfterSaleCreated() {}

    default void recordAfterSaleArbitrationAdvance() {}
}
