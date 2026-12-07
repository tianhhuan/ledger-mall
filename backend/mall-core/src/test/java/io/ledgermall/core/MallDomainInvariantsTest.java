package io.ledgermall.core;

import io.ledgermall.core.command.AdjustInventoryCommand;
import io.ledgermall.core.command.CreateSkuSpec;
import io.ledgermall.core.command.ReserveInventoryCommand;
import io.ledgermall.core.command.ReserveInventoryLine;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.internal.DefaultCategoryService;
import io.ledgermall.core.model.AuditStatus;
import io.ledgermall.core.model.Category;
import io.ledgermall.core.model.CategoryStatus;
import io.ledgermall.core.model.CategoryTreeNode;
import io.ledgermall.core.model.Inventory;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.SaleStatus;
import io.ledgermall.core.model.ShippingChargeType;
import io.ledgermall.core.model.ShippingTemplate;
import io.ledgermall.core.model.ShippingTemplateDetail;
import io.ledgermall.core.model.ShippingTemplateRule;
import io.ledgermall.core.model.ShippingTemplateStatus;
import io.ledgermall.core.model.Sku;
import io.ledgermall.core.model.SkuStatus;
import io.ledgermall.core.model.SpecHash;
import io.ledgermall.core.model.Spu;
import io.ledgermall.core.service.AfterSaleRefundCalculator;
import io.ledgermall.core.service.ShippingFeeCalculator;
import io.ledgermall.core.service.ShippingFeeCalculator.ShippingLine;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.PromoAllocationStrategy.AllocatedLineDiscount;
import io.ledgermall.core.spi.PromoAllocationStrategy.PromoAllocationResult;
import io.ledgermall.core.spi.PromoAllocationStrategy.PromoTargetLine;
import io.ledgermall.core.spi.ProportionalPromoAllocator;
import io.ledgermall.core.spi.SettlementStrategy.SettlementEventType;
import io.ledgermall.core.spi.SettlementStrategy.SettlementLeg;
import io.ledgermall.core.spi.SettlementStrategy.SettlementPlan;
import io.ledgermall.core.spi.SettlementStrategy.SettlementSide;
import io.vertx.core.Future;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class MallDomainInvariantsTest {
    @Test
    void validatesMallScopeInvariants() {
        MallScope scope = MallScope.customer("default", MallChannel.WEAPP, 100L);
        assertEquals("default", scope.tenantId());
        assertEquals(MallChannel.WEAPP, scope.channel());
        assertEquals(100L, scope.operatorId());
        assertNull(scope.merchantId());

        assertThrows(MallException.class, () -> new MallScope(" ", null, MallChannel.H5, null));
        assertThrows(MallException.class, () -> new MallScope("default", 0L, MallChannel.H5, null));
        assertThrows(MallException.class, () -> new MallScope("default", 1L, null, null));
        assertThrows(MallException.class, () -> new MallScope("default", 1L, MallChannel.H5, 0L));
    }

    @Test
    void enforcesPromoAllocationConservation() {
        var validLine = new AllocatedLineDiscount(1L, 10L, 100L, 60L, 40L);
        var validResult = new PromoAllocationResult(100L, 60L, 40L, List.of(validLine));
        assertEquals(100L, validResult.totalDiscountCents());

        MallException lineMismatch = assertThrows(MallException.class,
                () -> new AllocatedLineDiscount(1L, 10L, 100L, 60L, 30L));
        assertEquals(MallErrorCode.PROMO_ALLOCATION_MISMATCH, lineMismatch.code());

        MallException totalMismatch = assertThrows(MallException.class,
                () -> new PromoAllocationResult(100L, 70L, 30L, List.of(validLine)));
        assertEquals(MallErrorCode.PROMO_ALLOCATION_MISMATCH, totalMismatch.code());
    }

    @Test
    void enforcesSettlementDoubleEntryBalance() {
        var debit = new SettlementLeg("ESCROW", 2L, SettlementSide.DEBIT, 500L, "debit");
        var credit = new SettlementLeg("MERCHANT_PAYABLE", 2L, SettlementSide.CREDIT, 500L, "credit");
        var plan = new SettlementPlan(SettlementEventType.ORDER_COMPLETED, "ORD-1", 2L, 0L, 500L,
                List.of(debit, credit));
        assertEquals(2, plan.legs().size());

        MallException unbalanced = assertThrows(MallException.class, () -> new SettlementPlan(
                SettlementEventType.ORDER_COMPLETED, "ORD-1", 2L, 0L, 500L,
                List.of(debit, new SettlementLeg("MERCHANT_PAYABLE", 2L, SettlementSide.CREDIT, 499L, "short"))));
        assertEquals(MallErrorCode.UNBALANCED_SETTLEMENT, unbalanced.code());
    }

    @Test
    void proportionalAllocatorHandlesRemaindersAndCapsAtLineSubtotal() {
        var lines = List.of(
                new PromoTargetLine(1L, 1L, 100L, true),
                new PromoTargetLine(2L, 1L, 100L, true),
                new PromoTargetLine(3L, 2L, 100L, true),
                new PromoTargetLine(4L, 2L, 50L, false));
        long[] alloc = ProportionalPromoAllocator.allocateBySubtotal(100L, lines);
        assertArrayEquals(new long[]{33L, 33L, 34L, 0L}, alloc);

        long[] zero = ProportionalPromoAllocator.allocateBySubtotal(0L, lines);
        assertArrayEquals(new long[]{0L, 0L, 0L, 0L}, zero);

        assertThrows(MallException.class, () -> ProportionalPromoAllocator.allocateBySubtotal(301L, lines));
    }

    @Test
    void sqlMerchantGuardBuildsSafeFilterAndEnforcesWriteScope() {
        var policy = new MerchantScopePolicy() {
            @Override
            public Future<ResolvedMerchantScope> resolveScope(MallScope scope) {
                if (scope.isAdminPlatform() && scope.merchantId() == null) {
                    return Future.succeededFuture(new ResolvedMerchantScope(scope.tenantId(), null, true));
                }
                return Future.succeededFuture(new ResolvedMerchantScope(scope.tenantId(),
                        scope.merchantId() == null ? 1L : scope.merchantId(), false));
            }

            @Override
            public Future<Void> assertWriteAllowed(MallScope scope, long targetMerchantId) {
                if (!scope.isAdminPlatform() && scope.merchantId() != null && scope.merchantId() != targetMerchantId) {
                    return Future.failedFuture(new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED, "denied"));
                }
                return Future.succeededFuture();
            }

            @Override
            public long defaultSelfOperatedMerchantId() {
                return 1L;
            }
        };

        var guard = new SqlMerchantGuard(policy);
        var globalClause = guard.merchantFilter(MallScope.adminPlatform("default", 1L), "o.merchant_id").result();
        assertEquals("", globalClause.sqlFragment());
        assertTrue(globalClause.params().isEmpty());

        var merchantClause = guard.merchantFilter(
                MallScope.merchant("default", 42L, MallChannel.MERCHANT_PORTAL, 9L), "o.merchant_id").result();
        assertEquals(" AND o.merchant_id = ?", merchantClause.sqlFragment());
        assertEquals(List.of(42L), merchantClause.params());

        assertThrows(MallException.class,
                () -> guard.merchantFilter(MallScope.defaultCustomer(), "merchant_id; DROP TABLE mall_member"));

        assertEquals(42L, guard.resolveWriteMerchantId(
                MallScope.merchant("default", 42L, MallChannel.MERCHANT_PORTAL, 9L), null).result());
        assertTrue(guard.assertWriteAllowed(
                MallScope.merchant("default", 42L, MallChannel.MERCHANT_PORTAL, 9L), 99L).failed());
    }

    @Test
    void specHashProducesCanonicalIdenticalSha256RegardlessOfKeyOrder() {
        var left = new LinkedHashMap<String, Object>();
        left.put("color", "red");
        left.put("size", "M");
        left.put("nested", new LinkedHashMap<>(Map.of("b", 2, "a", 1)));

        var right = new LinkedHashMap<String, Object>();
        right.put("nested", new LinkedHashMap<>(Map.of("a", 1, "b", 2)));
        right.put("size", "M");
        right.put("color", "red");

        String leftHash = SpecHash.sha256Hex(left);
        String rightHash = SpecHash.sha256Hex(right);
        assertEquals(64, leftHash.length());
        assertEquals(leftHash, rightHash);
        assertTrue(leftHash.matches("^[0-9a-f]{64}$"));

        var diffValue = Map.<String, Object>of("color", "blue", "size", "M", "nested", Map.of("a", 1, "b", 2));
        assertNotEquals(leftHash, SpecHash.sha256Hex(diffValue));
    }

    @Test
    void enforcesCategoryDepthAndActiveTreeHidesDisabledParentSubtree() {
        Instant now = Instant.now();
        assertThrows(MallException.class, () -> new Category(
                1L, "default", 0L, "C0", "Zero", 0, "/1/", 0, CategoryStatus.ACTIVE, 1L, now, now));
        assertThrows(MallException.class, () -> new Category(
                1L, "default", 3L, "C4", "TooDeep", 4, "/1/2/3/4/", 0, CategoryStatus.ACTIVE, 1L, now, now));

        var rootActive = new Category(1L, "default", 0L, "ELEC", "电子产品", 1, "/1/", 1, CategoryStatus.ACTIVE, 1L, now, now);
        var childActive = new Category(2L, "default", 1L, "PHONE", "手机", 2, "/1/2/", 1, CategoryStatus.ACTIVE, 1L, now, now);
        var rootDisabled = new Category(3L, "default", 0L, "HIDDEN", "停用父级", 1, "/3/", 2, CategoryStatus.DISABLED, 1L, now, now);
        var orphanChild = new Category(4L, "default", 3L, "ORPHAN", "孤儿子类目", 2, "/3/4/", 1, CategoryStatus.ACTIVE, 1L, now, now);

        List<CategoryTreeNode> tree = DefaultCategoryService.buildActiveTree(
                List.of(rootActive, childActive, rootDisabled, orphanChild));
        assertEquals(1, tree.size());
        assertEquals(1L, tree.getFirst().category().id());
        assertEquals(1, tree.getFirst().children().size());
        assertEquals(2L, tree.getFirst().children().getFirst().category().id());
    }

    @Test
    void enforcesProductPriceAndInventoryNonNegativeInvariants() {
        Instant now = Instant.now();
        assertThrows(MallException.class, () -> new CreateSkuSpec(
                "SKU-1", "Red M", Map.of("color", "red"), -1L, 0L, 0L, 0, "DEFAULT", 0L));
        assertThrows(MallException.class, () -> new CreateSkuSpec(
                "SKU-1", "Red M", Map.of("color", "red"), 100L, 0L, 0L, 0, "DEFAULT", -1L));

        assertThrows(MallException.class, () -> new Spu(
                1L, "default", 1L, "SPU-1", 1L, "Title", null, null,
                ItemType.PHYSICAL, SaleStatus.DRAFT, AuditStatus.NOT_SUBMITTED,
                null, null, null, 200L, 100L, null, null, 1L, now, now));

        assertThrows(MallException.class, () -> new Sku(
                1L, "default", 1L, 1L, "SKU-1", "Red", Map.of("c", "r"), "0".repeat(64),
                100L, -1L, 0L, 0, "DEFAULT", SkuStatus.ACTIVE, 1L, now, now));

        assertThrows(MallException.class, () -> new Inventory(
                1L, "default", 1L, "DEFAULT", -1L, 0L, 0L, 1L, now));
        assertThrows(MallException.class, () -> new AdjustInventoryCommand(
                1L, 0L, "idem-1", null, null));
    }

    @Test
    void reserveCommandDeduplicatesSkuIdsAndSortsAscending() {
        assertThrows(MallException.class, () -> new ReserveInventoryCommand(
                "RES-1", "ORDER", "ORD-1", null, List.of()));
        assertThrows(MallException.class, () -> new ReserveInventoryLine(10L, 0L));
        assertThrows(MallException.class, () -> new ReserveInventoryCommand(
                "RES-1", "ORDER", "ORD-1", null, List.of(
                        new ReserveInventoryLine(10L, 1L),
                        new ReserveInventoryLine(10L, 2L))));

        var cmd = new ReserveInventoryCommand("RES-2", "ORDER", "ORD-2", null, List.of(
                new ReserveInventoryLine(30L, 2L),
                new ReserveInventoryLine(10L, 5L),
                new ReserveInventoryLine(20L, 1L)));
        List<ReserveInventoryLine> sorted = cmd.sortedLines();
        assertEquals(List.of(10L, 20L, 30L), sorted.stream().map(ReserveInventoryLine::skuId).toList());
    }

    @Test
    void shippingFeeCalculatorCoversAllChargeTypesRegionsFreeThresholdAndVirtualItems() {
        Instant now = Instant.now();
        var byQtyTpl = new ShippingTemplateDetail(
                new ShippingTemplate(1L, "default", 1L, "T-QTY", "按件模板",
                        ShippingChargeType.BY_QTY, 15_000L, ShippingTemplateStatus.ACTIVE, 1L, now, now),
                List.of(
                        new ShippingTemplateRule(1L, "default", 1L, "DEFAULT", 1L, 800L, 1L, 300L, now, now),
                        new ShippingTemplateRule(2L, "default", 1L, "CN-31", 1L, 500L, 1L, 200L, now, now)));
        var byWeightTpl = new ShippingTemplateDetail(
                new ShippingTemplate(2L, "default", 1L, "T-WT", "按重模板",
                        ShippingChargeType.BY_WEIGHT, 0L, ShippingTemplateStatus.ACTIVE, 1L, now, now),
                List.of(new ShippingTemplateRule(3L, "default", 2L, "DEFAULT", 1000L, 1200L, 500L, 400L, now, now)));
        var flatTpl = new ShippingTemplateDetail(
                new ShippingTemplate(3L, "default", 1L, "T-FLAT", "固定模板",
                        ShippingChargeType.FLAT, 0L, ShippingTemplateStatus.ACTIVE, 1L, now, now),
                List.of(new ShippingTemplateRule(4L, "default", 3L, "DEFAULT", 1L, 600L, 1L, 0L, now, now)));
        var freeTpl = new ShippingTemplateDetail(
                new ShippingTemplate(4L, "default", 1L, "T-FREE", "包邮模板",
                        ShippingChargeType.FREE, 0L, ShippingTemplateStatus.ACTIVE, 1L, now, now),
                List.of(new ShippingTemplateRule(5L, "default", 4L, "DEFAULT", 1L, 999L, 1L, 999L, now, now)));
        var tpls = Map.of(1L, byQtyTpl, 2L, byWeightTpl, 3L, flatTpl, 4L, freeTpl);

        // Regional match CN-31: 2 qty -> 500 + 200 = 700
        assertEquals(700L, ShippingFeeCalculator.calculate(
                List.of(new ShippingLine(ItemType.PHYSICAL, 1L, 10_000L, 2, 100)), tpls, "CN-31"));
        // Region fallback DEFAULT: 2 qty -> 800 + 300 = 1100
        assertEquals(1100L, ShippingFeeCalculator.calculate(
                List.of(new ShippingLine(ItemType.PHYSICAL, 1L, 10_000L, 2, 100)), tpls, "CN-44"));
        // Free threshold hit (15000 >= 15000) -> 0
        assertEquals(0L, ShippingFeeCalculator.calculate(
                List.of(new ShippingLine(ItemType.PHYSICAL, 1L, 15_000L, 3, 100)), tpls, "CN-31"));
        // Weight ceiling rounding: 2 * 600g = 1200g -> excess 200g -> ceil(200/500)=1 -> 1200 + 400 = 1600
        assertEquals(1600L, ShippingFeeCalculator.calculate(
                List.of(new ShippingLine(ItemType.PHYSICAL, 2L, 5_000L, 2, 600)), tpls, "DEFAULT"));
        // FLAT -> 600
        assertEquals(600L, ShippingFeeCalculator.calculate(
                List.of(new ShippingLine(ItemType.PHYSICAL, 3L, 2_000L, 5, 100)), tpls, "DEFAULT"));
        // FREE -> 0
        assertEquals(0L, ShippingFeeCalculator.calculate(
                List.of(new ShippingLine(ItemType.PHYSICAL, 4L, 2_000L, 2, 100)), tpls, "DEFAULT"));
        // VIRTUAL and null template -> 0
        assertEquals(0L, ShippingFeeCalculator.calculate(
                List.of(
                        new ShippingLine(ItemType.VIRTUAL, 1L, 10_000L, 2, 0),
                        new ShippingLine(ItemType.PHYSICAL, null, 10_000L, 2, 100)),
                tpls, "DEFAULT"));
    }

    @Test
    void partialRefundLineAllocatorEliminatesTailRoundingLoss() {
        // Case 1: 1000 cents over 3 items refunded in 2 chunks (1 + 2) -> 333 + 667 = 1000
        var chunk1 = AfterSaleRefundCalculator.allocateLine(
                1000L, 300L, 100L, 3, 0, 1, 0L, 0L, 0L);
        assertEquals(333L, chunk1.refundBuyerCents());
        assertEquals(100L, chunk1.refundPlatformPromoCents());
        assertEquals(33L, chunk1.refundMerchantPromoCents());

        var chunk2 = AfterSaleRefundCalculator.allocateLine(
                1000L, 300L, 100L, 3, 1, 2,
                chunk1.refundBuyerCents(), chunk1.refundPlatformPromoCents(), chunk1.refundMerchantPromoCents());
        assertEquals(667L, chunk2.refundBuyerCents());
        assertEquals(200L, chunk2.refundPlatformPromoCents());
        assertEquals(67L, chunk2.refundMerchantPromoCents());
        assertEquals(1000L, chunk1.refundBuyerCents() + chunk2.refundBuyerCents());
        assertEquals(300L, chunk1.refundPlatformPromoCents() + chunk2.refundPlatformPromoCents());
        assertEquals(100L, chunk1.refundMerchantPromoCents() + chunk2.refundMerchantPromoCents());

        // Case 2: Scenario 6 numbers: 9002 buyer, 600 plat, 400 mch over 3 items (1 + 2)
        var s6First = AfterSaleRefundCalculator.allocateLine(
                9002L, 600L, 400L, 3, 0, 1, 0L, 0L, 0L);
        assertEquals(3000L, s6First.refundBuyerCents());
        assertEquals(200L, s6First.refundPlatformPromoCents());
        assertEquals(133L, s6First.refundMerchantPromoCents());

        var s6Second = AfterSaleRefundCalculator.allocateLine(
                9002L, 600L, 400L, 3, 1, 2,
                s6First.refundBuyerCents(), s6First.refundPlatformPromoCents(), s6First.refundMerchantPromoCents());
        assertEquals(6002L, s6Second.refundBuyerCents());
        assertEquals(400L, s6Second.refundPlatformPromoCents());
        assertEquals(267L, s6Second.refundMerchantPromoCents());
    }

    @Test
    void tenantIdValidationAndResolutionEnforceFormatAndPrecedence() {
        assertEquals("tenant-a_01", MallScope.validateTenantId("  tenant-a_01 "));
        assertThrows(MallException.class, () -> MallScope.validateTenantId("  "));
        assertThrows(MallException.class, () -> MallScope.validateTenantId("bad/tenant"));

        assertEquals("t-explicit", MallScope.resolveTenantId("t-explicit", "t-header", 99L));
        assertEquals("t-header", MallScope.resolveTenantId(null, "t-header", 99L));
        assertEquals("42", MallScope.resolveTenantId(null, null, 42L));
        assertEquals(MallScope.DEFAULT_TENANT, MallScope.resolveTenantId(null, null, 1L));
        assertEquals(MallScope.DEFAULT_TENANT, MallScope.resolveTenantId(null, null, 0L));
    }
}
