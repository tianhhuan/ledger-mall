package io.ledgermall.b2b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * B2B2C settlement strategy: routes captured payments to platform escrow, splits completed settlements
 * into merchant payable + platform commission, and reverses proportionally on refund.
 */
public final class B2b2cSettlementStrategy implements SettlementStrategy {
    public static final int DEFAULT_COMMISSION_BPS = 500;
    private static final BigInteger BPS_SCALE = BigInteger.valueOf(10_000L);

    private final int defaultCommissionBps;

    public B2b2cSettlementStrategy() {
        this(DEFAULT_COMMISSION_BPS);
    }

    public B2b2cSettlementStrategy(int defaultCommissionBps) {
        if (defaultCommissionBps < 0 || defaultCommissionBps > 10_000) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "defaultCommissionBps",
                    "defaultCommissionBps must be between 0 and 10000");
        }
        this.defaultCommissionBps = defaultCommissionBps;
    }

    public int defaultCommissionBps() {
        return defaultCommissionBps;
    }

    @Override
    public Future<SettlementPlan> planSettlement(MallScope scope, SettlementRequest request) {
        if (scope == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope", "scope is required"));
        }
        if (request == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "request", "request is required"));
        }
        long gross = request.grossAmountCents();
        int commissionBps = request.commissionBpsOverride() != null
                ? request.commissionBpsOverride()
                : defaultCommissionBps;
        long commission = BigInteger.valueOf(gross)
                .multiply(BigInteger.valueOf(commissionBps))
                .divide(BPS_SCALE)
                .longValueExact();
        long merchantNet = gross - commission;

        return switch (request.eventType()) {
            case PAY_CAPTURED -> {
                List<SettlementLeg> legs = List.of(
                        new SettlementLeg("PLATFORM_CASH_CLEARING", B2b2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID,
                                SettlementSide.DEBIT, gross, "B2B2C payment captured for " + request.orderNo()),
                        new SettlementLeg("PLATFORM_ESCROW_PAYABLE", request.merchantId(),
                                SettlementSide.CREDIT, gross, "B2B2C merchant escrow for " + request.orderNo()));
                yield Future.succeededFuture(new SettlementPlan(
                        request.eventType(), request.orderNo(), request.merchantId(), 0L, gross, legs));
            }
            case ORDER_COMPLETED -> {
                var legs = new ArrayList<SettlementLeg>(3);
                legs.add(new SettlementLeg("PLATFORM_ESCROW_PAYABLE", request.merchantId(),
                        SettlementSide.DEBIT, gross, "B2B2C escrow release for " + request.orderNo()));
                if (merchantNet > 0L) {
                    legs.add(new SettlementLeg("MERCHANT_SETTLEMENT_PAYABLE", request.merchantId(),
                            SettlementSide.CREDIT, merchantNet, "B2B2C merchant net payable for " + request.orderNo()));
                }
                if (commission > 0L) {
                    legs.add(new SettlementLeg("PLATFORM_COMMISSION_REVENUE",
                            B2b2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID,
                            SettlementSide.CREDIT, commission, "B2B2C platform commission for " + request.orderNo()));
                }
                yield Future.succeededFuture(new SettlementPlan(
                        request.eventType(), request.orderNo(), request.merchantId(), commission, merchantNet, legs));
            }
            case AFTER_SALE_REFUNDED -> {
                var legs = new ArrayList<SettlementLeg>(3);
                if (merchantNet > 0L) {
                    legs.add(new SettlementLeg("MERCHANT_SETTLEMENT_PAYABLE", request.merchantId(),
                            SettlementSide.DEBIT, merchantNet, "B2B2C merchant refund clawback for " + request.orderNo()));
                }
                if (commission > 0L) {
                    legs.add(new SettlementLeg("PLATFORM_COMMISSION_REVENUE",
                            B2b2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID,
                            SettlementSide.DEBIT, commission, "B2B2C commission refund clawback for " + request.orderNo()));
                }
                legs.add(new SettlementLeg("PLATFORM_REFUND_PAYABLE", B2b2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID,
                        SettlementSide.CREDIT, gross, "B2B2C buyer refund payable for " + request.orderNo()));
                yield Future.succeededFuture(new SettlementPlan(
                        request.eventType(), request.orderNo(), request.merchantId(), commission, merchantNet, legs));
            }
        };
    }
}
