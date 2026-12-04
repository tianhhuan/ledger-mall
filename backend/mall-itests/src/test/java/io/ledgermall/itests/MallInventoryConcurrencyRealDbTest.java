package io.ledgermall.itests;

import io.adminplatform.persistence.MySqlPools;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2b2c.B2b2cGovernancePolicy;
import io.ledgermall.b2b2c.B2b2cMerchantScopePolicy;
import io.ledgermall.core.command.ConfirmInventoryCommand;
import io.ledgermall.core.command.CreateCategoryCommand;
import io.ledgermall.core.command.CreateSkuSpec;
import io.ledgermall.core.command.CreateSpuCommand;
import io.ledgermall.core.command.ReleaseInventoryCommand;
import io.ledgermall.core.command.ReserveInventoryCommand;
import io.ledgermall.core.command.ReserveInventoryLine;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.Inventory;
import io.ledgermall.core.model.InventoryReservationResult;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.ReservationStatus;
import io.ledgermall.core.service.CategoryService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.ProductService;
import io.vertx.core.Future;
import io.vertx.mysqlclient.MySQLException;
import io.vertx.sqlclient.Pool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

final class MallInventoryConcurrencyRealDbTest {
    @Test
    void highConcurrencyAntiOversellDeadlockFreeIdempotencyAndTxRollbackWithPoolSize2(@TempDir Path tempDir)
            throws Exception {
        TestEnvironment.requireServices();
        Path migrationsModuleDir = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");

        try (var env = new TestEnvironment(tempDir.resolve("inv-concurrency"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", migrationsModuleDir);

            var cfg = env.config(env.port, false, Map.of("MYSQL_POOL_SIZE", "2"));
            assertEquals(2, cfg.database().poolSize());

            Pool pool = MySqlPools.create(env.vertx, cfg.database());
            try {
                var scopePolicy = new B2b2cMerchantScopePolicy();
                var govPolicy = new B2b2cGovernancePolicy();
                var categoryService = CategoryService.create(pool);
                var productService = ProductService.create(pool, scopePolicy, govPolicy);
                var inventoryService = InventoryService.create(pool, scopePolicy);

                MallScope adminScope = MallScope.adminPlatform("default", 1L);
                var cat = await(categoryService.create(adminScope,
                        new CreateCategoryCommand(0L, "CAT_CONC", "并发压测类目", 1)));

                // Setup SKUs:
                // - skuSingle: 10 stock (Case 1 + Case 3)
                // - skuA, skuB: 50 stock each (Case 2)
                // - skuRace: 10 stock (Case 4)
                // - skuTx: 10 stock (Case 5)
                var spu = await(productService.createSpu(adminScope, new CreateSpuCommand(
                        1L, "SPU-CONC-001", cat.id(), "并发测试商品", null, null, ItemType.PHYSICAL,
                        null, null, List.of(
                                new CreateSkuSpec("SKU-SINGLE", "Single10", Map.of("k", "single"),
                                        1000L, 0L, 0L, 0, "DEFAULT", 10L),
                                new CreateSkuSpec("SKU-A", "MultiA50", Map.of("k", "a"),
                                        1000L, 0L, 0L, 0, "DEFAULT", 50L),
                                new CreateSkuSpec("SKU-B", "MultiB50", Map.of("k", "b"),
                                        1000L, 0L, 0L, 0, "DEFAULT", 50L),
                                new CreateSkuSpec("SKU-RACE", "Race10", Map.of("k", "race"),
                                        1000L, 0L, 0L, 0, "DEFAULT", 10L),
                                new CreateSkuSpec("SKU-TX", "Tx10", Map.of("k", "tx"),
                                        1000L, 0L, 0L, 0, "DEFAULT", 10L)))));

                long skuSingle = spu.skus().get(0).sku().id();
                long skuA = spu.skus().get(1).sku().id();
                long skuB = spu.skus().get(2).sku().id();
                long skuRace = spu.skus().get(3).sku().id();
                long skuTx = spu.skus().get(4).sku().id();

                // Case 1: Single SKU anti-oversell (10 stock, 25 concurrent reserve(qty=1))
                long c1Start = System.currentTimeMillis();
                String succeededResNo = runCase1SingleSkuAntiOversell(env, inventoryService, adminScope, skuSingle);
                long c1Elapsed = System.currentTimeMillis() - c1Start;

                // Case 3: 0-stock idempotent replay + conflict interception
                long c3Start = System.currentTimeMillis();
                runCase3ZeroStockIdempotentReplayAndConflict(inventoryService, adminScope, skuSingle, succeededResNo);
                long c3Elapsed = System.currentTimeMillis() - c3Start;

                // Case 2: Multi-SKU reverse-order deadlock prevention (20 concurrent [skuA,skuB] vs [skuB,skuA])
                long c2Start = System.currentTimeMillis();
                runCase2MultiSkuDeadlockPrevention(inventoryService, adminScope, skuA, skuB);
                long c2Elapsed = System.currentTimeMillis() - c2Start;

                // Case 4: confirm vs release concurrent race
                long c4Start = System.currentTimeMillis();
                runCase4ConfirmVsReleaseRace(inventoryService, adminScope, skuRace);
                long c4Elapsed = System.currentTimeMillis() - c4Start;

                // Case 5: withConnection transaction pass-through rollback atomicity
                long c5Start = System.currentTimeMillis();
                runCase5WithConnectionRollbackAtomicity(env, pool, inventoryService, adminScope, skuTx);
                long c5Elapsed = System.currentTimeMillis() - c5Start;

                System.out.printf("CONCURRENCY_METRICS pool=2 c1=%dms c2=%dms c3=%dms c4=%dms c5=%dms%n",
                        c1Elapsed, c2Elapsed, c3Elapsed, c4Elapsed, c5Elapsed);
            } finally {
                pool.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        }
    }

    private String runCase1SingleSkuAntiOversell(TestEnvironment env, InventoryService inventoryService,
                                                 MallScope scope, long skuSingle) throws Exception {
        int totalTasks = 25;
        var startGate = new CountDownLatch(1);
        var successes = new AtomicInteger();
        var insufficient = new AtomicInteger();
        var deadlocks = new AtomicInteger();
        var unexpected = new ArrayList<Throwable>();
        var firstSuccessResNo = new AtomicReference<String>();

        try (var exec = Executors.newFixedThreadPool(totalTasks)) {
            var futures = new ArrayList<CompletableFuture<Void>>(totalTasks);
            for (int i = 0; i < totalTasks; i++) {
                final int idx = i;
                final String resNo = "RES-C1-" + idx;
                futures.add(CompletableFuture.runAsync(() -> {
                    try {
                        startGate.await();
                        InventoryReservationResult res = inventoryService.reserve(scope,
                                new ReserveInventoryCommand(resNo, "ORDER", "ORD-C1-" + idx, null,
                                        List.of(new ReserveInventoryLine(skuSingle, 1L))))
                                .toCompletionStage().toCompletableFuture().get(25, TimeUnit.SECONDS);
                        assertEquals(ReservationStatus.RESERVED, res.status());
                        assertFalse(res.idempotentReplay());
                        firstSuccessResNo.compareAndSet(null, resNo);
                        successes.incrementAndGet();
                    } catch (Throwable ex) {
                        Throwable root = unwrap(ex);
                        if (isDeadlock(root)) {
                            deadlocks.incrementAndGet();
                        } else if (root instanceof MallException me && me.code() == MallErrorCode.INSUFFICIENT_STOCK) {
                            insufficient.incrementAndGet();
                        } else {
                            synchronized (unexpected) {
                                unexpected.add(root);
                            }
                        }
                    }
                }, exec));
            }
            startGate.countDown();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
        }

        assertTrue(unexpected.isEmpty(), "Unexpected failures in Case 1: " + unexpected);
        assertEquals(0, deadlocks.get(), "Deadlocks observed in Case 1");
        assertEquals(10, successes.get(), "Expected exactly 10 successful reservations");
        assertEquals(15, insufficient.get(), "Expected exactly 15 INSUFFICIENT_STOCK rejections");

        Inventory inv = await(inventoryService.getBySkuId(scope, skuSingle));
        assertEquals(0L, inv.availableQty());
        assertEquals(10L, inv.reservedQty());
        assertEquals(0L, inv.soldQty());
        assertEquals("10", env.sqlString(
                "SELECT COUNT(*) FROM mall_inventory_reservation WHERE sku_id = " + skuSingle + " AND status = 'RESERVED'"));
        assertNotNull(firstSuccessResNo.get());
        return firstSuccessResNo.get();
    }

    private void runCase3ZeroStockIdempotentReplayAndConflict(InventoryService inventoryService, MallScope scope,
                                                              long skuSingle, String succeededResNo) throws Exception {
        // Replay at 0 available stock with identical SKU & qty -> idempotentReplay = true
        InventoryReservationResult replay = await(inventoryService.reserve(scope,
                new ReserveInventoryCommand(succeededResNo, "ORDER", "ORD-REPLAY", null,
                        List.of(new ReserveInventoryLine(skuSingle, 1L)))));
        assertTrue(replay.idempotentReplay());
        assertEquals(ReservationStatus.RESERVED, replay.status());
        assertEquals(1, replay.reservations().size());
        assertEquals(1L, replay.reservations().getFirst().qty());

        Inventory afterReplay = await(inventoryService.getBySkuId(scope, skuSingle));
        assertEquals(0L, afterReplay.availableQty());
        assertEquals(10L, afterReplay.reservedQty());

        // Replay with same reservationNo + different qty -> INVENTORY_RESERVATION_CONFLICT
        Throwable conflict = assertThrows(Exception.class, () -> await(inventoryService.reserve(scope,
                new ReserveInventoryCommand(succeededResNo, "ORDER", "ORD-REPLAY", null,
                        List.of(new ReserveInventoryLine(skuSingle, 2L))))));
        Throwable root = unwrap(conflict);
        assertInstanceOf(MallException.class, root);
        assertEquals(MallErrorCode.INVENTORY_RESERVATION_CONFLICT, ((MallException) root).code());
    }

    private void runCase2MultiSkuDeadlockPrevention(InventoryService inventoryService, MallScope scope,
                                                    long skuA, long skuB) throws Exception {
        int totalTasks = 20;
        var startGate = new CountDownLatch(1);
        var successes = new AtomicInteger();
        var deadlocks = new AtomicInteger();
        var unexpected = new ArrayList<Throwable>();

        try (var exec = Executors.newFixedThreadPool(totalTasks)) {
            var futures = new ArrayList<CompletableFuture<Void>>(totalTasks);
            for (int i = 0; i < totalTasks; i++) {
                final int idx = i;
                final List<ReserveInventoryLine> lines = (idx % 2 == 0)
                        ? List.of(new ReserveInventoryLine(skuA, 1L), new ReserveInventoryLine(skuB, 1L))
                        : List.of(new ReserveInventoryLine(skuB, 1L), new ReserveInventoryLine(skuA, 1L));
                futures.add(CompletableFuture.runAsync(() -> {
                    try {
                        startGate.await();
                        InventoryReservationResult res = inventoryService.reserve(scope,
                                new ReserveInventoryCommand("RES-C2-" + idx, "ORDER", "ORD-C2-" + idx, null, lines))
                                .toCompletionStage().toCompletableFuture().get(25, TimeUnit.SECONDS);
                        assertEquals(ReservationStatus.RESERVED, res.status());
                        assertEquals(2, res.reservations().size());
                        successes.incrementAndGet();
                    } catch (Throwable ex) {
                        Throwable root = unwrap(ex);
                        if (isDeadlock(root)) {
                            deadlocks.incrementAndGet();
                        } else {
                            synchronized (unexpected) {
                                unexpected.add(root);
                            }
                        }
                    }
                }, exec));
            }
            startGate.countDown();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
        }

        assertTrue(unexpected.isEmpty(), "Unexpected failures in Case 2: " + unexpected);
        assertEquals(0, deadlocks.get(), "MySQL 1213 deadlock detected in Case 2");
        assertEquals(20, successes.get(), "Expected all 20 interleaved reservations to succeed");

        Inventory invA = await(inventoryService.getBySkuId(scope, skuA));
        Inventory invB = await(inventoryService.getBySkuId(scope, skuB));
        assertEquals(30L, invA.availableQty());
        assertEquals(20L, invA.reservedQty());
        assertEquals(30L, invB.availableQty());
        assertEquals(20L, invB.reservedQty());
    }

    private void runCase4ConfirmVsReleaseRace(InventoryService inventoryService, MallScope scope, long skuRace)
            throws Exception {
        String resNo = "RES-C4-RACE";
        await(inventoryService.reserve(scope, new ReserveInventoryCommand(
                resNo, "ORDER", "ORD-C4", null, List.of(new ReserveInventoryLine(skuRace, 4L)))));

        var startGate = new CountDownLatch(1);
        var confirmResult = new AtomicReference<InventoryReservationResult>();
        var confirmErr = new AtomicReference<Throwable>();
        var releaseResult = new AtomicReference<InventoryReservationResult>();
        var releaseErr = new AtomicReference<Throwable>();

        try (var exec = Executors.newFixedThreadPool(2)) {
            var f1 = CompletableFuture.runAsync(() -> {
                try {
                    startGate.await();
                    confirmResult.set(inventoryService.confirm(scope, new ConfirmInventoryCommand(resNo, "ORD-C4"))
                            .toCompletionStage().toCompletableFuture().get(20, TimeUnit.SECONDS));
                } catch (Throwable ex) {
                    confirmErr.set(unwrap(ex));
                }
            }, exec);
            var f2 = CompletableFuture.runAsync(() -> {
                try {
                    startGate.await();
                    releaseResult.set(inventoryService.release(scope,
                                    new ReleaseInventoryCommand(resNo, "ORD-C4", "concurrent cancel"))
                            .toCompletionStage().toCompletableFuture().get(20, TimeUnit.SECONDS));
                } catch (Throwable ex) {
                    releaseErr.set(unwrap(ex));
                }
            }, exec);
            startGate.countDown();
            CompletableFuture.allOf(f1, f2).get(25, TimeUnit.SECONDS);
        }

        boolean confirmWon = confirmResult.get() != null && releaseErr.get() != null;
        boolean releaseWon = releaseResult.get() != null && confirmErr.get() != null;
        assertTrue(confirmWon ^ releaseWon, "Exactly one of confirm/release must win");

        Throwable loserErr = confirmWon ? releaseErr.get() : confirmErr.get();
        assertInstanceOf(MallException.class, loserErr);
        assertEquals(MallErrorCode.RESERVATION_STATE_CONFLICT, ((MallException) loserErr).code());

        Inventory inv = await(inventoryService.getBySkuId(scope, skuRace));
        assertEquals(0L, inv.reservedQty());
        if (confirmWon) {
            assertEquals(6L, inv.availableQty());
            assertEquals(4L, inv.soldQty());
            InventoryReservationResult replay = await(inventoryService.confirm(
                    scope, new ConfirmInventoryCommand(resNo, "ORD-C4")));
            assertTrue(replay.idempotentReplay());
            assertEquals(ReservationStatus.CONFIRMED, replay.status());
        } else {
            assertEquals(10L, inv.availableQty());
            assertEquals(0L, inv.soldQty());
            InventoryReservationResult replay = await(inventoryService.release(
                    scope, new ReleaseInventoryCommand(resNo, "ORD-C4", "concurrent cancel")));
            assertTrue(replay.idempotentReplay());
            assertEquals(ReservationStatus.RELEASED, replay.status());
        }

        Inventory afterReplay = await(inventoryService.getBySkuId(scope, skuRace));
        assertEquals(inv.availableQty(), afterReplay.availableQty());
        assertEquals(inv.reservedQty(), afterReplay.reservedQty());
        assertEquals(inv.soldQty(), afterReplay.soldQty());
    }

    private void runCase5WithConnectionRollbackAtomicity(TestEnvironment env, Pool pool,
                                                        InventoryService inventoryService,
                                                        MallScope scope, long skuTx) throws Exception {
        String resNo = "RES-C5-ROLLBACK";
        Throwable txFailure = assertThrows(Exception.class, () -> await(pool.withTransaction(conn ->
                inventoryService.reserveWithConnection(conn, scope, new ReserveInventoryCommand(
                        resNo, "ORDER", "ORD-C5", null, List.of(new ReserveInventoryLine(skuTx, 3L))))
                        .compose(res -> {
                            assertEquals(ReservationStatus.RESERVED, res.status());
                            return Future.<Void>failedFuture(new IllegalStateException("simulated order rollback"));
                        }))));
        assertTrue(unwrap(txFailure).getMessage().contains("simulated order rollback"));

        Inventory inv = await(inventoryService.getBySkuId(scope, skuTx));
        assertEquals(10L, inv.availableQty());
        assertEquals(0L, inv.reservedQty());
        assertEquals(0L, inv.soldQty());
        assertEquals("0", env.sqlString(
                "SELECT COUNT(*) FROM mall_inventory_reservation WHERE reservation_no = '" + resNo + "'"));
        assertEquals("0", env.sqlString(
                "SELECT COUNT(*) FROM mall_inventory_log WHERE sku_id = " + skuTx + " AND change_type = 'RESERVE'"));
    }

    private static Throwable unwrap(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && !(cur instanceof MallException) && !(cur instanceof MySQLException)) {
            cur = cur.getCause();
        }
        return cur;
    }

    private static boolean isDeadlock(Throwable t) {
        Throwable cur = t;
        while (cur != null) {
            if (cur instanceof MySQLException sql && sql.getErrorCode() == 1213) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }
}
