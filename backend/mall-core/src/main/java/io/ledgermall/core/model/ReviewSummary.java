package io.ledgermall.core.model;

/**
 * Aggregated rating summary for published SPU reviews.
 */
public record ReviewSummary(
        long totalCount,
        int avgRatingTimes100,
        long positiveCount) {
}
