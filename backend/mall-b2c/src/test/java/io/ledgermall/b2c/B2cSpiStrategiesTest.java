package io.ledgermall.b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.GovernancePolicy.MerchantOperationType;
import io.ledgermall.core.spi.GovernancePolicy.ProductPublishContext;
import io.ledgermall.core.spi.GovernancePolicy.PublishDecision;
import io.ledgermall.core.spi.OrderSplitStrategy.OrderLineSpec;
import io.ledgermall.core.spi.PromoAllocationStrategy.FundingParty;
import io.ledgermall.core.spi.PromoAllocationStrategy.PromoAllocationInput;
import io.ledgermall.core.spi.PromoAllocationStrategy.PromoTargetLine;
import io.ledgermall.core.spi.SettlementStrategy.SettlementEventType;
import io.ledgermall.core.spi.SettlementStrategy.SettlementLeg;
import io.ledgermall.core.spi.SettlementStrategy.SettlementRequest;
import io.ledgermall.core.spi.SettlementStrategy.SettlementSide;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class B2cSpiStrategiesTest {
    private final MallScope customerScope = MallScope.customer("default", MallChannel.H5);

    @Test
    void scopePolicyNormalizesToSelfOperatedMerchantOne() {
        var policy = new B2cMerchantScopePolicy();
        assertEquals(1L, policy.defaultSelfOperatedMerchantId());

        var resolved = policy.resolveScope(customerScope).result();
        assertEquals(1L, resolved.scopedMerchantId());
        assertFalse(resolved.platformGlobalRead());

        var adminResolved = policy.resolveScope(MallScope.adminPlatform("default", 1L)).result();
        assertEquals(1L, adminResolved.scopedMerchantId());

        assertTrue(policy.assertWriteAllowed(customerScope, 1L).succeeded());
        Throwable denied = policy.assertWriteAllowed(customerScope, 2L).cause();
        assertInstanceOf(MallException.class, denied);
        assertEquals(MallErrorCode.MERCHANT_SCOPE_DENIED, ((MallException) denied).code());
    }

    @Test
    void orderSplitMergesAllLinesIntoSingleGroup() {
        var split = new B2cOrderSplitStrategy();
        var plan = split.split(customerScope, List.of(
                new OrderLineSpec(101L, 1L, 500L, 2, 1000L),
                new OrderLineSpec(102L, 1L, 300L, 1, 300L))).result();

        assertEquals(1, plan.groups().size());
        assertEquals(1L, plan.groups().getFirst().merchantId());
        assertEquals(1300L, plan.totalSubtotalCents());
    }

    @Test
    void promoAllocationAssignsTailRemainderAndPlatformBearsFullDiscount() {
        var promo = new B2cPromoAllocationStrategy();
        var result = promo.allocate(customerScope, new PromoAllocationInput(
                100L,
                FundingParty.SHARED,
                5000,
                List.of(
                        new PromoTargetLine(1L, 1L, 300L, true),
                        new PromoTargetLine(2L, 1L, 300L, true),
                        new PromoTargetLine(3L, 1L, 300L, true)))).result();

        assertEquals(100L, result.totalDiscountCents());
        assertEquals(100L, result.platformBearCents());
        assertEquals(0L, result.merchantBearCents());
        assertEquals(33L, result.lineAllocations().get(0).discountCents());
        assertEquals(33L, result.lineAllocations().get(1).discountCents());
        assertEquals(34L, result.lineAllocations().get(2).discountCents());
    }

    @Test
    void settlementGeneratesZeroCommissionBalancedPlans() {
        var settlement = new B2cSettlementStrategy();
        for (SettlementEventType type : SettlementEventType.values()) {
            var plan = settlement.planSettlement(customerScope,
                    new SettlementRequest(type, "ORD-B2C-1", 1L, 10_000L, 0L, 0L, null)).result();
            assertEquals(0L, plan.platformCommissionCents());
            assertEquals(10_000L, plan.merchantNetCents());
            long debit = plan.legs().stream().filter(l -> l.side() == SettlementSide.DEBIT)
                    .mapToLong(SettlementLeg::amountCents).sum();
            long credit = plan.legs().stream().filter(l -> l.side() == SettlementSide.CREDIT)
                    .mapToLong(SettlementLeg::amountCents).sum();
            assertEquals(10_000L, debit);
            assertEquals(debit, credit);
        }

        // Pre-settlement refund -> DR PLATFORM_ESCROW_PAYABLE, CR BUYER_BALANCE(member 77)
        var preRefund = settlement.planSettlement(customerScope,
                new SettlementRequest(SettlementEventType.AFTER_SALE_REFUNDED, "ORD-B2C-2", 1L,
                        4_000L, 0L, 0L, null, false, "BUYER_BALANCE", 77L, null, "AS-1")).result();
        assertEquals("PLATFORM_ESCROW_PAYABLE", preRefund.legs().get(0).accountRole());
        assertEquals("BUYER_BALANCE", preRefund.legs().get(1).accountRole());
        assertEquals(77L, preRefund.legs().get(1).memberId());
        assertEquals(77L, preRefund.legs().get(1).ledgerOwnerId());

        // Post-settlement refund -> DR SELF_OPERATED_REVENUE, CR PLATFORM_REFUND_PAYABLE
        var postRefund = settlement.planSettlement(customerScope,
                new SettlementRequest(SettlementEventType.AFTER_SALE_REFUNDED, "ORD-B2C-2", 1L,
                        4_000L, 0L, 0L, null, true, "PLATFORM_REFUND_PAYABLE", null, null, "AS-2")).result();
        assertEquals("SELF_OPERATED_REVENUE", postRefund.legs().get(0).accountRole());
        assertEquals("PLATFORM_REFUND_PAYABLE", postRefund.legs().get(1).accountRole());
    }

    @Test
    void governanceAutoApprovesAndRoutesAfterSaleDirectlyToPlatform() {
        var gov = new B2cGovernancePolicy();
        var pub = gov.evaluateProductPublish(customerScope,
                new ProductPublishContext(1L, "CAT-1", "PHYSICAL", 9900L)).result();
        assertEquals(PublishDecision.AUTO_APPROVED, pub.decision());

        var op = gov.evaluateMerchantOperation(customerScope, 1L, MerchantOperationType.CREATE_PRODUCT).result();
        assertTrue(op.allowed());
        assertFalse(op.requiresPlatformReview());

        var wf = gov.resolveAfterSaleWorkflow(customerScope, 1L, "DAMAGED").result();
        assertFalse(wf.merchantFirstReview());
    }

    @Test
    void stackedPromoAllocationAppliesPlatformThenStoreThenPointsWithFullPlatformBear() {
        var promo = new B2cPromoAllocationStrategy();
        var lines = List.of(
                new PromoTargetLine(1L, 1L, 6_000L, true),
                new PromoTargetLine(2L, 1L, 4_000L, true));
        var layers = List.of(
                new io.ledgermall.core.spi.PromoAllocationStrategy.StackedPromoLayer(
                        "PLATFORM_COUPON", 11L, "C-PLAT", 0L, 1_000L, FundingParty.PLATFORM, 10_000),
                new io.ledgermall.core.spi.PromoAllocationStrategy.StackedPromoLayer(
                        "MERCHANT_COUPON", 12L, "C-MCH", 1L, 500L, FundingParty.MERCHANT, 0),
                new io.ledgermall.core.spi.PromoAllocationStrategy.StackedPromoLayer(
                        "POINTS", 0L, null, 0L, 200L, FundingParty.PLATFORM, 10_000));
        var result = promo.allocateStacked(customerScope,
                new io.ledgermall.core.spi.PromoAllocationStrategy.StackedPromoInput(lines, layers)).result();

        assertEquals(1_700L, result.totalDiscountCents());
        assertEquals(1_700L, result.platformBearCents());
        assertEquals(0L, result.merchantBearCents());
        long payableSum = result.lineSummaries().stream()
                .mapToLong(io.ledgermall.core.spi.PromoAllocationStrategy.StackedLineSummary::payableAmountCents)
                .sum();
        assertEquals(8_300L, payableSum);
        assertEquals(6, result.layerAllocations().size());
    }
}
