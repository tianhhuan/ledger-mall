package io.ledgermall.core;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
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
import java.util.List;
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
}
