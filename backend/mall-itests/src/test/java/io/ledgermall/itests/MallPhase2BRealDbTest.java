package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.MySqlPools;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledger.core.LedgerFacade;
import io.ledger.core.model.ReconcileReport;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.extension.LedgerGateMallLedgerPort;
import io.ledgermall.extension.MallExtension;
import io.ledgermall.extension.MockPaymentGateway;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Request;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 (MYSQL_POOL_SIZE=2) integration suite verifying Phase 2B:
 * 1. Path A: Outbox auto-confirm, after-sale blocking &amp; renewal, B2C tier &amp; points closed loop,
 *    4-way concurrent coupon redemption anti-overdraw, non-blocking clawback, and ops reconcile patrol + Redis lock;
 * 2. Path B: 3-tier dynamic category commission on mixed-category orders, Outbox auto-confirm,
 *    zero-tail partial/full refund clawback, and batch auto-settlement job runs + Redis lock.
 */
final class MallPhase2BRealDbTest {
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);
    private static final String PAYMENT_SECRET = "it-mall-payment-hmac-secret-32-bytes";
    private static final String CRYPTO_KEY = Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
    private static final Contract CONTRACT_A = Contract.load(List.of(
            "META-INF/contracts/mall-core.json",
            "META-INF/contracts/mall-b2c.json"));
    private static final Map<String, Contract.Operation> OPS_A = CONTRACT_A.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));

    private static final Contract CONTRACT_B = Contract.load(List.of(
            "META-INF/contracts/mall-core.json",
            "META-INF/contracts/mall-b2b2c.json"));
    private static final Map<String, Contract.Operation> OPS_B = CONTRACT_B.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Test
    void test1PathAAutoConfirmAfterSaleBlockingLoyaltyAndOpsReconcile(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");

        try (var env = new TestEnvironment(tempDir.resolve("phase2b-path-a"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2c", b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            var cfg = env.config(env.port, false, Map.of(
                    "MYSQL_POOL_SIZE", "2",
                    "APP_LEDGER_EXTENSION_ENABLED", "true",
                    "OUTBOX_POLL_INTERVAL_MS", "150",
                    "APP_MODULE_MALL_AUTO_CONFIRM_SECONDS", "2",
                    "APP_MODULE_MALL_OPS_RECONCILE_ENABLED", "true",
                    "APP_MODULE_MALL_OPS_RECONCILE_INTERVAL_SECONDS", "3600",
                    "APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET,
                    "APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_BCRYPT_COST", "4"));
            assertEquals(2, cfg.database().poolSize());
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String catId = createCategory(env, adminToken, "CAT_P2B_A", "自营数码");

            // Create self-operated SPU with 2 SKUs: 12000 cents (order 1) and 5000 cents (order 2)
            JsonObject spuResp = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/spus",
                    adminToken, new JsonObject()
                            .put("spuCode", "SPU-P2B-A1")
                            .put("categoryId", catId)
                            .put("title", "Phase2B自营好物")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray()
                                    .add(new JsonObject().put("skuCode", "SKU-P2B-120").put("skuName", "高配版")
                                            .put("spec", new JsonObject().put("tier", "pro"))
                                            .put("salePriceCents", 12_000L).put("initialStock", 20))
                                    .add(new JsonObject().put("skuCode", "SKU-P2B-50").put("skuName", "标准版")
                                            .put("spec", new JsonObject().put("tier", "std"))
                                            .put("salePriceCents", 5_000L).put("initialStock", 20)))))
                    .body());
            String spuId = spuResp.getJsonObject("spu").getString("id");
            JsonArray skus = spuResp.getJsonArray("skus");
            String sku120Id = skus.getJsonObject(0).getString("id");
            String sku50Id = skus.getJsonObject(1).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish", adminToken, null));

            String memberToken = registerAndLoginMember(env, "13500135001", "Phase2B自营买家");
            JsonObject meView = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/members/me", memberToken, null)).body());
            String memberId = meView.getString("id");

            // Order 1: 12000 cents -> pay -> ship -> wait for Outbox auto-confirm (2s)
            JsonObject placed1 = placeAndPayOrder(env, memberToken, "p2b-ord-1", sku120Id, 1);
            JsonObject orderDetail1 = placed1.getJsonArray("orders").getJsonObject(0);
            String orderNo1 = orderDetail1.getJsonObject("order").getString("orderNo");
            String orderItem1Id = orderDetail1.getJsonArray("items").getJsonObject(0).getString("id");

            assertStatus(201, send(env, "POST", "/api/v1/mall/admin/orders/" + orderNo1 + "/shipments", adminToken,
                    new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰")
                            .put("trackingNo", "SF-P2B-001")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", orderItem1Id).put("quantity", 1)))));

            awaitOrderStatus(env, memberToken, orderNo1, "COMPLETED", 12_000L);

            // Verify automatic points earn (12000/100 * 10000/10000 = 120) and upgrade BRONZE -> SILVER (growth 12000 >= 10000)
            JsonObject loyalty1 = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/b2c/loyalty/me", memberToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallB2cGetMyLoyalty"), loyalty1);
            assertEquals("SILVER", loyalty1.getJsonObject("account").getString("tierCode"));
            assertEquals(12_000L, loyalty1.getJsonObject("account").getLong("growthValue"));
            assertEquals(120L, loyalty1.getJsonObject("account").getLong("pointsBalance"));

            // Order 2: 5000 cents -> pay -> ship -> immediately apply after-sale -> verify blocked past 2s -> reject -> renew -> auto-confirm
            JsonObject placed2 = placeAndPayOrder(env, memberToken, "p2b-ord-2", sku50Id, 1);
            JsonObject orderDetail2 = placed2.getJsonArray("orders").getJsonObject(0);
            String orderNo2 = orderDetail2.getJsonObject("order").getString("orderNo");
            String orderItem2Id = orderDetail2.getJsonArray("items").getJsonObject(0).getString("id");

            assertStatus(201, send(env, "POST", "/api/v1/mall/admin/orders/" + orderNo2 + "/shipments", adminToken,
                    new JsonObject().put("carrierCode", "YD").put("carrierName", "韵达")
                            .put("trackingNo", "YD-P2B-002")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", orderItem2Id).put("quantity", 1)))));

            JsonObject as2 = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/after-sales",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "as-block-ord2")
                            .put("orderNo", orderNo2)
                            .put("afterSaleType", "REFUND_ONLY")
                            .put("reasonCode", "DELAYED_TEST")
                            .put("refundShippingCents", 0)
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", orderItem2Id).put("quantity", 1))))).body());
            String asNo2 = as2.getJsonObject("afterSale").getString("afterSaleNo");

            // Wait > 2s while after-sale is in-flight: order 2 MUST remain SHIPPED
            Thread.sleep(2_800L);
            JsonObject order2DuringAs = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/orders/" + orderNo2, memberToken, null)).body());
            assertEquals("SHIPPED", order2DuringAs.getJsonObject("order").getString("status"));

            // Platform rejects after-sale -> triggers auto-confirm renewal
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/after-sales/" + asNo2 + "/arbitrate",
                    adminToken, new JsonObject().put("decision", "REJECT").put("remark", "Rejected to resume auto-confirm")));

            awaitOrderStatus(env, memberToken, orderNo2, "COMPLETED", 12_000L);

            // SILVER rate is 12000 bps (1.2x): 5000/100 * 12000/10000 = 60 points; total points = 120 + 60 = 180
            JsonObject loyalty2 = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/b2c/loyalty/me", memberToken, null)).body());
            assertEquals("SILVER", loyalty2.getJsonObject("account").getString("tierCode"));
            assertEquals(17_000L, loyalty2.getJsonObject("account").getLong("growthValue"));
            assertEquals(180L, loyalty2.getJsonObject("account").getLong("pointsBalance"));

            // Create self-operated (merchantId=1) coupon template and test 4-way concurrent redemption (cost 100 pts each)
            Instant validFrom = Instant.now().minus(1, ChronoUnit.HOURS);
            Instant validTo = Instant.now().plus(7, ChronoUnit.DAYS);
            JsonObject tplResp = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/coupon-templates", adminToken, new JsonObject()
                            .put("templateCode", "B2C_PTS_CPN_1")
                            .put("name", "自营积分兑换券")
                            .put("discountType", "FIXED_AMOUNT")
                            .put("fundingParty", "MERCHANT")
                            .put("platformShareBps", 0)
                            .put("thresholdCents", 1000)
                            .put("discountValue", 500)
                            .put("maxDiscountCents", 0)
                            .put("totalQuota", 20)
                            .put("perMemberLimit", 10)
                            .put("validFrom", utc(validFrom))
                            .put("validTo", utc(validTo)))).body());
            String templateId = tplResp.getString("id");

            List<HttpResponse<String>> redeemResults = fireConcurrentRedemptions(
                    env, memberToken, templateId, 100L, 4);
            long redeemOk = redeemResults.stream().filter(r -> r.statusCode() == 200).count();
            long redeemInsuff = redeemResults.stream()
                    .filter(r -> r.statusCode() == 409
                            && "MALL_B2C_INSUFFICIENT_POINTS".equals(new JsonObject(r.body()).getString("errorCode")))
                    .count();
            assertEquals(1L, redeemOk, "Only 1 of 4 concurrent redemptions should succeed with 180 points");
            assertEquals(3L, redeemInsuff, "3 of 4 concurrent redemptions should fail with MALL_B2C_INSUFFICIENT_POINTS");

            HttpResponse<String> winningResp = redeemResults.stream()
                    .filter(r -> r.statusCode() == 200).findFirst().orElseThrow();
            JsonObject winningBody = new JsonObject(winningResp.body());
            CONTRACT_A.validateResponse(OPS_A.get("mallB2cRedeemCoupon"), winningBody);
            assertFalse(winningBody.getBoolean("idempotentReplay"));
            assertEquals(80L, winningBody.getJsonObject("account").getLong("pointsBalance"));
            String winningIdemKey = winningBody.getJsonObject("ledgerEntry").getString("idempotencyKey");
            // Extract raw client idemKey suffix (COUPON_REDEEM:<memberId>:<clientKey>)
            String rawClientKey = winningIdemKey.substring(("COUPON_REDEEM:" + memberId + ":").length());
            JsonObject replayBody = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/b2c/loyalty/points/redeem-coupon", memberToken, new JsonObject()
                            .put("idempotencyKey", rawClientKey)
                            .put("templateId", templateId)
                            .put("pointsCost", 100L))).body());
            assertTrue(replayBody.getBoolean("idempotentReplay"));
            assertEquals(winningBody.getJsonObject("coupon").getString("couponNo"),
                    replayBody.getJsonObject("coupon").getString("couponNo"));

            // Non-blocking after-sale clawback on Order 1 (earned 120 pts, current balance 80 pts -> clawback 80 -> 0)
            JsonObject as1 = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/after-sales",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "as-clawback-ord1")
                            .put("orderNo", orderNo1)
                            .put("afterSaleType", "REFUND_ONLY")
                            .put("reasonCode", "POST_SETTLEMENT_REFUND")
                            .put("refundShippingCents", 0)
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", orderItem1Id).put("quantity", 1))))).body());
            String asNo1 = as1.getJsonObject("afterSale").getString("afterSaleNo");
            JsonObject refunded1 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/after-sales/" + asNo1 + "/arbitrate", adminToken,
                    new JsonObject().put("decision", "APPROVE").put("remark", "Approve full refund"))).body());
            assertEquals("REFUNDED", refunded1.getJsonObject("afterSale").getString("status"));

            JsonObject loyaltyAfterClawback = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/admin/b2c/members/" + memberId + "/loyalty", adminToken, null))
                    .body());
            CONTRACT_A.validateResponse(OPS_A.get("mallB2cAdminGetMemberLoyalty"), loyaltyAfterClawback);
            assertEquals(0L, loyaltyAfterClawback.getJsonObject("account").getLong("pointsBalance"));
            assertEquals(5_000L, loyaltyAfterClawback.getJsonObject("account").getLong("growthValue"));

            JsonObject ledgerPage = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/b2c/loyalty/points/ledger?page=1&pageSize=20",
                            memberToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallB2cListMyPointsLedger"), ledgerPage);
            JsonObject clawbackEntry = ledgerPage.getJsonArray("items").stream()
                    .map(JsonObject.class::cast)
                    .filter(item -> "AFTERSALE_CLAWBACK".equals(item.getString("changeType")))
                    .findFirst().orElseThrow();
            assertEquals(-80L, clawbackEntry.getLong("deltaPoints"));
            assertEquals(0L, clawbackEntry.getLong("balanceAfter"));
            assertTrue(clawbackEntry.getString("remark").contains("expected=120,actual=80"));

            // Admin tier & points adjustment endpoints
            JsonObject tiersResp = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/admin/b2c/tiers", adminToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallB2cAdminListTiers"), tiersResp);
            assertEquals(4, tiersResp.getJsonArray("items").size());

            JsonObject updatedGold = new JsonObject(assertStatus(200,
                    send(env, "PUT", "/api/v1/mall/admin/b2c/tiers/GOLD", adminToken,
                            new JsonObject().put("pointsRateBps", 16_000))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallB2cAdminUpdateTier"), updatedGold);
            assertEquals(16_000, updatedGold.getInteger("pointsRateBps"));

            JsonObject adjResp = new JsonObject(assertStatus(200,
                    send(env, "POST", "/api/v1/mall/admin/b2c/members/" + memberId + "/points/adjust",
                            adminToken, new JsonObject()
                                    .put("idempotencyKey", "adm-adj-1")
                                    .put("deltaPoints", 50)
                                    .put("growthDelta", 1000)
                                    .put("remark", "补偿积分"))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallB2cAdminAdjustMemberPoints"), adjResp);
            assertEquals(50L, adjResp.getJsonObject("account").getLong("pointsBalance"));

            // Ops reconcile-now, logs, and Redis distributed lock contention (409 MALL_OPS_JOB_RUNNING)
            JsonObject recNow = new JsonObject(assertStatus(200,
                    send(env, "POST", "/api/v1/mall/admin/ops/reconcile-now", adminToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminTriggerOpsReconcile"), recNow);
            assertTrue(recNow.getBoolean("balanced"));
            assertEquals("MANUAL", recNow.getString("triggerType"));

            JsonObject recLogs = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/admin/ops/reconcile-logs?page=1&pageSize=10",
                            adminToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminListOpsReconcileLogs"), recLogs);
            assertTrue(recLogs.getLong("total") >= 1L);

            // Cross-prefix locks must NOT interfere with env's lock key
            String otherPrefixReconcileLock = "other-prefix:mall:lock:reconcile_patrol";
            String bareReconcileLock = "mall:lock:reconcile_patrol";
            String envReconcileLock = env.prefix + "mall:lock:reconcile_patrol";
            await(env.redis.send(Request.cmd(Command.SET)
                    .arg(otherPrefixReconcileLock).arg("other-holder").arg("NX").arg("PX").arg("10000")));
            await(env.redis.send(Request.cmd(Command.SET)
                    .arg(bareReconcileLock).arg("bare-holder").arg("NX").arg("PX").arg("10000")));
            try {
                assertStatus(200, send(env, "POST", "/api/v1/mall/admin/ops/reconcile-now", adminToken, null));
            } finally {
                await(env.redis.send(Request.cmd(Command.DEL).arg(otherPrefixReconcileLock)));
                await(env.redis.send(Request.cmd(Command.DEL).arg(bareReconcileLock)));
            }

            await(env.redis.send(Request.cmd(Command.SET)
                    .arg(envReconcileLock).arg("external-lock-holder").arg("NX").arg("PX").arg("10000")));
            try {
                HttpResponse<String> lockedResp = assertStatus(409,
                        send(env, "POST", "/api/v1/mall/admin/ops/reconcile-now", adminToken, null));
                assertEquals("MALL_OPS_JOB_RUNNING", new JsonObject(lockedResp.body()).getString("errorCode"));
            } finally {
                await(env.redis.send(Request.cmd(Command.DEL).arg(envReconcileLock)));
            }

            // Final ledger reconciliation check
            Pool checkPool = MySqlPools.create(env.vertx, cfg.database());
            try {
                ReconcileReport report = await(new LedgerFacade(checkPool).reconciliation().reconcile("mall-default"));
                assertTrue(report.balanced(), "Expected mall-default ledger balanced: " + report);
            } finally {
                await(checkPool.close());
            }
        }
    }

    @Test
    void test2PathBThreeTierCommissionMixedOrderAndBatchSettlementJobs(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        try (var env = new TestEnvironment(tempDir.resolve("phase2b-path-b"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2b2c", b2b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            var cfg = env.config(env.port, false, Map.of(
                    "MYSQL_POOL_SIZE", "2",
                    "APP_LEDGER_EXTENSION_ENABLED", "true",
                    "OUTBOX_POLL_INTERVAL_MS", "150",
                    "APP_MODULE_MALL_AUTO_CONFIRM_SECONDS", "2",
                    "APP_MODULE_MALL_B2B2C_AUTO_SETTLE_ENABLED", "false",
                    "APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET,
                    "APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_JWT_SECRET", "merchant-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", CRYPTO_KEY,
                    "APP_MODULE_MALL_BCRYPT_COST", "4"));
            assertEquals(2, cfg.database().poolSize());
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String cat1Id = createCategory(env, adminToken, "CAT_P2B_1", "高佣类目1");
            String cat2Id = createCategory(env, adminToken, "CAT_P2B_2", "默认类目2");

            // Onboard Merchant A (default 800 bps) & Merchant B (empty orders in period)
            String merchantAId = onboardAndApproveMerchant(
                    env, adminToken, "MCH_P2B_A", "LIC-P2B-A", "p2b_alpha_owner", "AlphaPass123!", 800);
            onboardAndApproveMerchant(
                    env, adminToken, "MCH_P2B_B", "LIC-P2B-B", "p2b_beta_owner", "BetaPass123!", 500);

            // Configure Category 1 exclusive commission = 1200 bps for Merchant A
            JsonObject catCommResp = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/admin/merchants/" + merchantAId + "/category-commissions/" + cat1Id,
                    adminToken, new JsonObject()
                            .put("commissionBps", 1200)
                            .put("status", "ACTIVE")
                            .put("remark", "类目1专属抽佣12%"))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallAdminUpsertMerchantCategoryCommission"), catCommResp);
            assertEquals(1200, catCommResp.getInteger("commissionBps"));

            JsonObject catCommList = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/merchants/" + merchantAId + "/category-commissions",
                    adminToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallAdminListMerchantCategoryCommissions"), catCommList);
            assertEquals(1, catCommList.getJsonArray("items").size());

            // Merchant A creates & platform approves SPU1 (cat1, 10000 cents) and SPU2 (cat2, 5000 cents)
            String merchantAToken = loginMerchant(env, "p2b_alpha_owner", "AlphaPass123!");
            String skuCat1Id = createApprovedMerchantSku(
                    env, merchantAToken, adminToken, "SPU-CAT1", cat1Id, "SKU-CAT1", 10_000L);
            String skuCat2Id = createApprovedMerchantSku(
                    env, merchantAToken, adminToken, "SPU-CAT2", cat2Id, "SKU-CAT2", 5_000L);

            String memberToken = registerAndLoginMember(env, "13500135002", "Phase2B平台买家");

            // Place mixed-category order (10000 in cat1 + 5000 in cat2 = 15000 cents)
            JsonObject placeReq = new JsonObject()
                    .put("idempotencyKey", "p2b-mixed-ord-1")
                    .put("fromCart", false)
                    .put("payChannel", MockPaymentGateway.CHANNEL_CODE)
                    .put("receiverName", "李四")
                    .put("receiverMobile", "13500135002")
                    .put("receiverAddress", "北京市朝阳区100号")
                    .put("items", new JsonArray()
                            .add(new JsonObject().put("skuId", skuCat1Id).put("quantity", 1))
                            .add(new JsonObject().put("skuId", skuCat2Id).put("quantity", 1)));
            JsonObject placed = placeAndPayCustomOrder(env, memberToken, "p2b-mixed-ord-1", placeReq);
            JsonObject orderDetail = placed.getJsonArray("orders").getJsonObject(0);
            String orderNo = orderDetail.getJsonObject("order").getString("orderNo");
            JsonArray orderItems = orderDetail.getJsonArray("items");
            String itemCat1Id = orderItems.stream().map(JsonObject.class::cast)
                    .filter(i -> skuCat1Id.equals(i.getString("skuId"))).findFirst().orElseThrow().getString("id");
            String itemCat2Id = orderItems.stream().map(JsonObject.class::cast)
                    .filter(i -> skuCat2Id.equals(i.getString("skuId"))).findFirst().orElseThrow().getString("id");

            // Ship all items -> SHIPPED -> wait for Outbox auto-confirm (2s) -> COMPLETED
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + orderNo + "/shipments",
                    merchantAToken, new JsonObject()
                            .put("carrierCode", "ZTO").put("carrierName", "中通")
                            .put("trackingNo", "ZTO-MIX-001")
                            .put("items", new JsonArray()
                                    .add(new JsonObject().put("orderItemId", itemCat1Id).put("quantity", 1))
                                    .add(new JsonObject().put("orderItemId", itemCat2Id).put("quantity", 1)))));

            awaitOrderStatus(env, memberToken, orderNo, "COMPLETED", 12_000L);

            // Verify exact 3-tier commission: 10000 * 12% (1200) + 5000 * 8% (400) = 1600 cents
            Pool checkPool = MySqlPools.create(env.vertx, cfg.database());
            try {
                Row orderRow = await(checkPool.preparedQuery(
                        "SELECT settled_commission_cents, payable_amount_cents FROM mall_order WHERE order_no = ?")
                        .execute(Tuple.of(orderNo))).iterator().next();
                assertEquals(15_000L, orderRow.getLong("payable_amount_cents"));
                assertEquals(1_600L, orderRow.getLong("settled_commission_cents"));

                long merchantNet = accountBalance(checkPool,
                        LedgerGateMallLedgerPort.accountCode("MERCHANT_SETTLEMENT_PAYABLE",
                                Long.parseLong(merchantAId)));
                long commRevenue = accountBalance(checkPool,
                        LedgerGateMallLedgerPort.accountCode("PLATFORM_COMMISSION_REVENUE", 1L));
                assertEquals(13_400L, merchantNet);
                assertEquals(1_600L, commRevenue);

                // Partial refund of cat2 item (5000 cents): refundCommission = 1600 * 5000 / 15000 = 533 cents
                String as1No = applyAndApproveB2b2cRefund(
                        env, memberToken, merchantAToken, "p2b-part-ref-1", orderNo, itemCat2Id, 1);
                Row as1Row = await(checkPool.preparedQuery(
                        "SELECT refund_commission_cents FROM mall_after_sale WHERE after_sale_no = ?")
                        .execute(Tuple.of(as1No))).iterator().next();
                assertEquals(533L, as1Row.getLong("refund_commission_cents"));

                // Run batch settlement job across ACTIVE third-party merchants (Merchant A generated, Merchant B skipped)
                Instant periodStart = Instant.now().minus(1, ChronoUnit.HOURS);
                Instant periodEnd = Instant.now().plus(1, ChronoUnit.HOURS);
                JsonObject jobRun1 = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/settlements/jobs/run", adminToken, new JsonObject()
                                .put("periodStart", utc(periodStart))
                                .put("periodEnd", utc(periodEnd)))).body());
                CONTRACT_B.validateResponse(OPS_B.get("mallAdminRunSettlementJob"), jobRun1);
                assertEquals("MANUAL", jobRun1.getString("triggerType"));
                assertEquals(2, jobRun1.getInteger("totalMerchants"));
                assertEquals(1, jobRun1.getInteger("generatedCount"));
                assertEquals(1, jobRun1.getInteger("skippedEmptyCount"));
                assertEquals(0, jobRun1.getInteger("failedCount"));

                // Re-running batch job for same period skips all (0 generated, 2 skipped, no duplicate settlements)
                JsonObject jobRun2 = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/settlements/jobs/run", adminToken, new JsonObject()
                                .put("periodStart", utc(periodStart))
                                .put("periodEnd", utc(periodEnd)))).body());
                assertEquals(0, jobRun2.getInteger("generatedCount"));
                assertEquals(2, jobRun2.getInteger("skippedEmptyCount"));
                assertEquals(0, jobRun2.getInteger("failedCount"));

                JsonObject jobsPage = new JsonObject(assertStatus(200, send(env, "GET",
                        "/api/v1/mall/admin/settlements/jobs?page=1&pageSize=10", adminToken, null)).body());
                CONTRACT_B.validateResponse(OPS_B.get("mallAdminListSettlementJobs"), jobsPage);
                assertEquals(2L, jobsPage.getLong("total"));

                // Refund remaining cat1 item (10000 cents): refundCommission = 1600 - 533 = 1067 (zero tail!)
                String as2No = applyAndApproveB2b2cRefund(
                        env, memberToken, merchantAToken, "p2b-part-ref-2", orderNo, itemCat1Id, 1);
                Row as2Row = await(checkPool.preparedQuery(
                        "SELECT refund_commission_cents FROM mall_after_sale WHERE after_sale_no = ?")
                        .execute(Tuple.of(as2No))).iterator().next();
                assertEquals(1_067L, as2Row.getLong("refund_commission_cents"));
                assertEquals(533L + 1_067L, 1_600L);

                // Verify category commission delete endpoint & lock contention
                JsonObject delResp = new JsonObject(assertStatus(200, send(env, "DELETE",
                        "/api/v1/mall/admin/merchants/" + merchantAId + "/category-commissions/" + cat1Id,
                        adminToken, null)).body());
                CONTRACT_B.validateResponse(OPS_B.get("mallAdminDeleteMerchantCategoryCommission"), delResp);
                assertTrue(delResp.getBoolean("deleted"));

                String otherPrefixSettleLock = "other-prefix:mall:lock:b2b2c_auto_settle";
                String bareSettleLock = "mall:lock:b2b2c_auto_settle";
                String envSettleLock = env.prefix + "mall:lock:b2b2c_auto_settle";
                await(env.redis.send(Request.cmd(Command.SET)
                        .arg(otherPrefixSettleLock).arg("other-holder").arg("NX").arg("PX").arg("10000")));
                await(env.redis.send(Request.cmd(Command.SET)
                        .arg(bareSettleLock).arg("bare-holder").arg("NX").arg("PX").arg("10000")));
                try {
                    assertStatus(200, send(env, "POST",
                            "/api/v1/mall/admin/settlements/jobs/run", adminToken, null));
                } finally {
                    await(env.redis.send(Request.cmd(Command.DEL).arg(otherPrefixSettleLock)));
                    await(env.redis.send(Request.cmd(Command.DEL).arg(bareSettleLock)));
                }

                await(env.redis.send(Request.cmd(Command.SET)
                        .arg(envSettleLock).arg("external-settle-holder")
                        .arg("NX").arg("PX").arg("10000")));
                try {
                    HttpResponse<String> lockedJobResp = assertStatus(409, send(env, "POST",
                            "/api/v1/mall/admin/settlements/jobs/run", adminToken, null));
                    assertEquals("MALL_SETTLEMENT_JOB_RUNNING",
                            new JsonObject(lockedJobResp.body()).getString("errorCode"));
                } finally {
                    await(env.redis.send(Request.cmd(Command.DEL).arg(envSettleLock)));
                }

                ReconcileReport report = await(new LedgerFacade(checkPool).reconciliation().reconcile("mall-default"));
                assertTrue(report.balanced(), "Expected mall-default ledger balanced: " + report);
            } finally {
                await(checkPool.close());
            }
        }
    }

    private String applyAndApproveB2b2cRefund(TestEnvironment env, String memberToken, String merchantToken,
                                              String idemKey, String orderNo, String orderItemId, int qty)
            throws Exception {
        JsonObject applied = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/after-sales",
                memberToken, new JsonObject()
                        .put("idempotencyKey", idemKey)
                        .put("orderNo", orderNo)
                        .put("afterSaleType", "REFUND_ONLY")
                        .put("reasonCode", "PARTIAL_REFUND_TEST")
                        .put("refundShippingCents", 0)
                        .put("items", new JsonArray().add(new JsonObject()
                                .put("orderItemId", orderItemId).put("quantity", qty))))).body());
        String asNo = applied.getJsonObject("afterSale").getString("afterSaleNo");
        JsonObject reviewed = new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/merchant/after-sales/" + asNo + "/review", merchantToken,
                new JsonObject().put("decision", "APPROVE").put("remark", "Approve refund"))).body());
        assertEquals("REFUNDED", reviewed.getJsonObject("afterSale").getString("status"));
        return asNo;
    }

    private String onboardAndApproveMerchant(TestEnvironment env, String adminToken, String code,
                                             String licenseNo, String username, String password,
                                             int approvedBps) throws Exception {
        JsonObject appResp = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/b2b2c/onboarding/applications", null, new JsonObject()
                        .put("idempotencyKey", "app-" + code)
                        .put("merchantCode", code)
                        .put("merchantName", "店铺-" + code)
                        .put("businessLicenseNo", licenseNo)
                        .put("contactName", "联系人")
                        .put("contactMobile", "13900001111")
                        .put("settlementBankName", "工商银行")
                        .put("settlementBankAccountHolder", "收款户")
                        .put("settlementBankAccountNo", "6222021234567890999")
                        .put("ownerUsername", username)
                        .put("ownerPassword", password)
                        .put("requestedCommissionBps", approvedBps))).body());
        String appNo = appResp.getJsonObject("application").getString("applicationNo");
        JsonObject revResp = new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/admin/merchants/applications/" + appNo + "/review", adminToken,
                new JsonObject().put("decision", "APPROVE").put("overrideCommissionBps", approvedBps))).body());
        return revResp.getString("approvedMerchantId");
    }

    private String createApprovedMerchantSku(TestEnvironment env, String merchantToken, String adminToken,
                                             String spuCode, String categoryId, String skuCode, long priceCents)
            throws Exception {
        JsonObject spuResp = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/spus",
                merchantToken, new JsonObject()
                        .put("spuCode", spuCode)
                        .put("categoryId", categoryId)
                        .put("title", "商品-" + spuCode)
                        .put("itemType", "PHYSICAL")
                        .put("skus", new JsonArray().add(new JsonObject()
                                .put("skuCode", skuCode)
                                .put("skuName", "标准规格")
                                .put("spec", new JsonObject().put("size", "std"))
                                .put("salePriceCents", priceCents)
                                .put("initialStock", 20))))).body());
        String spuId = spuResp.getJsonObject("spu").getString("id");
        String skuId = spuResp.getJsonArray("skus").getJsonObject(0).getString("id");
        assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuId + "/publish",
                merchantToken, null));
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/audit",
                adminToken, new JsonObject().put("decision", "APPROVED")));
        return skuId;
    }

    private void awaitOrderStatus(TestEnvironment env, String memberToken, String orderNo,
                                  String expectedStatus, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        String lastStatus = null;
        while (System.currentTimeMillis() < deadline) {
            JsonObject detail = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/orders/" + orderNo, memberToken, null)).body());
            lastStatus = detail.getJsonObject("order").getString("status");
            if (expectedStatus.equals(lastStatus)) {
                return;
            }
            Thread.sleep(200L);
        }
        fail("Timed out waiting for order " + orderNo + " to reach " + expectedStatus + ", lastStatus=" + lastStatus);
    }

    private List<HttpResponse<String>> fireConcurrentRedemptions(TestEnvironment env, String memberToken,
                                                                 String templateId, long pointsCost,
                                                                 int concurrency) throws Exception {
        var gate = new CountDownLatch(1);
        var exec = Executors.newFixedThreadPool(concurrency);
        var futures = new ArrayList<CompletableFuture<HttpResponse<String>>>(concurrency);
        try {
            for (int i = 0; i < concurrency; i++) {
                String idem = "conc-redeem-" + i + "-" + UUID.randomUUID().toString().substring(0, 6);
                futures.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        gate.await(5, TimeUnit.SECONDS);
                        return send(env, "POST", "/api/v1/mall/b2c/loyalty/points/redeem-coupon", memberToken,
                                new JsonObject()
                                        .put("idempotencyKey", idem)
                                        .put("templateId", templateId)
                                        .put("pointsCost", pointsCost));
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                }, exec));
            }
            gate.countDown();
            var out = new ArrayList<HttpResponse<String>>(concurrency);
            for (var f : futures) {
                out.add(f.get(20, TimeUnit.SECONDS));
            }
            return out;
        } finally {
            exec.shutdownNow();
        }
    }

    private JsonObject placeAndPayOrder(TestEnvironment env, String memberToken, String idemKey,
                                        String skuId, int quantity) throws Exception {
        JsonObject req = new JsonObject()
                .put("idempotencyKey", idemKey)
                .put("fromCart", false)
                .put("payChannel", MockPaymentGateway.CHANNEL_CODE)
                .put("receiverName", "张三")
                .put("receiverMobile", "13500135001")
                .put("receiverAddress", "上海市浦东新区1号")
                .put("items", new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", quantity)));
        return placeAndPayCustomOrder(env, memberToken, idemKey, req);
    }

    private JsonObject placeAndPayCustomOrder(TestEnvironment env, String memberToken, String idemKey,
                                              JsonObject req) throws Exception {
        JsonObject placed = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/orders", memberToken, req)).body());
        JsonObject payOrder = placed.getJsonObject("payOrder");
        String payOrderNo = payOrder.getString("payOrderNo");
        long payAmount = payOrder.getLong("payAmountCents");

        String rawBody = new JsonObject()
                .put("payOrderNo", payOrderNo)
                .put("gatewayTradeNo", "GW-" + idemKey + "-" + UUID.randomUUID().toString().substring(0, 8))
                .put("paidAmountCents", payAmount)
                .put("status", "SUCCEEDED")
                .encode();
        String sig = MockPaymentGateway.sign(PAYMENT_SECRET, rawBody);
        HttpResponse<String> cbResp = http.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + env.port
                                + "/api/v1/mall/payments/callback/" + MockPaymentGateway.CHANNEL_CODE))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header(MockPaymentGateway.SIGNATURE_HEADER, sig)
                .POST(HttpRequest.BodyPublishers.ofString(rawBody))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, cbResp.statusCode(), cbResp.body());
        return placed;
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        HttpResponse<String> resp = assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword)));
        return new JsonObject(resp.body()).getString("accessToken");
    }

    private String loginMerchant(TestEnvironment env, String username, String password) throws Exception {
        HttpResponse<String> resp = assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/auth/login", null,
                new JsonObject().put("username", username).put("password", password)));
        return new JsonObject(resp.body()).getString("accessToken");
    }

    private String registerAndLoginMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile).put("password", "Secret123!").put("nickname", nickname).put("channel", "H5")));
        HttpResponse<String> login = assertStatus(200, send(env, "POST", "/api/v1/mall/auth/login", null,
                new JsonObject().put("mobile", mobile).put("password", "Secret123!").put("channel", "H5")));
        return new JsonObject(login.body()).getString("accessToken");
    }

    private String createCategory(TestEnvironment env, String adminToken, String code, String name) throws Exception {
        JsonObject resp = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/categories",
                adminToken, new JsonObject().put("parentId", "0").put("categoryCode", code).put("name", name))).body());
        return resp.getString("id");
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String bearerToken,
                                       JsonObject body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port + path))
                .timeout(Duration.ofSeconds(15));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        var publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body.encode());
        return http.send(builder.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> assertStatus(int expected, HttpResponse<String> resp) {
        assertEquals(expected, resp.statusCode(), resp.body());
        return resp;
    }

    private static String utc(Instant instant) {
        return UTC_MILLIS.format(instant.truncatedTo(ChronoUnit.MILLIS));
    }

    private static long accountBalance(Pool pool, String accountCode) throws Exception {
        var rows = await(pool.preparedQuery(
                        "SELECT balance FROM ledger_account WHERE ledger_code = 'mall-default' AND account_code = ?")
                .execute(Tuple.of(accountCode)));
        var it = rows.iterator();
        return it.hasNext() ? it.next().getLong(0) : 0L;
    }
}
