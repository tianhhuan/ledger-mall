package io.ledgermall.core.service;

import java.math.BigInteger;

/**
 * Pure line-level partial refund allocation calculator ensuring zero remainder loss on final refund.
 */
public final class AfterSaleRefundCalculator {
    private AfterSaleRefundCalculator() {}

    public record LineRefundAmounts(long refundBuyerCents, long refundPlatformPromoCents,
                                    long refundMerchantPromoCents) {}

    public static LineRefundAmounts allocateLine(long totalPayableCents, long totalPlatformDiscountCents,
                                                 long totalMerchantDiscountCents, int totalQty,
                                                 int priorQty, int requestQty,
                                                 long priorRefundBuyerCents, long priorRefundPlatformPromoCents,
                                                 long priorRefundMerchantPromoCents) {
        if (priorQty + requestQty == totalQty) {
            return new LineRefundAmounts(
                    totalPayableCents - priorRefundBuyerCents,
                    totalPlatformDiscountCents - priorRefundPlatformPromoCents,
                    totalMerchantDiscountCents - priorRefundMerchantPromoCents);
        }
        return new LineRefundAmounts(
                proportionalFloor(totalPayableCents, requestQty, totalQty),
                proportionalFloor(totalPlatformDiscountCents, requestQty, totalQty),
                proportionalFloor(totalMerchantDiscountCents, requestQty, totalQty));
    }

    public static long proportionalFloor(long totalCents, int qty, int totalQty) {
        if (totalCents == 0L || qty == 0) {
            return 0L;
        }
        return BigInteger.valueOf(totalCents)
                .multiply(BigInteger.valueOf(qty))
                .divide(BigInteger.valueOf(totalQty))
                .longValueExact();
    }
}
