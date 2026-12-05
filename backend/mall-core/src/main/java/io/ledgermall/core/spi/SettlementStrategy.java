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

    default boolean allowArbitrationClawbackAdvance() {
        return false;
    }

    enum SettlementEventType {
        PAY_CAPTURED,
        ORDER_COMPLETED,
        AFTER_SALE_REFUNDED
    }

    enum SettlementSide {
        DEBIT,
        CREDIT
    }

    record SettlementLineItem(long orderItemId, long spuId, long categoryId, long grossBaseCents) {
        public SettlementLineItem {
            if (orderItemId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "orderItemId", "orderItemId must be positive");
            }
            if (spuId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "spuId", "spuId must be positive");
            }
            if (categoryId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "categoryId", "categoryId must be positive");
            }
            if (grossBaseCents < 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "grossBaseCents",
                        "grossBaseCents must be >= 0");
            }
        }
    }

    record SettlementRequest(SettlementEventType eventType, String orderNo, long merchantId,
                             long grossAmountCents, long platformDiscountBearCents,
                             long merchantDiscountBearCents, Integer commissionBpsOverride,
                             boolean orderSettled, String refundTargetAccountRole, Long refundMemberId,
                             Long overrideCommissionCents, String txIdempotencyKey,
                             List<SettlementLineItem> lineItems, long receivableAdvanceCents) {
        public SettlementRequest {
            Objects.requireNonNull(eventType, "eventType");
            if (orderNo == null || orderNo.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "orderNo", "orderNo must not be blank");
            }
            if (merchantId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
            }
            if (grossAmountCents < 0 || (grossAmountCents == 0 && platformDiscountBearCents == 0)) {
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
            if (overrideCommissionCents != null && overrideCommissionCents < 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "overrideCommissionCents",
                        "overrideCommissionCents must be >= 0");
            }
            if (receivableAdvanceCents < 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "receivableAdvanceCents",
                        "receivableAdvanceCents must be >= 0");
            }
            if (eventType == SettlementEventType.AFTER_SALE_REFUNDED) {
                if (refundTargetAccountRole == null || refundTargetAccountRole.isBlank()) {
                    refundTargetAccountRole = "PLATFORM_REFUND_PAYABLE";
                }
                if ("BUYER_BALANCE".equals(refundTargetAccountRole)
                        && (refundMemberId == null || refundMemberId <= 0)) {
                    throw new MallException(MallErrorCode.INVALID_ARGUMENT, "refundMemberId",
                            "refundMemberId must be positive for BUYER_BALANCE refunds");
                }
            }
            lineItems = lineItems == null ? List.of() : List.copyOf(lineItems);
        }

        public SettlementRequest(SettlementEventType eventType, String orderNo, long merchantId,
                                 long grossAmountCents, long platformDiscountBearCents,
                                 long merchantDiscountBearCents, Integer commissionBpsOverride) {
            this(eventType, orderNo, merchantId, grossAmountCents, platformDiscountBearCents,
                    merchantDiscountBearCents, commissionBpsOverride, true, null, null, null, null, List.of(), 0L);
        }

        public SettlementRequest(SettlementEventType eventType, String orderNo, long merchantId,
                                 long grossAmountCents, long platformDiscountBearCents,
                                 long merchantDiscountBearCents, Integer commissionBpsOverride,
                                 boolean orderSettled, String refundTargetAccountRole, Long refundMemberId,
                                 Long overrideCommissionCents, String txIdempotencyKey) {
            this(eventType, orderNo, merchantId, grossAmountCents, platformDiscountBearCents,
                    merchantDiscountBearCents, commissionBpsOverride, orderSettled, refundTargetAccountRole,
                    refundMemberId, overrideCommissionCents, txIdempotencyKey, List.of(), 0L);
        }

        public SettlementRequest(SettlementEventType eventType, String orderNo, long merchantId,
                                 long grossAmountCents, long platformDiscountBearCents,
                                 long merchantDiscountBearCents, Integer commissionBpsOverride,
                                 boolean orderSettled, String refundTargetAccountRole, Long refundMemberId,
                                 Long overrideCommissionCents, String txIdempotencyKey,
                                 List<SettlementLineItem> lineItems) {
            this(eventType, orderNo, merchantId, grossAmountCents, platformDiscountBearCents,
                    merchantDiscountBearCents, commissionBpsOverride, orderSettled, refundTargetAccountRole,
                    refundMemberId, overrideCommissionCents, txIdempotencyKey, lineItems, 0L);
        }
    }

    record SettlementLeg(String accountRole, long merchantId, Long memberId,
                         SettlementSide side, long amountCents, String memo) {
        public SettlementLeg {
            if (accountRole == null || accountRole.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "accountRole", "accountRole must not be blank");
            }
            if (merchantId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
            }
            if (memberId != null && memberId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "memberId", "memberId must be positive");
            }
            Objects.requireNonNull(side, "side");
            if (amountCents <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "amountCents", "amountCents must be positive");
            }
        }

        public SettlementLeg(String accountRole, long merchantId, SettlementSide side, long amountCents, String memo) {
            this(accountRole, merchantId, null, side, amountCents, memo);
        }

        public long ledgerOwnerId() {
            return memberId != null ? memberId : merchantId;
        }
    }

    record SettlementPlan(SettlementEventType eventType, String orderNo, long merchantId,
                          long platformCommissionCents, long merchantNetCents,
                          List<SettlementLeg> legs, String txIdempotencyKey) {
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

        public SettlementPlan(SettlementEventType eventType, String orderNo, long merchantId,
                              long platformCommissionCents, long merchantNetCents, List<SettlementLeg> legs) {
            this(eventType, orderNo, merchantId, platformCommissionCents, merchantNetCents, legs, null);
        }
    }
}
