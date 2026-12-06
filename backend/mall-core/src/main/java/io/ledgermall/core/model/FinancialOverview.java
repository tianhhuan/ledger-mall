package io.ledgermall.core.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Financial-grade operational overview aggregated by paid_at and refunded_at in integer cents.
 */
public record FinancialOverview(
        Instant from,
        Instant to,
        Long merchantId,
        long paidGmvCents,
        long refundTotalCents,
        long netTurnoverCents,
        long paidOrderCount,
        long itemPayableAmountCents,
        List<TrendPoint> trend) {
    public FinancialOverview {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        trend = trend == null ? List.of() : List.copyOf(trend);
    }

    public record TrendPoint(
            String date,
            long paidGmvCents,
            long refundTotalCents,
            long netTurnoverCents,
            long orderCount) {
        public TrendPoint {
            Objects.requireNonNull(date, "date");
        }
    }
}
