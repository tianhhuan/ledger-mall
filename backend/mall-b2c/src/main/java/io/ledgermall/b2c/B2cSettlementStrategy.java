package io.ledgermall.b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import java.util.List;

/**
 * B2C settlement strategy: generates zero-commission balanced double-entry legs for self-operated merchant 1.
 */
public final class B2cSettlementStrategy implements SettlementStrategy {
    @Override
    public Future<SettlementPlan> planSettlement(MallScope scope, SettlementRequest request) {
        if (scope == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope", "scope is required"));
        }
        if (request == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "request", "request is required"));
        }
        long merchantId = B2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID;
        long amount = request.grossAmountCents();
        List<SettlementLeg> legs = switch (request.eventType()) {
            case PAY_CAPTURED -> List.of(
                    new SettlementLeg("PLATFORM_CASH_CLEARING", merchantId, SettlementSide.DEBIT, amount,
                            "B2C payment captured for " + request.orderNo()),
                    new SettlementLeg("PLATFORM_ESCROW_PAYABLE", merchantId, SettlementSide.CREDIT, amount,
                            "B2C escrow liability for " + request.orderNo()));
            case ORDER_COMPLETED -> List.of(
                    new SettlementLeg("PLATFORM_ESCROW_PAYABLE", merchantId, SettlementSide.DEBIT, amount,
                            "B2C order completed release for " + request.orderNo()),
                    new SettlementLeg("SELF_OPERATED_REVENUE", merchantId, SettlementSide.CREDIT, amount,
                            "B2C self-operated revenue for " + request.orderNo()));
            case AFTER_SALE_REFUNDED -> {
                String debitRole = request.orderSettled() ? "SELF_OPERATED_REVENUE" : "PLATFORM_ESCROW_PAYABLE";
                String targetRole = request.refundTargetAccountRole();
                SettlementLeg creditLeg = "BUYER_BALANCE".equals(targetRole)
                        ? new SettlementLeg("BUYER_BALANCE", merchantId, request.refundMemberId(),
                                SettlementSide.CREDIT, amount, "B2C buyer balance refund for " + request.orderNo())
                        : new SettlementLeg(targetRole, merchantId, SettlementSide.CREDIT, amount,
                                "B2C refund payable for " + request.orderNo());
                yield List.of(
                        new SettlementLeg(debitRole, merchantId, SettlementSide.DEBIT, amount,
                                "B2C refund reversal for " + request.orderNo()),
                        creditLeg);
            }
        };
        return Future.succeededFuture(new SettlementPlan(
                request.eventType(),
                request.orderNo(),
                merchantId,
                0L,
                amount,
                legs,
                request.txIdempotencyKey()));
    }
}
