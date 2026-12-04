package io.ledgermall.core.spi;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import java.util.List;
import java.util.Objects;

/**
 * SPI governing double-entry accounting settlement plans across B2C and B2B2C.
 */
public interface SettlementStrategy {
    Future<SettlementPlan> planSettlement(MallScope scope, SettlementRequest request);

    enum SettlementEventType {
        PAY_CAPTURED,
        ORDER_COMPLETED,
        AFTER_SALE_REFUNDED
    }

    enum SettlementSide {
        DEBIT,
        CREDIT
    }

    record SettlementRequest(SettlementEventType eventType, String orderNo, long merchantId,
                             long grossAmountCents, long platformDiscountBearCents,
                             long merchantDiscountBearCents, Integer commissionBpsOverride) {
        public SettlementRequest {
            Objects.requireNonNull(eventType, "eventType");
            if (orderNo == null || orderNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "orderNo", "orderNo must not be blank");
            }
            if (merchantId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
            }
            if (grossAmountCents <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "grossAmountCents",
                        "grossAmountCents must be positive");
            }
            if (platformDiscountBearCents < 0 || merchantDiscountBearCents < 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "discountBearCents",
                        "discount bear amounts must be >= 0");
            }
            if (commissionBpsOverride != null && (commissionBpsOverride < 0 || commissionBpsOverride > 10_000)) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "commissionBpsOverride",
                        "commissionBpsOverride must be between 0 and 10000");
            }
        }
    }

    record SettlementLeg(String accountRole, long merchantId, SettlementSide side, long amountCents, String memo) {
        public SettlementLeg {
            if (accountRole == null || accountRole.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "accountRole", "accountRole must not be blank");
            }
            if (merchantId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
            }
            Objects.requireNonNull(side, "side");
            if (amountCents <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "amountCents", "amountCents must be positive");
            }
        }
    }

    record SettlementPlan(SettlementEventType eventType, String orderNo, long merchantId,
                          long platformCommissionCents, long merchantNetCents, List<SettlementLeg> legs) {
        public SettlementPlan {
            Objects.requireNonNull(eventType, "eventType");
            if (orderNo == null || orderNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "orderNo", "orderNo must not be blank");
            }
            if (merchantId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
            }
            if (platformCommissionCents < 0 || merchantNetCents < 0) {
                throw new MallException(MallErrorCode.UNBALANCED_SETTLEMENT,
                        "Commission and merchant net amounts must be >= 0");
            }
            legs = List.copyOf(Objects.requireNonNull(legs, "legs"));
            if (legs.isEmpty()) {
                throw new MallException(MallErrorCode.UNBALANCED_SETTLEMENT, "Settlement plan must contain legs");
            }
            long totalDebit = 0L;
            long totalCredit = 0L;
            for (SettlementLeg leg : legs) {
                if (leg.side() == SettlementSide.DEBIT) {
                    totalDebit = Math.addExact(totalDebit, leg.amountCents());
                } else {
                    totalCredit = Math.addExact(totalCredit, leg.amountCents());
                }
            }
            if (totalDebit != totalCredit) {
                throw new MallException(MallErrorCode.UNBALANCED_SETTLEMENT,
                        "Settlement debit (" + totalDebit + ") does not equal credit (" + totalCredit + ")");
            }
        }
    }
}
