package io.ledgermall.b2b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * B2B2C settlement strategy implementing Caliber B (platform-promo-included commission base)
 * with 3-tier dynamic commission resolution:
 * {@code ACTIVE mall_merchant_category_commission(merchant_id, category_id)}
 * &gt; {@code mall_merchant_profile.default_commission_bps}
 * &gt; {@code defaultCommissionBps (500 bps)}.
 */
public final class B2b2cSettlementStrategy implements SettlementStrategy {
    public static final int DEFAULT_COMMISSION_BPS = 500;
    private static final BigInteger BPS_SCALE = BigInteger.valueOf(10_000L);

    private final Pool pool;
    private final int defaultCommissionBps;

    public B2b2cSettlementStrategy() {
        this(null, DEFAULT_COMMISSION_BPS);
    }

    public B2b2cSettlementStrategy(int defaultCommissionBps) {
        this(null, defaultCommissionBps);
    }

    public B2b2cSettlementStrategy(Pool pool, int defaultCommissionBps) {
        if (defaultCommissionBps < 0 || defaultCommissionBps > 10_000) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "defaultCommissionBps",
                    "defaultCommissionBps must be between 0 and 10000");
        }
        this.pool = pool;
        this.defaultCommissionBps = defaultCommissionBps;
    }

    public int defaultCommissionBps() {
        return defaultCommissionBps;
    }

    @Override
    public boolean allowArbitrationClawbackAdvance() {
        return true;
    }

    @Override
    public Future<SettlementPlan> planSettlement(MallScope scope, SettlementRequest request) {
        if (scope == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope", "scope is required"));
        }
        if (request == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "request", "request is required"));
        }
        return resolveCommissionRates(scope, request)
                .map(resolved -> computePlan(request, resolved));
    }

    private Future<ResolvedRates> resolveCommissionRates(MallScope scope, SettlementRequest request) {
        if (request.commissionBpsOverride() != null) {
            return Future.succeededFuture(new ResolvedRates(request.commissionBpsOverride(), Map.of()));
        }
        boolean needsLookup = pool != null && (request.eventType() == SettlementEventType.ORDER_COMPLETED
                || (request.eventType() == SettlementEventType.AFTER_SALE_REFUNDED
                && request.orderSettled() && request.overrideCommissionCents() == null));
        if (!needsLookup) {
            return Future.succeededFuture(new ResolvedRates(defaultCommissionBps, Map.of()));
        }
        return B2b2cSql.first(pool, """
                        SELECT default_commission_bps
                        FROM mall_merchant_profile
                        WHERE tenant_id = ? AND merchant_id = ?
                        """, scope.tenantId(), request.merchantId())
                .compose(profileRow -> {
                    int merchantBps = profileRow == null
                            ? defaultCommissionBps : profileRow.getInteger("default_commission_bps");
                    if (request.lineItems().isEmpty()) {
                        return Future.succeededFuture(new ResolvedRates(merchantBps, Map.of()));
                    }
                    List<Long> categoryIds = request.lineItems().stream()
                            .map(SettlementLineItem::categoryId)
                            .distinct()
                            .toList();
                    String marks = String.join(",", Collections.nCopies(categoryIds.size(), "?"));
                    var args = new ArrayList<Object>(categoryIds.size() + 2);
                    args.add(scope.tenantId());
                    args.add(request.merchantId());
                    args.addAll(categoryIds);
                    return pool.preparedQuery("""
                                    SELECT category_id, commission_bps
                                    FROM mall_merchant_category_commission
                                    WHERE tenant_id = ?
                                      AND merchant_id = ?
                                      AND status = 'ACTIVE'
                                      AND category_id IN (%s)
                                    """.formatted(marks))
                            .execute(Tuple.from(args))
                            .map(rs -> {
                                var categoryBps = new LinkedHashMap<Long, Integer>();
                                for (Row row : rs) {
                                    categoryBps.put(row.getLong("category_id"), row.getInteger("commission_bps"));
                                }
                                return new ResolvedRates(merchantBps, Map.copyOf(categoryBps));
                            });
                });
    }

    private static SettlementPlan computePlan(SettlementRequest request, ResolvedRates rates) {
        long payAmount = request.grossAmountCents();
        long platformPromo = request.platformDiscountBearCents();

        return switch (request.eventType()) {
            case PAY_CAPTURED -> {
                List<SettlementLeg> legs = List.of(
                        new SettlementLeg("PLATFORM_CASH_CLEARING", B2b2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID,
                                SettlementSide.DEBIT, payAmount, "B2B2C payment captured for " + request.orderNo()),
                        new SettlementLeg("PLATFORM_ESCROW_PAYABLE", request.merchantId(),
                                SettlementSide.CREDIT, payAmount, "B2B2C merchant escrow for " + request.orderNo()));
                yield new SettlementPlan(
                        request.eventType(), request.orderNo(), request.merchantId(),
                        0L, payAmount, legs, request.txIdempotencyKey());
            }
            case ORDER_COMPLETED -> {
                long grossBase = Math.addExact(payAmount, platformPromo);
                long commission = computeTotalCommission(grossBase, request, rates);
                long merchantNet = grossBase - commission;
                var legs = new ArrayList<SettlementLeg>(4);
                if (payAmount > 0L) {
                    legs.add(new SettlementLeg("PLATFORM_ESCROW_PAYABLE", request.merchantId(),
                            SettlementSide.DEBIT, payAmount, "B2B2C escrow release for " + request.orderNo()));
                }
                if (platformPromo > 0L) {
                    legs.add(new SettlementLeg("PLATFORM_PROMO_EXPENSE",
                            B2b2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID,
                            SettlementSide.DEBIT, platformPromo,
                            "B2B2C platform promo subsidy for " + request.orderNo()));
                }
                if (commission > 0L) {
                    legs.add(new SettlementLeg("PLATFORM_COMMISSION_REVENUE",
                            B2b2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID,
                            SettlementSide.CREDIT, commission, "B2B2C platform commission for " + request.orderNo()));
                }
                if (merchantNet > 0L) {
                    legs.add(new SettlementLeg("MERCHANT_SETTLEMENT_PAYABLE", request.merchantId(),
                            SettlementSide.CREDIT, merchantNet,
                            "B2B2C merchant net payable for " + request.orderNo()));
                }
                yield new SettlementPlan(
                        request.eventType(), request.orderNo(), request.merchantId(),
                        commission, merchantNet, legs, request.txIdempotencyKey());
            }
            case AFTER_SALE_REFUNDED -> {
                long refundBuyer = payAmount;
                SettlementLeg refundTargetLeg = buildRefundTargetLeg(request, refundBuyer);
                if (!request.orderSettled()) {
                    var legs = List.of(
                            new SettlementLeg("PLATFORM_ESCROW_PAYABLE", request.merchantId(),
                                    SettlementSide.DEBIT, refundBuyer,
                                    "B2B2C pre-settlement escrow refund for " + request.orderNo()),
                            refundTargetLeg);
                    yield new SettlementPlan(
                            request.eventType(), request.orderNo(), request.merchantId(),
                            0L, refundBuyer, legs, request.txIdempotencyKey());
                }

                long refundGross = Math.addExact(refundBuyer, platformPromo);
                long refundCommission = request.overrideCommissionCents() != null
                        ? request.overrideCommissionCents()
                        : computeTotalCommission(refundGross, request, rates);
                if (refundCommission > refundGross) {
                    throw new MallException(MallErrorCode.UNBALANCED_SETTLEMENT,
                            "overrideCommissionCents (" + refundCommission + ") exceeds refundGross ("
                                    + refundGross + ")");
                }
                long merchantClawback = refundGross - refundCommission;
                long receivableAdvance = Math.min(Math.max(0L, request.receivableAdvanceCents()), merchantClawback);
                long payableDeduct = merchantClawback - receivableAdvance;
                var legs = new ArrayList<SettlementLeg>(5);
                if (payableDeduct > 0L) {
                    legs.add(new SettlementLeg("MERCHANT_SETTLEMENT_PAYABLE", request.merchantId(),
                            SettlementSide.DEBIT, payableDeduct,
                            "B2B2C merchant refund clawback for " + request.orderNo()));
                }
                if (receivableAdvance > 0L) {
                    legs.add(new SettlementLeg("MERCHANT_CLAWBACK_RECEIVABLE", request.merchantId(),
                            SettlementSide.DEBIT, receivableAdvance,
                            "B2B2C platform arbitration clawback advance for " + request.orderNo()));
                }
                if (refundCommission > 0L) {
                    legs.add(new SettlementLeg("PLATFORM_COMMISSION_REVENUE",
                            B2b2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID,
                            SettlementSide.DEBIT, refundCommission,
                            "B2B2C commission refund clawback for " + request.orderNo()));
                }
                if (platformPromo > 0L) {
                    legs.add(new SettlementLeg("PLATFORM_PROMO_EXPENSE",
                            B2b2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID,
                            SettlementSide.CREDIT, platformPromo,
                            "B2B2C platform promo reversal for " + request.orderNo()));
                }
                if (refundBuyer > 0L) {
                    legs.add(refundTargetLeg);
                }
                yield new SettlementPlan(
                        request.eventType(), request.orderNo(), request.merchantId(),
                        refundCommission, merchantClawback, legs, request.txIdempotencyKey());
            }
        };
    }

    private static long computeTotalCommission(long totalGrossBase, SettlementRequest request, ResolvedRates rates) {
        if (request.commissionBpsOverride() != null || request.lineItems().isEmpty()
                || rates.categoryBps().isEmpty()) {
            return computeCommission(totalGrossBase, rates.merchantDefaultBps());
        }
        var grossByBps = new LinkedHashMap<Integer, Long>();
        long linesSum = 0L;
        for (SettlementLineItem item : request.lineItems()) {
            linesSum = Math.addExact(linesSum, item.grossBaseCents());
            int effectiveBps = rates.categoryBps().getOrDefault(item.categoryId(), rates.merchantDefaultBps());
            grossByBps.merge(effectiveBps, item.grossBaseCents(), Math::addExact);
        }
        long remainder = totalGrossBase - linesSum;
        if (remainder > 0L) {
            grossByBps.merge(rates.merchantDefaultBps(), remainder, Math::addExact);
        }
        long totalCommission = 0L;
        for (Map.Entry<Integer, Long> entry : grossByBps.entrySet()) {
            totalCommission = Math.addExact(totalCommission, computeCommission(entry.getValue(), entry.getKey()));
        }
        return Math.min(totalCommission, totalGrossBase);
    }

    private static SettlementLeg buildRefundTargetLeg(SettlementRequest request, long refundBuyer) {
        String targetRole = request.refundTargetAccountRole();
        if ("BUYER_BALANCE".equals(targetRole)) {
            return new SettlementLeg("BUYER_BALANCE", B2b2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID,
                    request.refundMemberId(), SettlementSide.CREDIT, refundBuyer,
                    "B2B2C buyer balance refund for " + request.orderNo());
        }
        return new SettlementLeg(targetRole, B2b2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID,
                SettlementSide.CREDIT, refundBuyer, "B2B2C buyer refund payable for " + request.orderNo());
    }

    private static long computeCommission(long grossBase, int commissionBps) {
        return BigInteger.valueOf(grossBase)
                .multiply(BigInteger.valueOf(commissionBps))
                .divide(BPS_SCALE)
                .longValueExact();
    }

    private record ResolvedRates(int merchantDefaultBps, Map<Long, Integer> categoryBps) {}
}
