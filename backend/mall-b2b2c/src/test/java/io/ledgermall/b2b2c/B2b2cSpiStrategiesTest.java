package io.ledgermall.b2b2c;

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

final class B2b2cSpiStrategiesTest {
    private final MallScope adminScope = MallScope.adminPlatform("default", 1L);
    private final MallScope merchant20Scope = MallScope.merchant("default", 20L, MallChannel.MERCHANT_PORTAL, 500L);
    private final MallScope customerScope = MallScope.customer("default", MallChannel.WEAPP);

    @Test
    void scopePolicyIsolatesMerchantsAndAllowsPlatformGlobalRead() {
        var policy = new B2b2cMerchantScopePolicy();
        var adminResolved = policy.resolveScope(adminScope).result();
        assertTrue(adminResolved.platformGlobalRead());
        assertNull(adminResolved.scopedMerchantId());

        var m20Resolved = policy.resolveScope(merchant20Scope).result();
        assertFalse(m20Resolved.platformGlobalRead());
        assertEquals(20L, m20Resolved.scopedMerchantId());

        assertTrue(policy.assertWriteAllowed(merchant20Scope, 20L).succeeded());
        Throwable crossMerchant = policy.assertWriteAllowed(merchant20Scope, 30L).cause();
        assertInstanceOf(MallException.class, crossMerchant);
        assertEquals(MallErrorCode.MERCHANT_SCOPE_DENIED, ((MallException) crossMerchant).code());

        assertTrue(policy.assertWriteAllowed(adminScope, 30L).succeeded());
    }

    @Test
    void orderSplitGroupsLinesByMerchantIdAscending() {
        var split = new B2b2cOrderSplitStrategy();
        var plan = split.split(customerScope, List.of(
                new OrderLineSpec(1L, 30L, 1000L, 1, 1000L),
                new OrderLineSpec(2L, 10L, 500L, 2, 1000L),
                new OrderLineSpec(3L, 30L, 250L, 2, 500L))).result();

        assertEquals(2, plan.groups().size());
        assertEquals(10L, plan.groups().get(0).merchantId());
        assertEquals(1000L, plan.groups().get(0).subtotalCents());
        assertEquals(30L, plan.groups().get(1).merchantId());
        assertEquals(1500L, plan.groups().get(1).subtotalCents());
        assertEquals(2500L, plan.totalSubtotalCents());
    }

    @Test
    void promoAllocationConservesTotalAndPlatformMerchantBearAcrossFundingParties() {
        var promo = new B2b2cPromoAllocationStrategy();
        var lines = List.of(
                new PromoTargetLine(1L, 10L, 1000L, true),
                new PromoTargetLine(2L, 20L, 2000L, true),
                new PromoTargetLine(3L, 20L, 1000L, false));

        var shared = promo.allocate(customerScope,
                new PromoAllocationInput(100L, FundingParty.SHARED, 3000, lines)).result();
        assertEquals(100L, shared.totalDiscountCents());
        assertEquals(shared.totalDiscountCents(), shared.platformBearCents() + shared.merchantBearCents());
        assertEquals(33L, shared.lineAllocations().get(0).discountCents());
        assertEquals(67L, shared.lineAllocations().get(1).discountCents());
        assertEquals(0L, shared.lineAllocations().get(2).discountCents());
        assertEquals(9L, shared.lineAllocations().get(0).platformBearCents());
        assertEquals(24L, shared.lineAllocations().get(0).merchantBearCents());
        assertEquals(20L, shared.lineAllocations().get(1).platformBearCents());
        assertEquals(47L, shared.lineAllocations().get(1).merchantBearCents());

        var platformOnly = promo.allocate(customerScope,
                new PromoAllocationInput(100L, FundingParty.PLATFORM, 0, lines)).result();
        assertEquals(100L, platformOnly.platformBearCents());
        assertEquals(0L, platformOnly.merchantBearCents());

        var merchantOnly = promo.allocate(customerScope,
                new PromoAllocationInput(100L, FundingParty.MERCHANT, 10_000, lines)).result();
        assertEquals(0L, merchantOnly.platformBearCents());
        assertEquals(100L, merchantOnly.merchantBearCents());
    }

    @Test
    void settlementComputesCommissionAndBalancedDoubleEntryForAllEvents() {
        var settlement = new B2b2cSettlementStrategy(500);

        var captured = settlement.planSettlement(customerScope,
                new SettlementRequest(SettlementEventType.PAY_CAPTURED, "ORD-M1", 20L, 10_000L, 0L, 0L, null)).result();
        assertEquals(0L, captured.platformCommissionCents());
        assertBalanced(captured);

        var completed = settlement.planSettlement(customerScope,
                new SettlementRequest(SettlementEventType.ORDER_COMPLETED, "ORD-M1", 20L, 10_000L, 0L, 0L, null)).result();
        assertEquals(500L, completed.platformCommissionCents());
        assertEquals(9_500L, completed.merchantNetCents());
        assertBalanced(completed);

        var refunded = settlement.planSettlement(customerScope,
                new SettlementRequest(SettlementEventType.AFTER_SALE_REFUNDED, "ORD-M1", 20L, 4_000L, 0L, 0L, null)).result();
        assertEquals(200L, refunded.platformCommissionCents());
        assertEquals(3_800L, refunded.merchantNetCents());
        assertBalanced(refunded);
    }

    @Test
    void governanceRequiresAuditAndMerchantFirstAfterSaleReview() {
        var gov = new B2b2cGovernancePolicy();
        var pub = gov.evaluateProductPublish(merchant20Scope,
                new ProductPublishContext(20L, "CAT-9", "PHYSICAL", 5000L)).result();
        assertEquals(PublishDecision.REQUIRE_AUDIT, pub.decision());

        var sameMerchantOp = gov.evaluateMerchantOperation(
                merchant20Scope, 20L, MerchantOperationType.CREATE_PRODUCT).result();
        assertTrue(sameMerchantOp.allowed());
        assertTrue(sameMerchantOp.requiresPlatformReview());

        Throwable crossOp = gov.evaluateMerchantOperation(
                merchant20Scope, 21L, MerchantOperationType.CREATE_PRODUCT).cause();
        assertInstanceOf(MallException.class, crossOp);
        assertEquals(MallErrorCode.MERCHANT_SCOPE_DENIED, ((MallException) crossOp).code());

        var wf = gov.resolveAfterSaleWorkflow(customerScope, 20L, "DEFECT").result();
        assertTrue(wf.merchantFirstReview());
        assertTrue(wf.platformArbitrationAllowed());
    }

    private static void assertBalanced(io.ledgermall.core.spi.SettlementStrategy.SettlementPlan plan) {
        long debit = plan.legs().stream().filter(l -> l.side() == SettlementSide.DEBIT)
                .mapToLong(SettlementLeg::amountCents).sum();
        long credit = plan.legs().stream().filter(l -> l.side() == SettlementSide.CREDIT)
                .mapToLong(SettlementLeg::amountCents).sum();
        assertTrue(debit > 0);
        assertEquals(debit, credit);
    }
}
