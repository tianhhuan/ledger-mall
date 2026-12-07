package io.ledgermall.core.spi;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * SPI governing line-level discount allocation and platform/merchant cost-bearing split.
 */
public interface PromoAllocationStrategy {
    Future<PromoAllocationResult> allocate(MallScope scope, PromoAllocationInput input);

    /**
     * Sequential stacked allocation strictly ordered across promo layers:
     * platform coupon -> store coupon(s) -> points deduction.
     */
    default Future<StackedPromoResult> allocateStacked(MallScope scope, StackedPromoInput input) {
        if (scope == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope", "scope is required"));
        }
        if (input == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "input", "input is required"));
        }
        int n = input.lines().size();
        long[] remainingSubtotals = new long[n];
        long[] lineDiscounts = new long[n];
        long[] linePlatBears = new long[n];
        long[] lineMchBears = new long[n];
        for (int i = 0; i < n; i++) {
            remainingSubtotals[i] = input.lines().get(i).subtotalCents();
        }

        var layerAllocations = new ArrayList<StackedLayerAllocation>();
        Future<Void> chain = Future.succeededFuture();
        for (StackedPromoLayer layer : input.layers()) {
            if (layer.totalDiscountCents() <= 0L) {
                continue;
            }
            chain = chain.compose(ignored -> {
                var targetLines = new ArrayList<PromoTargetLine>(n);
                for (int i = 0; i < n; i++) {
                    PromoTargetLine base = input.lines().get(i);
                    boolean eligible = base.eligible()
                            && (layer.targetMerchantId() == 0L || layer.targetMerchantId() == base.merchantId());
                    targetLines.add(new PromoTargetLine(
                            base.lineId(), base.merchantId(), remainingSubtotals[i], eligible));
                }
                return allocate(scope, new PromoAllocationInput(
                        layer.totalDiscountCents(), layer.fundingParty(), layer.platformShareBps(), targetLines))
                        .map(res -> {
                            for (int i = 0; i < n; i++) {
                                AllocatedLineDiscount alloc = res.lineAllocations().get(i);
                                if (alloc.discountCents() <= 0L) {
                                    continue;
                                }
                                remainingSubtotals[i] = Math.subtractExact(remainingSubtotals[i], alloc.discountCents());
                                lineDiscounts[i] = Math.addExact(lineDiscounts[i], alloc.discountCents());
                                linePlatBears[i] = Math.addExact(linePlatBears[i], alloc.platformBearCents());
                                lineMchBears[i] = Math.addExact(lineMchBears[i], alloc.merchantBearCents());
                                layerAllocations.add(new StackedLayerAllocation(
                                        layer.promoType(),
                                        layer.promoId(),
                                        layer.couponNo(),
                                        alloc.lineId(),
                                        alloc.merchantId(),
                                        alloc.discountCents(),
                                        alloc.platformBearCents(),
                                        alloc.merchantBearCents(),
                                        layer.fundingParty(),
                                        layer.platformShareBps()));
                            }
                            return null;
                        });
            });
        }

        return chain.map(ignored -> {
            var summaries = new ArrayList<StackedLineSummary>(n);
            long totalDiscount = 0L;
            long totalPlatform = 0L;
            long totalMerchant = 0L;
            for (int i = 0; i < n; i++) {
                PromoTargetLine base = input.lines().get(i);
                long d = lineDiscounts[i];
                long p = linePlatBears[i];
                long m = lineMchBears[i];
                long payable = base.subtotalCents() - d;
                totalDiscount = Math.addExact(totalDiscount, d);
                totalPlatform = Math.addExact(totalPlatform, p);
                totalMerchant = Math.addExact(totalMerchant, m);
                summaries.add(new StackedLineSummary(
                        base.lineId(), base.merchantId(), base.subtotalCents(), d, p, m, payable));
            }
            return new StackedPromoResult(totalDiscount, totalPlatform, totalMerchant, summaries, layerAllocations);
        });
    }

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

    record StackedPromoLayer(String promoType, long promoId, String couponNo, long targetMerchantId,
                             long totalDiscountCents, FundingParty fundingParty, int platformShareBps) {
        public StackedPromoLayer {
            if (promoType == null || promoType.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "promoType", "promoType is required");
            }
            if (promoId < 0L) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "promoId", "promoId must be >= 0");
            }
            if (targetMerchantId < 0L) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "targetMerchantId",
                        "targetMerchantId must be >= 0");
            }
            if (totalDiscountCents < 0L) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "totalDiscountCents",
                        "totalDiscountCents must be >= 0");
            }
            Objects.requireNonNull(fundingParty, "fundingParty");
            if (platformShareBps < 0 || platformShareBps > 10_000) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "platformShareBps",
                        "platformShareBps must be between 0 and 10000");
            }
        }
    }

    record StackedPromoInput(List<PromoTargetLine> lines, List<StackedPromoLayer> layers) {
        public StackedPromoInput {
            lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
            if (lines.isEmpty()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "lines", "lines must not be empty");
            }
            layers = layers == null ? List.of() : List.copyOf(layers);
        }
    }

    record StackedLayerAllocation(String promoType, long promoId, String couponNo, long lineId, long merchantId,
                                  long discountCents, long platformBearCents, long merchantBearCents,
                                  FundingParty fundingParty, int platformShareBps) {
        public StackedLayerAllocation {
            if (promoType == null || promoType.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "promoType", "promoType is required");
            }
            if (lineId <= 0L || merchantId <= 0L) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "lineId",
                        "lineId and merchantId must be positive");
            }
            if (discountCents < 0L || platformBearCents < 0L || merchantBearCents < 0L) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH, "layer amounts must be >= 0");
            }
            if (Math.addExact(platformBearCents, merchantBearCents) != discountCents) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH,
                        "layer platformBearCents + merchantBearCents must equal discountCents");
            }
            Objects.requireNonNull(fundingParty, "fundingParty");
        }
    }

    record StackedLineSummary(long lineId, long merchantId, long lineSubtotalCents,
                              long totalDiscountCents, long platformBearCents, long merchantBearCents,
                              long payableAmountCents) {
        public StackedLineSummary {
            if (lineId <= 0L || merchantId <= 0L) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "lineId",
                        "lineId and merchantId must be positive");
            }
            if (lineSubtotalCents < 0L || totalDiscountCents < 0L || platformBearCents < 0L
                    || merchantBearCents < 0L || payableAmountCents < 0L) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH, "line summary amounts must be >= 0");
            }
            if (Math.addExact(platformBearCents, merchantBearCents) != totalDiscountCents) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH,
                        "line platformBearCents + merchantBearCents must equal totalDiscountCents");
            }
            if (lineSubtotalCents - totalDiscountCents != payableAmountCents) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH,
                        "lineSubtotalCents - totalDiscountCents must equal payableAmountCents");
            }
        }
    }

    record StackedPromoResult(long totalDiscountCents, long platformBearCents, long merchantBearCents,
                              List<StackedLineSummary> lineSummaries,
                              List<StackedLayerAllocation> layerAllocations) {
        public StackedPromoResult {
            if (totalDiscountCents < 0L || platformBearCents < 0L || merchantBearCents < 0L) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH, "totals must be >= 0");
            }
            if (Math.addExact(platformBearCents, merchantBearCents) != totalDiscountCents) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH,
                        "platformBearCents + merchantBearCents must equal totalDiscountCents");
            }
            lineSummaries = List.copyOf(Objects.requireNonNull(lineSummaries, "lineSummaries"));
            layerAllocations = List.copyOf(Objects.requireNonNull(layerAllocations, "layerAllocations"));
            long sumD = 0L;
            long sumP = 0L;
            long sumM = 0L;
            for (StackedLineSummary s : lineSummaries) {
                sumD = Math.addExact(sumD, s.totalDiscountCents());
                sumP = Math.addExact(sumP, s.platformBearCents());
                sumM = Math.addExact(sumM, s.merchantBearCents());
            }
            if (sumD != totalDiscountCents || sumP != platformBearCents || sumM != merchantBearCents) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH,
                        "Stacked line summaries do not sum to total allocation");
            }
            long layerD = 0L;
            long layerP = 0L;
            long layerM = 0L;
            for (StackedLayerAllocation l : layerAllocations) {
                layerD = Math.addExact(layerD, l.discountCents());
                layerP = Math.addExact(layerP, l.platformBearCents());
                layerM = Math.addExact(layerM, l.merchantBearCents());
            }
            if (layerD != totalDiscountCents || layerP != platformBearCents || layerM != merchantBearCents) {
                throw new MallException(MallErrorCode.PROMO_ALLOCATION_MISMATCH,
                        "Stacked layer allocations do not sum to total allocation");
            }
        }
    }
}
