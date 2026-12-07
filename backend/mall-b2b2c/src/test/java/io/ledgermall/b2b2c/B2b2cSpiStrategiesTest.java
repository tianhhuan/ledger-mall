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

        // Caliber B ORDER_COMPLETED with platformPromo = 600, payAmount = 9000 -> grossBase = 9600, comm = 480, net = 9120
        var caliberBCompleted = settlement.planSettlement(customerScope,
                new SettlementRequest(SettlementEventType.ORDER_COMPLETED, "ORD-M2", 2L,
                        9_000L, 600L, 400L, null)).result();
        assertEquals(480L, caliberBCompleted.platformCommissionCents());
        assertEquals(9_120L, caliberBCompleted.merchantNetCents());
        assertEquals(4, caliberBCompleted.legs().size());
        assertBalanced(caliberBCompleted);

        // Pre-settlement AFTER_SALE_REFUNDED -> DR PLATFORM_ESCROW_PAYABLE, CR BUYER_BALANCE(88), comm=0
        var preRefund = settlement.planSettlement(customerScope,
                new SettlementRequest(SettlementEventType.AFTER_SALE_REFUNDED, "ORD-M2", 2L,
                        3_000L, 0L, 0L, null, false, "BUYER_BALANCE", 88L, null, "RF-1")).result();
        assertEquals(0L, preRefund.platformCommissionCents());
        assertEquals(2, preRefund.legs().size());
        assertEquals("PLATFORM_ESCROW_PAYABLE", preRefund.legs().get(0).accountRole());
        assertEquals("BUYER_BALANCE", preRefund.legs().get(1).accountRole());
        assertEquals(88L, preRefund.legs().get(1).ledgerOwnerId());
        assertBalanced(preRefund);

        // Post-settlement AFTER_SALE_REFUNDED Caliber B full clawback with overrideCommissionCents
        var postRefund = settlement.planSettlement(customerScope,
                new SettlementRequest(SettlementEventType.AFTER_SALE_REFUNDED, "ORD-M2", 2L,
                        6_002L, 400L, 267L, null, true, "PLATFORM_REFUND_PAYABLE", null, 321L, "RF-2")).result();
        assertEquals(321L, postRefund.platformCommissionCents());
        assertEquals(6_081L, postRefund.merchantNetCents());
        assertEquals(4, postRefund.legs().size());
        assertBalanced(postRefund);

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

    @Test
    void bankAccountCipherEncryptsDecryptsAndMasks() {
        String keyB64 = java.util.Base64.getEncoder().encodeToString(
                "0123456789abcdef0123456789abcdef".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var cipher = new BankAccountCipher(keyB64);
        String plain = "6222021234567890123";
        String encrypted = cipher.encrypt(plain);
        assertFalse(encrypted.contains(plain));
        assertTrue(encrypted.startsWith("v1:"));
        assertEquals(plain, cipher.decrypt(encrypted));
        assertEquals("6222 **** **** 0123", BankAccountCipher.mask(plain));
    }

    @Test
    void mockPayoutGatewaySupportsFailOnceFailAlwaysAndStatelessAttemptCounting() {
        var gw = new MockPayoutGateway();
        assertEquals("MOCK_PAYOUT", gw.channelCode());
        var ok1 = gw.payout(adminScope, new PayoutGateway.PayoutRequest(
                "WD-1", "REQ-1", 2L, 1000L, "CNY", "CMB", "正常商户", "6222020000001234")).result();
        assertTrue(ok1.succeeded());
        assertEquals(PayoutGateway.PayoutStatus.SUCCEEDED, ok1.status());
        assertEquals("GWPAYOUT-REQ-1", ok1.gatewayPayoutNo());

        var failOnce1 = gw.payout(adminScope, new PayoutGateway.PayoutRequest(
                "WD-2", "REQ-2A", 2L, 1000L, "CNY", "CMB", "FAIL_ONCE商户", "6222020000001234",
                "BANK_CARD", 1, null)).result();
        assertFalse(failOnce1.succeeded());
        assertEquals(PayoutGateway.PayoutStatus.FAILED, failOnce1.status());
        var failOnce2 = gw.payout(adminScope, new PayoutGateway.PayoutRequest(
                "WD-2", "REQ-2B", 2L, 1000L, "CNY", "CMB", "FAIL_ONCE商户", "6222020000001234",
                "BANK_CARD", 2, null)).result();
        assertTrue(failOnce2.succeeded());
        assertEquals(PayoutGateway.PayoutStatus.SUCCEEDED, failOnce2.status());
        assertEquals("GWPAYOUT-REQ-2B", failOnce2.gatewayPayoutNo());

        var unknownOnce1 = gw.payout(adminScope, new PayoutGateway.PayoutRequest(
                "WD-4", "REQ-4A", 2L, 1000L, "CNY", "CMB", "UNKNOWN_ONCE商户", "6222020000001234",
                "BANK_CARD", 1, null)).result();
        assertFalse(unknownOnce1.succeeded());
        assertEquals(PayoutGateway.PayoutStatus.UNKNOWN, unknownOnce1.status());

        var failAlways = gw.payout(adminScope, new PayoutGateway.PayoutRequest(
                "WD-3", "REQ-3", 2L, 1000L, "CNY", "CMB", "FAIL_ALWAYS商户", "6222020000001234")).result();
        assertFalse(failAlways.succeeded());
        assertEquals(PayoutGateway.PayoutStatus.FAILED, failAlways.status());
    }

    private static void assertBalanced(io.ledgermall.core.spi.SettlementStrategy.SettlementPlan plan) {
        long debit = plan.legs().stream().filter(l -> l.side() == SettlementSide.DEBIT)
                .mapToLong(SettlementLeg::amountCents).sum();
        long credit = plan.legs().stream().filter(l -> l.side() == SettlementSide.CREDIT)
                .mapToLong(SettlementLeg::amountCents).sum();
        assertTrue(debit > 0);
        assertEquals(debit, credit);
    }

    @Test
    void stackedPromoAllocationSequentiallyAppliesPlatformStoreAndPointsByMerchant() {
        var promo = new B2b2cPromoAllocationStrategy();
        var lines = List.of(
                new PromoTargetLine(1L, 10L, 6_000L, true),
                new PromoTargetLine(2L, 20L, 4_000L, true));
        // Layer 1: platform coupon 1000 -> line1 gets 600 (rem 5400), line2 gets 400 (rem 3600)
        // Layer 2: merchant 10 coupon 500 -> ONLY line1 gets 500 (rem 4900)
        // Layer 3: merchant 20 coupon 300 -> ONLY line2 gets 300 (rem 3300)
        // Layer 4: points 410 -> distributed across remaining 4900 + 3300 = 8200 -> line1 245, line2 165
        var layers = List.of(
                new io.ledgermall.core.spi.PromoAllocationStrategy.StackedPromoLayer(
                        "PLATFORM_COUPON", 101L, "P-1", 0L, 1_000L, FundingParty.SHARED, 6_000),
                new io.ledgermall.core.spi.PromoAllocationStrategy.StackedPromoLayer(
                        "MERCHANT_COUPON", 102L, "M-10", 10L, 500L, FundingParty.MERCHANT, 0),
                new io.ledgermall.core.spi.PromoAllocationStrategy.StackedPromoLayer(
                        "MERCHANT_COUPON", 103L, "M-20", 20L, 300L, FundingParty.MERCHANT, 0),
                new io.ledgermall.core.spi.PromoAllocationStrategy.StackedPromoLayer(
                        "POINTS", 0L, null, 0L, 410L, FundingParty.PLATFORM, 10_000));
        var result = promo.allocateStacked(customerScope,
                new io.ledgermall.core.spi.PromoAllocationStrategy.StackedPromoInput(lines, layers)).result();

        assertEquals(2_210L, result.totalDiscountCents());
        assertEquals(2_210L, result.platformBearCents() + result.merchantBearCents());
        var line1 = result.lineSummaries().get(0);
        var line2 = result.lineSummaries().get(1);
        assertEquals(6_000L - (600L + 500L + 245L), line1.payableAmountCents());
        assertEquals(4_000L - (400L + 300L + 165L), line2.payableAmountCents());
        assertEquals(600L * 6_000 / 10_000 + 245L, line1.platformBearCents());
        assertEquals(500L + (600L - 360L), line1.merchantBearCents());
    }
}
