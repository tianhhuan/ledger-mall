package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.MySqlPools;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledger.core.LedgerFacade;
import io.ledger.core.model.ReconcileReport;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.extension.MallExtension;
import io.ledgermall.extension.MockPaymentGateway;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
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
 * Real MySQL 8.4 + Redis 7.4 (MYSQL_POOL_SIZE=2) integration suite verifying Phase 2A:
 * 1. Three-realm isolation, merchant role gates, and dual-layer token kickout;
 * 2. Merchant onboarding, AES-GCM bank account cipher protection, and dynamic 800 bps commission;
 * 3. Settlement statement aggregation (ORDER + post-settlement AFTER_SALE clawback) and anti-double-claim;
 * 4. Withdrawal full state machine, 4-way concurrency anti-overdraw, PAYOUT_FAILED hold preservation, retry & reconcile.
 */
final class MallB2b2cPhase2ARealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-payment-hmac-secret-32-bytes";
    private static final String CRYPTO_KEY = Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
    private static final Contract CONTRACT = Contract.load(List.of(
            "META-INF/contracts/mall-core.json",
            "META-INF/contracts/mall-b2b2c.json"));
    private static final Map<String, Contract.Operation> OPS = CONTRACT.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Test
    void scenarios1To4B2b2cOnboardingRealmsSettlementAndPayoutClosedLoop(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        try (var env = new TestEnvironment(tempDir.resolve("phase2a"))) {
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
                    "APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET,
                    "APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_JWT_SECRET", "merchant-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", CRYPTO_KEY,
                    "APP_MODULE_MALL_BCRYPT_COST", "4"));
            assertEquals(2, cfg.database().poolSize());
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String catId = createCategory(env, adminToken, "CAT_P2A", "Phase2A精选");
            String memberToken = registerAndLoginMember(env, "13600136001", "Phase2A买家");

            // =========================================================================
            // Scenario 2A: Merchant A onboarding, idempotency, cipher check, 800 bps
            // =========================================================================
            String plainCardA = "6222021234567890123";
            JsonObject applyA = new JsonObject()
                    .put("idempotencyKey", "app-idem-merchant-a")
                    .put("merchantCode", "MCH_ALPHA")
                    .put("merchantName", "阿尔法严选店")
                    .put("businessLicenseNo", "LIC-ALPHA-001")
                    .put("contactName", "张老板")
                    .put("contactMobile", "13811112222")
                    .put("settlementBankName", "招商银行杭州分行")
                    .put("settlementBankAccountHolder", "FAIL_ONCE清算户")
                    .put("settlementBankAccountNo", plainCardA)
                    .put("ownerUsername", "alpha_owner")
                    .put("ownerPassword", "AlphaPass123!")
                    .put("requestedCommissionBps", 600);

            HttpResponse<String> appResp1 = assertStatus(201, send(env, "POST",
                    "/api/v1/mall/b2b2c/onboarding/applications", null, applyA));
            JsonObject appBody1 = new JsonObject(appResp1.body());
            CONTRACT.validateResponse(OPS.get("mallB2b2cSubmitOnboardingApplication"), appBody1);
            assertFalse(appBody1.getBoolean("idempotentReplay"));
            String appNoA = appBody1.getJsonObject("application").getString("applicationNo");
            assertEquals("6222 **** **** 0123",
                    appBody1.getJsonObject("application").getString("settlementBankAccountMasked"));
            assertFalse(appResp1.body().contains(plainCardA));

            // Idempotent replay
            JsonObject appReplay = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/b2b2c/onboarding/applications", null, applyA)).body());
            assertTrue(appReplay.getBoolean("idempotentReplay"));
            assertEquals(appNoA, appReplay.getJsonObject("application").getString("applicationNo"));

            // Platform reviews & approves Merchant A with 800 bps override
            JsonObject approvedAppA = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/merchants/applications/" + appNoA + "/review", adminToken,
                    new JsonObject()
                            .put("decision", "APPROVE")
                            .put("overrideCommissionBps", 800)
                            .put("reviewRemark", "核定8%抽佣"))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminReviewMerchantApplication"), approvedAppA);
            assertEquals("APPROVED", approvedAppA.getString("status"));
            String merchantAId = approvedAppA.getString("approvedMerchantId");
            assertNotNull(merchantAId);

            // Verify DB bank cipher is encrypted and never plaintext
            Pool verifyPool = MySqlPools.create(env.vertx, cfg.database());
            try {
                String dbCipher = queryString(verifyPool,
                        "SELECT settlement_bank_account_cipher FROM mall_merchant_profile WHERE merchant_id = ?",
                        Long.parseLong(merchantAId));
                assertTrue(dbCipher.startsWith("v1:"), "Expected v1 AES-GCM cipher envelope");
                assertFalse(dbCipher.contains(plainCardA));
            } finally {
                await(verifyPool.close());
            }

            // =========================================================================
            // Scenario 1: Three-realm isolation, role gates, and dual-layer kickout
            // =========================================================================
            String ownerTokenA = loginMerchant(env, "alpha_owner", "AlphaPass123!");
            JsonObject meOwner = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/merchant/me", ownerTokenA, null)).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantMe"), meOwner);
            assertEquals(merchantAId, meOwner.getJsonObject("merchant").getString("merchantId"));
            assertEquals(800, meOwner.getJsonObject("merchant").getInteger("defaultCommissionBps"));
            assertEquals("6222 **** **** 0123",
                    meOwner.getJsonObject("merchant").getString("settlementBankAccountMasked"));

            // Cross-realm mutual 401 rejection across all 3 realms
            assertEquals(401, send(env, "GET", "/api/v1/mall/members/me", adminToken, null).statusCode());
            assertEquals(401, send(env, "GET", "/api/v1/mall/merchant/me", adminToken, null).statusCode());
            assertEquals(401, send(env, "GET", "/api/v1/mall/admin/merchants", memberToken, null).statusCode());
            assertEquals(401, send(env, "GET", "/api/v1/mall/merchant/me", memberToken, null).statusCode());
            assertEquals(401, send(env, "GET", "/api/v1/mall/admin/merchants", ownerTokenA, null).statusCode());
            assertEquals(401, send(env, "GET", "/api/v1/mall/members/me", ownerTokenA, null).statusCode());

            // Create OPERATOR and FINANCE sub-operators
            JsonObject opCreated = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/operators", ownerTokenA,
                    new JsonObject()
                            .put("username", "alpha_op")
                            .put("password", "OpPass123!")
                            .put("displayName", "运营小二")
                            .put("roleCode", "OPERATOR"))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantCreateOperator"), opCreated);
            String opId = opCreated.getString("id");

            JsonObject finCreated = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/operators", ownerTokenA,
                    new JsonObject()
                            .put("username", "alpha_fin")
                            .put("password", "FinPass123!")
                            .put("displayName", "财务专员")
                            .put("roleCode", "FINANCE"))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantCreateOperator"), finCreated);

            String opToken = loginMerchant(env, "alpha_op", "OpPass123!");
            String finToken = loginMerchant(env, "alpha_fin", "FinPass123!");

            // Role gate enforcement (403 MERCHANT_ROLE_FORBIDDEN)
            assertEquals(403, send(env, "GET", "/api/v1/mall/merchant/settlements", opToken, null).statusCode());
            assertEquals(403, send(env, "POST", "/api/v1/mall/merchant/withdrawals", opToken,
                    new JsonObject().put("idempotencyKey", "op-forbidden").put("amountCents", 100)).statusCode());
            assertEquals(403, send(env, "POST", "/api/v1/mall/merchant/operators", opToken,
                    new JsonObject().put("username", "valid_sub_op").put("password", "123456")
                            .put("displayName", "X").put("roleCode", "OPERATOR")).statusCode());
            assertEquals(403, send(env, "POST", "/api/v1/mall/merchant/spus", finToken,
                    new JsonObject().put("spuCode", "FIN-X").put("categoryId", catId).put("title", "X")
                            .put("skus", new JsonArray().add(new JsonObject().put("skuCode", "FX")
                                    .put("skuName", "FX")
                                    .put("spec", new JsonObject().put("k", "v"))
                                    .put("salePriceCents", 100)))).statusCode());

            // Freeze OPERATOR -> instant 401 kickout
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/operators/" + opId + "/status", ownerTokenA,
                    new JsonObject().put("status", "FROZEN")));
            assertEquals(401, send(env, "GET", "/api/v1/mall/merchant/me", opToken, null).statusCode());

            // Merchant A OWNER creates SPU (10000 cents, stock 10) and publishes -> Admin approves
            JsonObject createSpuA = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/spus", ownerTokenA,
                    new JsonObject()
                            .put("spuCode", "SPU-ALPHA-1")
                            .put("categoryId", catId)
                            .put("title", "阿尔法旗舰商品")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(new JsonObject()
                                    .put("skuCode", "SKU-ALPHA-1")
                                    .put("skuName", "标准款")
                                    .put("spec", new JsonObject().put("ver", "std"))
                                    .put("salePriceCents", 10_000)
                                    .put("initialStock", 10))))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantCreateSpu"), createSpuA);
            String spuAId = createSpuA.getJsonObject("spu").getString("id");
            String skuAId = createSpuA.getJsonArray("skus").getJsonObject(0).getString("id");
            assertEquals(merchantAId, createSpuA.getJsonObject("spu").getString("merchantId"));

            assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuAId + "/publish",
                    ownerTokenA, null));
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuAId + "/audit", adminToken,
                    new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));

            // Freeze merchant -> instant kickout of OWNER & FINANCE, login rejected 403, buyer checkout rejected 403
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/merchants/" + merchantAId + "/status", adminToken,
                    new JsonObject().put("status", "FROZEN")));
            assertEquals(401, send(env, "GET", "/api/v1/mall/merchant/me", ownerTokenA, null).statusCode());
            assertEquals(401, send(env, "GET", "/api/v1/mall/merchant/me", finToken, null).statusCode());
            assertEquals(403, send(env, "POST", "/api/v1/mall/merchant/auth/login", null,
                    new JsonObject().put("username", "alpha_owner").put("password", "AlphaPass123!")).statusCode());
            assertEquals(403, send(env, "POST", "/api/v1/mall/orders/preview", memberToken,
                    new JsonObject().put("items", new JsonArray().add(
                            new JsonObject().put("skuId", skuAId).put("quantity", 1)))).statusCode());

            // Unfreeze merchant -> login & orders resume
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/merchants/" + merchantAId + "/status", adminToken,
                    new JsonObject().put("status", "ACTIVE")));
            ownerTokenA = loginMerchant(env, "alpha_owner", "AlphaPass123!");
            finToken = loginMerchant(env, "alpha_fin", "FinPass123!");

            // =========================================================================
            // Scenario 2B: Dynamic 800 bps commission with SHARED 60/40 coupon
            // =========================================================================
            Instant validFrom = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
            Instant validTo = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS);
            JsonObject tplResp = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/coupon-templates", adminToken,
                    new JsonObject()
                            .put("templateCode", "TPL-ALPHA-SHARED")
                            .put("name", "平台联合满100减10")
                            .put("discountType", "FIXED_AMOUNT")
                            .put("fundingParty", "SHARED")
                            .put("platformShareBps", 6000)
                            .put("thresholdCents", 10_000)
                            .put("discountValue", 1_000)
                            .put("totalQuota", 50)
                            .put("validFrom", validFrom.toString())
                            .put("validTo", validTo.toString()))).body());
            String couponNo = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/coupons/" + tplResp.getString("id") + "/claim", memberToken, null)).body())
                    .getString("couponNo");

            Instant periodStart = Instant.now().minus(1, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS);

            // Order 1: qty 1 (10000), coupon 1000 (600 platform / 400 merchant) -> pay 9000, grossBase 9600
            // 800 bps commission = 768 -> MERCHANT_SETTLEMENT_PAYABLE = 8832
            JsonObject placed1 = placeAndPayGatewayOrder(env, memberToken, skuAId, 1, couponNo, "ord1-p2a");
            String orderNo1 = placed1.getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            String orderItem1Id = placed1.getJsonArray("orders").getJsonObject(0)
                    .getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/orders/" + orderNo1 + "/shipments", ownerTokenA,
                    new JsonObject()
                            .put("carrierCode", "SF")
                            .put("carrierName", "顺丰速运")
                            .put("trackingNo", "SF-P2A-001")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", orderItem1Id).put("quantity", 1)))));
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/orders/" + orderNo1 + "/complete", memberToken, null));

            Pool ledgerPool = MySqlPools.create(env.vertx, cfg.database());
            try {
                assertEquals(768L, accountBalance(ledgerPool, "MALL:PLATFORM_COMMISSION_REVENUE:1"));
                assertEquals(8832L, accountBalance(ledgerPool,
                        "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantAId));
                assertEquals(600L, accountBalance(ledgerPool, "MALL:PLATFORM_PROMO_EXPENSE:1"));
                assertEquals(9000L, accountBalance(ledgerPool, "MALL:PLATFORM_CASH_CLEARING:1"));
                ReconcileReport r1 = await(new LedgerFacade(ledgerPool).reconciliation().reconcile("mall-default"));
                assertTrue(r1.balanced());

                // =====================================================================
                // Scenario 3: Order 2 (qty 2 = 20000, net 18400) + partial refund (10000, clawback 9200)
                // -> Settlement statement aggregation & anti-double-claim
                // =====================================================================
                JsonObject placed2 = placeAndPayGatewayOrder(env, memberToken, skuAId, 2, null, "ord2-p2a");
                String orderNo2 = placed2.getJsonArray("orders").getJsonObject(0)
                        .getJsonObject("order").getString("orderNo");
                String orderItem2Id = placed2.getJsonArray("orders").getJsonObject(0)
                        .getJsonArray("items").getJsonObject(0).getString("id");
                assertStatus(201, send(env, "POST",
                        "/api/v1/mall/merchant/orders/" + orderNo2 + "/shipments", ownerTokenA,
                        new JsonObject()
                                .put("carrierCode", "SF")
                                .put("carrierName", "顺丰速运")
                                .put("trackingNo", "SF-P2A-002")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", orderItem2Id).put("quantity", 2)))));
                assertStatus(200, send(env, "POST",
                        "/api/v1/mall/orders/" + orderNo2 + "/complete", memberToken, null));

                // Post-settlement partial refund (1 of 2 units = 10000, comm clawback = 800, net clawback = 9200)
                JsonObject asApply = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/after-sales", memberToken,
                        new JsonObject()
                                .put("idempotencyKey", "as-p2a-partial")
                                .put("orderNo", orderNo2)
                                .put("afterSaleType", "REFUND_ONLY")
                                .put("reasonCode", "DEFECT")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", orderItem2Id).put("quantity", 1))))).body());
                String asNo = asApply.getJsonObject("afterSale").getString("afterSaleNo");
                JsonObject asRefunded = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/merchant/after-sales/" + asNo + "/review", ownerTokenA,
                        new JsonObject().put("decision", "APPROVE").put("remark", "同意部分退款"))).body());
                assertEquals("REFUNDED", asRefunded.getJsonObject("afterSale").getString("status"));

                // Net payable = 8832 + 18400 - 9200 = 18032
                long expectedBalanceA = 18_032L;
                assertEquals(expectedBalanceA, accountBalance(ledgerPool,
                        "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantAId));

                Instant periodEnd = Instant.now().plus(1, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS);
                HttpResponse<String> genResp = assertStatus(201, send(env, "POST",
                        "/api/v1/mall/admin/settlements/generate", adminToken,
                        new JsonObject()
                                .put("merchantId", merchantAId)
                                .put("periodStart", periodStart.toString())
                                .put("periodEnd", periodEnd.toString())));
                JsonObject settleDetail = new JsonObject(genResp.body());
                CONTRACT.validateResponse(OPS.get("mallAdminGenerateSettlement"), settleDetail);
                JsonObject settle = settleDetail.getJsonObject("settlement");
                String settlementNo = settle.getString("settlementNo");
                assertEquals(2, settle.getInteger("orderCount"));
                assertEquals(1, settle.getInteger("afterSaleCount"));
                assertEquals(29_600L, settle.getLong("grossOrderAmountCents"));
                assertEquals(2_368L, settle.getLong("commissionCents"));
                assertEquals(9_200L, settle.getLong("refundClawbackCents"));
                assertEquals(expectedBalanceA, settle.getLong("netSettlementCents"));
                assertEquals(expectedBalanceA, settle.getLong("ledgerBalanceSnapshotCents"));
                assertEquals(3, settleDetail.getJsonArray("items").size());

                // Duplicate generation for same period -> 409 SETTLEMENT_EMPTY_PERIOD
                HttpResponse<String> dupGen = send(env, "POST",
                        "/api/v1/mall/admin/settlements/generate", adminToken,
                        new JsonObject()
                                .put("merchantId", merchantAId)
                                .put("periodStart", periodStart.toString())
                                .put("periodEnd", periodEnd.toString()));
                assertEquals(409, dupGen.statusCode(), dupGen.body());
                assertTrue(dupGen.body().contains("MALL_SETTLEMENT_EMPTY_PERIOD"));

                // FINANCE views and confirms settlement
                JsonObject mSettleList = new JsonObject(assertStatus(200, send(env, "GET",
                        "/api/v1/mall/merchant/settlements", finToken, null)).body());
                CONTRACT.validateResponse(OPS.get("mallMerchantListSettlements"), mSettleList);
                assertEquals(1L, mSettleList.getLong("total"));

                JsonObject confirmedSettle = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/merchant/settlements/" + settlementNo + "/confirm", finToken, null)).body());
                assertEquals("CONFIRMED", confirmedSettle.getJsonObject("settlement").getString("status"));

                // =================================================================
                // Scenario 4: Withdrawals, concurrency, PAYOUT_FAILED hold lock & retry
                // =================================================================
                // 4.1 Free withdrawal -> hold -> merchant cancel -> frozen returns to 0
                JsonObject wdCancelReq = new JsonObject()
                        .put("idempotencyKey", "wd-cancel-1")
                        .put("amountCents", 5_000);
                JsonObject wd1 = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/merchant/withdrawals", finToken, wdCancelReq)).body());
                CONTRACT.validateResponse(OPS.get("mallMerchantApplyWithdrawal"), wd1);
                String wd1No = wd1.getJsonObject("withdrawal").getString("withdrawalNo");
                assertEquals(5_000L, accountFrozen(ledgerPool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantAId));

                // Idempotent replay
                JsonObject wd1Replay = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/merchant/withdrawals", finToken, wdCancelReq)).body());
                assertTrue(wd1Replay.getBoolean("idempotentReplay"));
                assertEquals(wd1No, wd1Replay.getJsonObject("withdrawal").getString("withdrawalNo"));

                JsonObject wd1Cancelled = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/merchant/withdrawals/" + wd1No + "/cancel", finToken,
                        new JsonObject().put("remark", "暂不提现"))).body());
                assertEquals("CANCELLED", wd1Cancelled.getJsonObject("withdrawal").getString("status"));
                assertEquals(0L, accountFrozen(ledgerPool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantAId));

                // 4.2 Free withdrawal -> platform reject -> REJECTED, frozen = 0
                JsonObject wd2 = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/merchant/withdrawals", finToken,
                        new JsonObject().put("idempotencyKey", "wd-reject-1").put("amountCents", 5_000))).body());
                String wd2No = wd2.getJsonObject("withdrawal").getString("withdrawalNo");
                assertEquals(5_000L, accountFrozen(ledgerPool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantAId));
                JsonObject wd2Rejected = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/withdrawals/" + wd2No + "/reject", adminToken,
                        new JsonObject().put("remark", "风控驳回"))).body());
                assertEquals("REJECTED", wd2Rejected.getJsonObject("withdrawal").getString("status"));
                assertEquals(0L, accountFrozen(ledgerPool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantAId));

                // 4.3 4-way concurrency anti-overdraw: each requests 10000 (> 18032 / 2) -> strictly 1 wins, 3 fail
                List<HttpResponse<String>> concurrentResps = fireConcurrentWithdrawals(
                        env, finToken, 10_000L, 4);
                long wins = concurrentResps.stream().filter(r -> r.statusCode() == 201).count();
                long conflicts = concurrentResps.stream().filter(r -> r.statusCode() == 409).count();
                assertEquals(1L, wins, "Exactly 1 concurrent withdrawal should win: "
                        + concurrentResps.stream().map(HttpResponse::body).toList());
                assertEquals(3L, conflicts, "Exactly 3 concurrent withdrawals should fail with 409");
                assertEquals(10_000L, accountFrozen(ledgerPool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantAId));

                String winnerWdNo = concurrentResps.stream()
                        .filter(r -> r.statusCode() == 201)
                        .findFirst().orElseThrow()
                        .body();
                String winNo = new JsonObject(winnerWdNo).getJsonObject("withdrawal").getString("withdrawalNo");
                assertStatus(200, send(env, "POST",
                        "/api/v1/mall/merchant/withdrawals/" + winNo + "/cancel", finToken, null));
                assertEquals(0L, accountFrozen(ledgerPool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantAId));

                // 4.4 Merchant B (FAIL_ALWAYS) -> PAYOUT_FAILED keeps hold locked -> manual reject closes FAILED & frees hold
                String merchantBId = onboardApproveAndCreditMerchantB(env, adminToken, memberToken, catId);
                String tokenB = loginMerchant(env, "beta_owner", "BetaPass123!");
                long balB = accountBalance(ledgerPool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantBId);
                assertTrue(balB >= 9_000L);

                JsonObject wdB = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/merchant/withdrawals", tokenB,
                        new JsonObject().put("idempotencyKey", "wd-b-fail-always").put("amountCents", 6_000))).body());
                String wdBNo = wdB.getJsonObject("withdrawal").getString("withdrawalNo");

                JsonObject wdBFailed = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/withdrawals/" + wdBNo + "/approve-payout", adminToken,
                        new JsonObject().put("remark", "尝试打款"))).body());
                assertEquals("PAYOUT_FAILED", wdBFailed.getJsonObject("withdrawal").getString("status"));
                assertEquals(6_000L, accountFrozen(ledgerPool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantBId));

                // Overdraw while PAYOUT_FAILED hold is still locked must fail 409
                assertEquals(409, send(env, "POST", "/api/v1/mall/merchant/withdrawals", tokenB,
                        new JsonObject().put("idempotencyKey", "wd-b-overdraw").put("amountCents", 5_000))
                        .statusCode());

                // Admin confirms failed & closes -> status FAILED, hold released
                JsonObject wdBClosed = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/withdrawals/" + wdBNo + "/reject", adminToken,
                        new JsonObject().put("remark", "核实银行未出款人工关单"))).body());
                assertEquals("FAILED", wdBClosed.getJsonObject("withdrawal").getString("status"));
                assertEquals(0L, accountFrozen(ledgerPool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantBId));

                // 4.5 Merchant A binds Scenario 3's CONFIRMED settlement (FAIL_ONCE -> PAYOUT_FAILED -> retry -> PAID)
                JsonObject wdSettle = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/merchant/withdrawals", finToken,
                        new JsonObject()
                                .put("idempotencyKey", "wd-a-settlement")
                                .put("settlementNo", settlementNo))).body());
                String wdSettleNo = wdSettle.getJsonObject("withdrawal").getString("withdrawalNo");
                assertEquals(expectedBalanceA, wdSettle.getJsonObject("withdrawal").getLong("amountCents"));
                assertEquals(expectedBalanceA,
                        accountFrozen(ledgerPool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantAId));

                // Attempt 1: FAIL_ONCE fails -> PAYOUT_FAILED, hold still locked!
                JsonObject attempt1 = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/withdrawals/" + wdSettleNo + "/approve-payout", adminToken,
                        new JsonObject().put("remark", "首次打款"))).body());
                assertEquals("PAYOUT_FAILED", attempt1.getJsonObject("withdrawal").getString("status"));
                assertEquals(expectedBalanceA,
                        accountFrozen(ledgerPool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantAId));

                // Attempt 2: FAIL_ONCE retry succeeds -> PAID, settlement becomes PAID, payable zeros out
                JsonObject attempt2 = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/withdrawals/" + wdSettleNo + "/approve-payout", adminToken,
                        new JsonObject().put("remark", "重试打款"))).body());
                CONTRACT.validateResponse(OPS.get("mallAdminApproveWithdrawalPayout"), attempt2);
                assertEquals("PAID", attempt2.getJsonObject("withdrawal").getString("status"));
                assertNotNull(attempt2.getJsonObject("withdrawal").getString("gatewayPayoutNo"));
                assertNotNull(attempt2.getJsonObject("withdrawal").getString("payoutLedgerTxId"));

                // Verify settlement is now PAID
                JsonObject settledList = new JsonObject(assertStatus(200, send(env, "GET",
                        "/api/v1/mall/admin/settlements?merchantId=" + merchantAId, adminToken, null)).body());
                assertEquals("PAID", settledList.getJsonArray("items").getJsonObject(0)
                        .getJsonObject("settlement").getString("status"));

                // Verify ledger zeroing & global reconciliation
                assertEquals(0L, accountBalance(ledgerPool,
                        "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantAId));
                assertEquals(0L, accountFrozen(ledgerPool,
                        "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantAId));
                assertEquals(-expectedBalanceA, accountBalance(ledgerPool, "MALL:PLATFORM_PAYOUT_CLEARING:1"));
                ReconcileReport finalReport = await(
                        new LedgerFacade(ledgerPool).reconciliation().reconcile("mall-default"));
                assertTrue(finalReport.balanced(), "Final ledger reconciliation must be balanced");
            } finally {
                await(ledgerPool.close());
            }
        }
    }

    @Test
    void afterSaleInsufficientBalanceHoldRollbackMerchantQueriesAndRetryRefundRecovery(@TempDir Path tempDir)
            throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        try (var env = new TestEnvironment(tempDir.resolve("hotfix-as-hold"))) {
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
                    "APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET,
                    "APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_JWT_SECRET", "merchant-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", CRYPTO_KEY,
                    "APP_MODULE_MALL_BCRYPT_COST", "4"));
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String catId = createCategory(env, adminToken, "CAT_HF", "Hotfix分类");
            String memberToken = registerAndLoginMember(env, "13900139001", "Hotfix买家");

            // Onboard Merchant A (for cross-merchant isolation check) and Merchant B (500 bps, normal bank payout)
            String appNoA = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/b2b2c/onboarding/applications", null,
                    new JsonObject()
                            .put("idempotencyKey", "hf-app-a")
                            .put("merchantCode", "MCH_HF_A")
                            .put("merchantName", "甲店")
                            .put("businessLicenseNo", "LIC-HF-A")
                            .put("contactName", "甲老板")
                            .put("contactMobile", "13800001111")
                            .put("settlementBankName", "招商银行")
                            .put("settlementBankAccountHolder", "正常清算户甲")
                            .put("settlementBankAccountNo", "6222021111222233334")
                            .put("ownerUsername", "hf_alpha_owner")
                            .put("ownerPassword", "AlphaPass123!")
                            .put("requestedCommissionBps", 500))).body())
                    .getJsonObject("application").getString("applicationNo");
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/merchants/applications/" + appNoA + "/review", adminToken,
                    new JsonObject().put("decision", "APPROVE")));
            String tokenA = loginMerchant(env, "hf_alpha_owner", "AlphaPass123!");

            String appNoB = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/b2b2c/onboarding/applications", null,
                    new JsonObject()
                            .put("idempotencyKey", "hf-app-b")
                            .put("merchantCode", "MCH_HF_B")
                            .put("merchantName", "乙店")
                            .put("businessLicenseNo", "LIC-HF-B")
                            .put("contactName", "乙老板")
                            .put("contactMobile", "13800002222")
                            .put("settlementBankName", "工商银行")
                            .put("settlementBankAccountHolder", "正常清算户乙")
                            .put("settlementBankAccountNo", "6222081111222233335")
                            .put("ownerUsername", "hf_beta_owner")
                            .put("ownerPassword", "BetaPass123!")
                            .put("requestedCommissionBps", 500))).body())
                    .getJsonObject("application").getString("applicationNo");
            String merchantBId = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/merchants/applications/" + appNoB + "/review", adminToken,
                    new JsonObject().put("decision", "APPROVE"))).body())
                    .getString("approvedMerchantId");
            String tokenB = loginMerchant(env, "hf_beta_owner", "BetaPass123!");

            // Create FINANCE operator for Merchant B
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/operators", tokenB,
                    new JsonObject()
                            .put("username", "hf_beta_fin")
                            .put("password", "BetaFin123!")
                            .put("displayName", "乙店财务")
                            .put("mobile", "13800003333")
                            .put("roleCode", "FINANCE")));
            String tokenBFin = loginMerchant(env, "hf_beta_fin", "BetaFin123!");

            // Merchant B creates SKU (15000 cents = 150 yuan)
            JsonObject spuB = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/spus", tokenB,
                    new JsonObject()
                            .put("spuCode", "SPU-HF-150")
                            .put("categoryId", catId)
                            .put("title", "150元实测复现商品")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(new JsonObject()
                                    .put("skuCode", "SKU-HF-150")
                                    .put("skuName", "标准装")
                                    .put("spec", new JsonObject().put("v", "1"))
                                    .put("salePriceCents", 15_000)
                                    .put("initialStock", 10))))).body());
            String spuBId = spuB.getJsonObject("spu").getString("id");
            String skuBId = spuB.getJsonArray("skus").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuBId + "/publish", tokenB, null));
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuBId + "/audit", adminToken,
                    new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));

            // 1. Order 1: 15000 cents, 500 bps commission = 750, Merchant B gets 14250
            JsonObject placed1 = placeAndPayGatewayOrder(env, memberToken, skuBId, 1, null, "hf-ord-1");
            String orderNo1 = placed1.getJsonArray("orders").getJsonObject(0).getJsonObject("order").getString("orderNo");
            String itemId1 = placed1.getJsonArray("orders").getJsonObject(0)
                    .getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/orders/" + orderNo1 + "/shipments", tokenB,
                    new JsonObject()
                            .put("carrierCode", "SF")
                            .put("carrierName", "顺丰")
                            .put("trackingNo", "SF-HF-1")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", itemId1).put("quantity", 1)))));
            assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + orderNo1 + "/complete", memberToken, null));

            // 2. Merchant B withdraws 10000 cents and admin pays out -> PAID; remaining balance = 4250
            JsonObject wdResp = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/withdrawals", tokenBFin,
                    new JsonObject().put("idempotencyKey", "hf-wd-10000").put("amountCents", 10_000))).body());
            String wdNo = wdResp.getJsonObject("withdrawal").getString("withdrawalNo");
            JsonObject paidWd = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/withdrawals/" + wdNo + "/approve-payout", adminToken,
                    new JsonObject().put("remark", "放款100元"))).body());
            assertEquals("PAID", paidWd.getJsonObject("withdrawal").getString("status"));

            Pool verifyPool = MySqlPools.create(env.vertx, cfg.database());
            try {
                String mchAccountCode = "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantBId;
                assertEquals(4250L, accountBalance(verifyPool, mchAccountCode));
                assertEquals(0L, accountFrozen(verifyPool, mchAccountCode));

                // 3. Buyer applies full refund 15000 cents (requires clawback 14250)
                JsonObject asApply1 = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/after-sales", memberToken,
                        new JsonObject()
                                .put("idempotencyKey", "hf-as-1")
                                .put("orderNo", orderNo1)
                                .put("afterSaleType", "REFUND_ONLY")
                                .put("reasonCode", "DONT_WANT")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", itemId1).put("quantity", 1))))).body());
                String asNo1 = asApply1.getJsonObject("afterSale").getString("afterSaleNo");
                assertEquals("MERCHANT_REVIEWING", asApply1.getJsonObject("afterSale").getString("status"));

                // 4. Merchant B lists & gets after-sale; Merchant A cannot see it; FINANCE gets 403
                JsonObject mchList = new JsonObject(assertStatus(200, send(env, "GET",
                        "/api/v1/mall/merchant/after-sales?status=MERCHANT_REVIEWING&orderNo=" + orderNo1,
                        tokenB, null)).body());
                CONTRACT.validateResponse(OPS.get("mallMerchantListAfterSales"), mchList);
                assertEquals(1, mchList.getJsonArray("items").size());
                assertEquals(asNo1, mchList.getJsonArray("items").getJsonObject(0).getString("afterSaleNo"));

                JsonObject mchDetail = new JsonObject(assertStatus(200, send(env, "GET",
                        "/api/v1/mall/merchant/after-sales/" + asNo1, tokenB, null)).body());
                CONTRACT.validateResponse(OPS.get("mallMerchantGetAfterSale"), mchDetail);
                assertEquals(asNo1, mchDetail.getJsonObject("afterSale").getString("afterSaleNo"));

                // Cross-merchant isolation (Merchant A)
                JsonObject mchAList = new JsonObject(assertStatus(200, send(env, "GET",
                        "/api/v1/mall/merchant/after-sales", tokenA, null)).body());
                assertEquals(0, mchAList.getJsonArray("items").size());
                assertStatus(403, send(env, "GET", "/api/v1/mall/merchant/after-sales/" + asNo1, tokenA, null));

                // FINANCE role forbidden (403)
                assertStatus(403, send(env, "GET", "/api/v1/mall/merchant/after-sales", tokenBFin, null));
                assertStatus(403, send(env, "GET", "/api/v1/mall/merchant/after-sales/" + asNo1, tokenBFin, null));
                assertStatus(403, send(env, "POST",
                        "/api/v1/mall/merchant/after-sales/" + asNo1 + "/retry-refund", tokenBFin, null));

                // 5. Merchant B approves -> 409 INSUFFICIENT_BALANCE, stays MERCHANT_REVIEWING, balance=4250, frozen=0
                HttpResponse<String> failApprove = assertStatus(409, send(env, "POST",
                        "/api/v1/mall/merchant/after-sales/" + asNo1 + "/review", tokenB,
                        new JsonObject().put("decision", "APPROVE").put("remark", "尝试同意退款")));
                JsonObject failJson = new JsonObject(failApprove.body());
                assertEquals("MALL_INSUFFICIENT_BALANCE", failJson.getString("errorCode"));
                assertTrue(failJson.getString("message").contains("4250"), failJson.encode());
                assertTrue(failJson.getString("message").contains("14250"), failJson.encode());

                assertEquals("MERCHANT_REVIEWING", queryString(verifyPool,
                        "SELECT status FROM mall_after_sale WHERE after_sale_no = ?", asNo1));
                assertEquals(4250L, accountBalance(verifyPool, mchAccountCode));
                assertEquals(0L, accountFrozen(verifyPool, mchAccountCode));

                // 6. Complete Order 2 (15000 -> +14250 => balance 18500), then approve same asNo1 -> REFUNDED
                JsonObject placed2 = placeAndPayGatewayOrder(env, memberToken, skuBId, 1, null, "hf-ord-2");
                String orderNo2 = placed2.getJsonArray("orders").getJsonObject(0).getJsonObject("order")
                        .getString("orderNo");
                String itemId2 = placed2.getJsonArray("orders").getJsonObject(0)
                        .getJsonArray("items").getJsonObject(0).getString("id");
                assertStatus(201, send(env, "POST",
                        "/api/v1/mall/merchant/orders/" + orderNo2 + "/shipments", tokenB,
                        new JsonObject()
                                .put("carrierCode", "SF")
                                .put("carrierName", "顺丰")
                                .put("trackingNo", "SF-HF-2")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", itemId2).put("quantity", 1)))));
                assertStatus(200, send(env, "POST",
                        "/api/v1/mall/orders/" + orderNo2 + "/complete", memberToken, null));
                assertEquals(18_500L, accountBalance(verifyPool, mchAccountCode));

                JsonObject okApprove = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/merchant/after-sales/" + asNo1 + "/review", tokenB,
                        new JsonObject().put("decision", "APPROVE").put("remark", "余额补足后同意"))).body());
                CONTRACT.validateResponse(OPS.get("mallMerchantReviewAfterSale"), okApprove);
                assertEquals("REFUNDED", okApprove.getJsonObject("afterSale").getString("status"));
                assertEquals(750L, okApprove.getJsonObject("afterSale").getLong("refundCommissionCents"));
                assertEquals(4250L, accountBalance(verifyPool, mchAccountCode));
                assertEquals(0L, accountFrozen(verifyPool, mchAccountCode));

                // 7. Verify REFUNDING retry-refund recovery path (both insufficient balance guard & recovery to REFUNDED)
                JsonObject asApply2 = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/after-sales", memberToken,
                        new JsonObject()
                                .put("idempotencyKey", "hf-as-2")
                                .put("orderNo", orderNo2)
                                .put("afterSaleType", "REFUND_ONLY")
                                .put("reasonCode", "RETRY_TEST")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", itemId2).put("quantity", 1))))).body());
                String asNo2 = asApply2.getJsonObject("afterSale").getString("afterSaleNo");

                // Simulate interrupted REFUNDING state (before hold or during stage 2)
                await(verifyPool.preparedQuery(
                                "UPDATE mall_after_sale SET status = 'REFUNDING', refund_no = ? WHERE after_sale_no = ?")
                        .execute(Tuple.of("RF" + asNo2, asNo2)));

                // Retry when balance=4250 < 14250 -> 409 and remains REFUNDING
                assertStatus(409, send(env, "POST",
                        "/api/v1/mall/merchant/after-sales/" + asNo2 + "/retry-refund", tokenB, null));
                assertEquals("REFUNDING", queryString(verifyPool,
                        "SELECT status FROM mall_after_sale WHERE after_sale_no = ?", asNo2));

                // Complete Order 3 -> balance=18500, then merchant retry-refund succeeds -> REFUNDED
                JsonObject placed3 = placeAndPayGatewayOrder(env, memberToken, skuBId, 1, null, "hf-ord-3");
                String orderNo3 = placed3.getJsonArray("orders").getJsonObject(0).getJsonObject("order")
                        .getString("orderNo");
                String itemId3 = placed3.getJsonArray("orders").getJsonObject(0)
                        .getJsonArray("items").getJsonObject(0).getString("id");
                assertStatus(201, send(env, "POST",
                        "/api/v1/mall/merchant/orders/" + orderNo3 + "/shipments", tokenB,
                        new JsonObject()
                                .put("carrierCode", "SF")
                                .put("carrierName", "顺丰")
                                .put("trackingNo", "SF-HF-3")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", itemId3).put("quantity", 1)))));
                assertStatus(200, send(env, "POST",
                        "/api/v1/mall/orders/" + orderNo3 + "/complete", memberToken, null));

                JsonObject retryOk = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/merchant/after-sales/" + asNo2 + "/retry-refund", tokenB, null)).body());
                CONTRACT.validateResponse(OPS.get("mallMerchantRetryAfterSaleRefund"), retryOk);
                assertEquals("REFUNDED", retryOk.getJsonObject("afterSale").getString("status"));
                assertEquals(4250L, accountBalance(verifyPool, mchAccountCode));
                assertEquals(0L, accountFrozen(verifyPool, mchAccountCode));

                // Admin retry-refund on already-REFUNDED -> idempotent 200
                JsonObject adminRetryIdem = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/after-sales/" + asNo2 + "/retry-refund", adminToken, null)).body());
                CONTRACT.validateResponse(OPS.get("mallAdminRetryAfterSaleRefund"), adminRetryIdem);
                assertEquals("REFUNDED", adminRetryIdem.getJsonObject("afterSale").getString("status"));
                assertTrue(adminRetryIdem.getBoolean("idempotentReplay"));

                ReconcileReport finalReport = await(
                        new LedgerFacade(verifyPool).reconciliation().reconcile("mall-default"));
                assertTrue(finalReport.balanced(), "Ledger reconciliation must be balanced after all operations");
            } finally {
                await(verifyPool.close());
            }
        }
    }

    @Test
    void platformArbitrationAdvanceAutoOffsetWithdrawalBlockAndOfflineRepayClosedLoop(@TempDir Path tempDir)
            throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        try (var env = new TestEnvironment(tempDir.resolve("clawback-advance"))) {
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
                    "APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET,
                    "APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_JWT_SECRET", "merchant-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", CRYPTO_KEY,
                    "APP_MODULE_MALL_BCRYPT_COST", "4"));
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String catId = createCategory(env, adminToken, "CAT_ADV", "垫付抵扣类目");
            String memberToken = registerAndLoginMember(env, "13700137001", "垫付实测买家");

            // Onboard Merchant A (500 bps) with OWNER, OPERATOR, FINANCE
            String appNoA = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/b2b2c/onboarding/applications", null,
                    new JsonObject()
                            .put("idempotencyKey", "adv-app-a")
                            .put("merchantCode", "MCH_ADV_A")
                            .put("merchantName", "垫付测试甲店")
                            .put("businessLicenseNo", "LIC-ADV-A")
                            .put("contactName", "甲老板")
                            .put("contactMobile", "13811110001")
                            .put("settlementBankName", "招商银行")
                            .put("settlementBankAccountHolder", "正常户甲")
                            .put("settlementBankAccountNo", "6222021000100010001")
                            .put("ownerUsername", "adv_alpha_owner")
                            .put("ownerPassword", "AlphaPass123!")
                            .put("requestedCommissionBps", 500))).body())
                    .getJsonObject("application").getString("applicationNo");
            String merchantAId = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/merchants/applications/" + appNoA + "/review", adminToken,
                    new JsonObject().put("decision", "APPROVE"))).body())
                    .getString("approvedMerchantId");
            String tokenAOwner = loginMerchant(env, "adv_alpha_owner", "AlphaPass123!");

            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/operators", tokenAOwner,
                    new JsonObject().put("username", "adv_alpha_op").put("password", "OpPass123!")
                            .put("displayName", "甲运营").put("roleCode", "OPERATOR")));
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/operators", tokenAOwner,
                    new JsonObject().put("username", "adv_alpha_fin").put("password", "FinPass123!")
                            .put("displayName", "甲财务").put("roleCode", "FINANCE")));
            String tokenAOp = loginMerchant(env, "adv_alpha_op", "OpPass123!");
            String tokenAFin = loginMerchant(env, "adv_alpha_fin", "FinPass123!");

            // Create two SKUs for Merchant A: 15000 cents and 6000 cents
            JsonObject spuA = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/spus", tokenAOwner,
                    new JsonObject()
                            .put("spuCode", "SPU-ADV-A")
                            .put("categoryId", catId)
                            .put("title", "垫付测试商品")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray()
                                    .add(new JsonObject()
                                            .put("skuCode", "SKU-ADV-150")
                                            .put("skuName", "150元档")
                                            .put("spec", new JsonObject().put("tier", "150"))
                                            .put("salePriceCents", 15_000)
                                            .put("initialStock", 10))
                                    .add(new JsonObject()
                                            .put("skuCode", "SKU-ADV-60")
                                            .put("skuName", "60元档")
                                            .put("spec", new JsonObject().put("tier", "60"))
                                            .put("salePriceCents", 6_000)
                                            .put("initialStock", 10))))).body());
            String spuAId = spuA.getJsonObject("spu").getString("id");
            String skuA150Id = spuA.getJsonArray("skus").getJsonObject(0).getString("id");
            String skuA60Id = spuA.getJsonArray("skus").getJsonObject(1).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuAId + "/publish",
                    tokenAOwner, null));
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuAId + "/audit", adminToken,
                    new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));

            // 1. Order 1 (15000, 500 bps comm=750, net=14250) -> withdraw 10000 PAID (remain 4250)
            Instant t0 = Instant.now().minus(1, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS);
            JsonObject placed1 = placeAndPayGatewayOrder(env, memberToken, skuA150Id, 1, null, "adv-ord-1");
            String orderNo1 = placed1.getJsonArray("orders").getJsonObject(0).getJsonObject("order").getString("orderNo");
            String itemId1 = placed1.getJsonArray("orders").getJsonObject(0).getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + orderNo1 + "/shipments", tokenAOwner,
                    new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰").put("trackingNo", "SF-ADV-1")
                            .put("items", new JsonArray().add(new JsonObject().put("orderItemId", itemId1).put("quantity", 1)))));
            assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + orderNo1 + "/complete", memberToken, null));

            // Generate Settlement 1 for Order 1 (so Settlement 2 later has negative net amount!)
            Instant t1 = Instant.now().plus(1, ChronoUnit.SECONDS).truncatedTo(ChronoUnit.MILLIS);
            Thread.sleep(1100);
            JsonObject stl1 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/settlements/generate", adminToken,
                    new JsonObject().put("merchantId", merchantAId)
                            .put("periodStart", t0.toString()).put("periodEnd", t1.toString()))).body());
            assertEquals(14_250L, stl1.getJsonObject("settlement").getLong("netSettlementCents"));

            JsonObject wd1 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/withdrawals", tokenAFin,
                    new JsonObject().put("idempotencyKey", "adv-wd-10000").put("amountCents", 10_000))).body());
            String wd1No = wd1.getJsonObject("withdrawal").getString("withdrawalNo");
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/withdrawals/" + wd1No + "/approve-payout",
                    adminToken, new JsonObject().put("remark", "先期打款100元")));

            Pool verifyPool = MySqlPools.create(env.vertx, cfg.database());
            try {
                String payableCodeA = "MALL:MERCHANT_SETTLEMENT_PAYABLE:" + merchantAId;
                String receivableCodeA = "MALL:MERCHANT_CLAWBACK_RECEIVABLE:" + merchantAId;
                assertEquals(4250L, accountBalance(verifyPool, payableCodeA));

                // 2. Buyer applies full refund 15000 -> merchant APPROVE returns 409 MALL_INSUFFICIENT_BALANCE
                JsonObject as1 = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/after-sales", memberToken,
                        new JsonObject().put("idempotencyKey", "adv-as-1").put("orderNo", orderNo1)
                                .put("afterSaleType", "REFUND_ONLY").put("reasonCode", "DEFECT")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", itemId1).put("quantity", 1))))).body());
                String asNo1 = as1.getJsonObject("afterSale").getString("afterSaleNo");

                HttpResponse<String> mchFail = assertStatus(409, send(env, "POST",
                        "/api/v1/mall/merchant/after-sales/" + asNo1 + "/review", tokenAOp,
                        new JsonObject().put("decision", "APPROVE").put("remark", "余额不足尝试同意")));
                assertEquals("MALL_INSUFFICIENT_BALANCE", new JsonObject(mchFail.body()).getString("errorCode"));
                assertEquals("MERCHANT_REVIEWING", queryString(verifyPool,
                        "SELECT status FROM mall_after_sale WHERE after_sale_no = ?", asNo1));

                // 3. Merchant rejects -> buyer escalates -> Platform arbitrates APPROVE (advance 10000)
                assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/after-sales/" + asNo1 + "/review",
                        tokenAOp, new JsonObject().put("decision", "REJECT").put("remark", "商户驳回")));
                assertStatus(200, send(env, "POST", "/api/v1/mall/after-sales/" + asNo1 + "/escalate",
                        memberToken, new JsonObject().put("reason", "申请平台仲裁")));

                JsonObject arbOk = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/after-sales/" + asNo1 + "/arbitrate", adminToken,
                        new JsonObject().put("decision", "APPROVE").put("remark", "平台裁定先行垫付退款"))).body());
                CONTRACT.validateResponse(OPS.get("mallAdminArbitrateAfterSale"), arbOk);
                JsonObject arbAs = arbOk.getJsonObject("afterSale");
                assertEquals("REFUNDED", arbAs.getString("status"));
                assertEquals(4250L, arbAs.getLong("payableDeductCents"));
                assertEquals(10_000L, arbAs.getLong("receivableAdvanceCents"));
                assertTrue(arbAs.getBoolean("receivableAdvanceFlag"));

                assertEquals(0L, accountBalance(verifyPool, payableCodeA));
                assertEquals(0L, accountFrozen(verifyPool, payableCodeA));
                assertEquals(10_000L, accountBalance(verifyPool, receivableCodeA));
                assertEquals(10_000L, queryLong(verifyPool,
                        "SELECT delta_cents FROM mall_merchant_debt_log WHERE merchant_id = ? AND change_type = 'ARBITRATION_ADVANCE'",
                        Long.parseLong(merchantAId)));
                assertTrue(await(new LedgerFacade(verifyPool).reconciliation().reconcile("mall-default")).balanced());

                // 4. FINANCE queries GET /api/v1/mall/merchant/debt -> 10000; OPERATOR -> 403; withdrawal -> 409 MALL_MERCHANT_DEBT_OUTSTANDING
                assertEquals(403, send(env, "GET", "/api/v1/mall/merchant/debt", tokenAOp, null).statusCode());
                JsonObject debt1 = new JsonObject(assertStatus(200, send(env, "GET",
                        "/api/v1/mall/merchant/debt", tokenAFin, null)).body());
                CONTRACT.validateResponse(OPS.get("mallMerchantGetDebt"), debt1);
                assertEquals(10_000L, debt1.getLong("debtBalanceCents"));

                HttpResponse<String> wdBlocked1 = assertStatus(409, send(env, "POST",
                        "/api/v1/mall/merchant/withdrawals", tokenAFin,
                        new JsonObject().put("idempotencyKey", "adv-wd-block-1").put("amountCents", 100)));
                assertEquals("MALL_MERCHANT_DEBT_OUTSTANDING", new JsonObject(wdBlocked1.body()).getString("errorCode"));
                assertTrue(wdBlocked1.body().contains("10000"), wdBlocked1.body());

                // 5. Order 2 (6000, comm=300, net=5700) complete -> auto-offset 5700 -> Receivable=4300, Payable=0
                JsonObject placed2 = placeAndPayGatewayOrder(env, memberToken, skuA60Id, 1, null, "adv-ord-2");
                String orderNo2 = placed2.getJsonArray("orders").getJsonObject(0).getJsonObject("order").getString("orderNo");
                String itemId2 = placed2.getJsonArray("orders").getJsonObject(0).getJsonArray("items").getJsonObject(0).getString("id");
                assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + orderNo2 + "/shipments", tokenAOwner,
                        new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰").put("trackingNo", "SF-ADV-2")
                                .put("items", new JsonArray().add(new JsonObject().put("orderItemId", itemId2).put("quantity", 1)))));
                assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + orderNo2 + "/complete", memberToken, null));

                assertEquals(0L, accountBalance(verifyPool, payableCodeA));
                assertEquals(4300L, accountBalance(verifyPool, receivableCodeA));
                assertEquals(-5700L, queryLong(verifyPool,
                        "SELECT delta_cents FROM mall_merchant_debt_log WHERE merchant_id = ? AND ref_no = ? AND change_type = 'SETTLEMENT_AUTO_OFFSET'",
                        Long.parseLong(merchantAId), orderNo2));

                // Generate Settlement 2 covering AfterSale 1 (-14250) + Order 2 (+5700) => net = -8550!
                Instant t2 = Instant.now().plus(1, ChronoUnit.SECONDS).truncatedTo(ChronoUnit.MILLIS);
                Thread.sleep(1100);
                JsonObject stl2 = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/admin/settlements/generate", adminToken,
                        new JsonObject().put("merchantId", merchantAId)
                                .put("periodStart", t1.toString()).put("periodEnd", t2.toString()))).body());
                CONTRACT.validateResponse(OPS.get("mallAdminGenerateSettlement"), stl2);
                JsonObject stl2Obj = stl2.getJsonObject("settlement");
                assertEquals(-8550L, stl2Obj.getLong("netSettlementCents"));
                assertEquals(10_000L, stl2Obj.getLong("debtAdvanceCents"));
                assertEquals(5700L, stl2Obj.getLong("debtOffsetCents"));
                assertEquals(0L, stl2Obj.getLong("ledgerBalanceSnapshotCents"));
                assertEquals(4300L, stl2Obj.getLong("debtBalanceSnapshotCents"));

                // Still blocked on withdrawal while debt=4300 > 0
                HttpResponse<String> wdBlocked2 = assertStatus(409, send(env, "POST",
                        "/api/v1/mall/merchant/withdrawals", tokenAFin,
                        new JsonObject().put("idempotencyKey", "adv-wd-block-2").put("amountCents", 100)));
                assertEquals("MALL_MERCHANT_DEBT_OUTSTANDING", new JsonObject(wdBlocked2.body()).getString("errorCode"));

                // 6. Branch A: Order 3 (15000, net=14250) complete -> auto-offset 4300 -> Receivable=0, Payable=9950 -> withdraw 5000 succeeds
                JsonObject placed3 = placeAndPayGatewayOrder(env, memberToken, skuA150Id, 1, null, "adv-ord-3");
                String orderNo3 = placed3.getJsonArray("orders").getJsonObject(0).getJsonObject("order").getString("orderNo");
                String itemId3 = placed3.getJsonArray("orders").getJsonObject(0).getJsonArray("items").getJsonObject(0).getString("id");
                assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + orderNo3 + "/shipments", tokenAOwner,
                        new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰").put("trackingNo", "SF-ADV-3")
                                .put("items", new JsonArray().add(new JsonObject().put("orderItemId", itemId3).put("quantity", 1)))));
                assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + orderNo3 + "/complete", memberToken, null));

                assertEquals(0L, accountBalance(verifyPool, receivableCodeA));
                assertEquals(9950L, accountBalance(verifyPool, payableCodeA));

                JsonObject wdUnlocked = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/merchant/withdrawals", tokenAFin,
                        new JsonObject().put("idempotencyKey", "adv-wd-unlock-5000").put("amountCents", 5000))).body());
                assertEquals("PENDING_APPROVAL", wdUnlocked.getJsonObject("withdrawal").getString("status"));

                // Verify Settlement 3 snapshots after clearing debt
                Thread.sleep(1100);
                Instant t3 = Instant.now().plus(1, ChronoUnit.SECONDS).truncatedTo(ChronoUnit.MILLIS);
                JsonObject stl3 = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/admin/settlements/generate", adminToken,
                        new JsonObject().put("merchantId", merchantAId)
                                .put("periodStart", t2.toString()).put("periodEnd", t3.toString()))).body());
                assertEquals(0L, stl3.getJsonObject("settlement").getLong("debtAdvanceCents"));
                assertEquals(4300L, stl3.getJsonObject("settlement").getLong("debtOffsetCents"));
                assertEquals(9950L, stl3.getJsonObject("settlement").getLong("ledgerBalanceSnapshotCents"));
                assertEquals(0L, stl3.getJsonObject("settlement").getLong("debtBalanceSnapshotCents"));

                // 7. Branch B: Merchant B constructs debt=10000 -> offline repay over-limit 409, exact 10000 -> 0, idempotent replay
                String appNoB = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/b2b2c/onboarding/applications", null,
                        new JsonObject()
                                .put("idempotencyKey", "adv-app-b")
                                .put("merchantCode", "MCH_ADV_B")
                                .put("merchantName", "垫付测试乙店")
                                .put("businessLicenseNo", "LIC-ADV-B")
                                .put("contactName", "乙老板")
                                .put("contactMobile", "13822220002")
                                .put("settlementBankName", "工商银行")
                                .put("settlementBankAccountHolder", "正常户乙")
                                .put("settlementBankAccountNo", "6222082000200020002")
                                .put("ownerUsername", "adv_beta_owner")
                                .put("ownerPassword", "BetaPass123!")
                                .put("requestedCommissionBps", 500))).body())
                        .getJsonObject("application").getString("applicationNo");
                String merchantBId = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/merchants/applications/" + appNoB + "/review", adminToken,
                        new JsonObject().put("decision", "APPROVE"))).body())
                        .getString("approvedMerchantId");
                String tokenB = loginMerchant(env, "adv_beta_owner", "BetaPass123!");

                JsonObject spuB = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/merchant/spus", tokenB,
                        new JsonObject()
                                .put("spuCode", "SPU-ADV-B")
                                .put("categoryId", catId)
                                .put("title", "乙店垫付商品")
                                .put("itemType", "PHYSICAL")
                                .put("skus", new JsonArray().add(new JsonObject()
                                        .put("skuCode", "SKU-ADV-B-150")
                                        .put("skuName", "150元")
                                        .put("spec", new JsonObject().put("v", "b"))
                                        .put("salePriceCents", 15_000)
                                        .put("initialStock", 5))))).body());
                String spuBId = spuB.getJsonObject("spu").getString("id");
                String skuBId = spuB.getJsonArray("skus").getJsonObject(0).getString("id");
                assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuBId + "/publish", tokenB, null));
                assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuBId + "/audit", adminToken,
                        new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));

                JsonObject placedB1 = placeAndPayGatewayOrder(env, memberToken, skuBId, 1, null, "adv-b-ord-1");
                String ordB1 = placedB1.getJsonArray("orders").getJsonObject(0).getJsonObject("order").getString("orderNo");
                String itemB1 = placedB1.getJsonArray("orders").getJsonObject(0).getJsonArray("items").getJsonObject(0).getString("id");
                assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + ordB1 + "/shipments", tokenB,
                        new JsonObject().put("carrierCode", "YD").put("carrierName", "韵达").put("trackingNo", "YD-ADV-B1")
                                .put("items", new JsonArray().add(new JsonObject().put("orderItemId", itemB1).put("quantity", 1)))));
                assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + ordB1 + "/complete", memberToken, null));

                String wdBNo = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/merchant/withdrawals", tokenB,
                        new JsonObject().put("idempotencyKey", "adv-b-wd-10000").put("amountCents", 10_000))).body())
                        .getJsonObject("withdrawal").getString("withdrawalNo");
                assertStatus(200, send(env, "POST", "/api/v1/mall/admin/withdrawals/" + wdBNo + "/approve-payout",
                        adminToken, new JsonObject().put("remark", "乙店先期打款")));

                String asBNo = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/after-sales", memberToken,
                        new JsonObject().put("idempotencyKey", "adv-b-as-1").put("orderNo", ordB1)
                                .put("afterSaleType", "REFUND_ONLY").put("reasonCode", "DEFECT")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", itemB1).put("quantity", 1))))).body())
                        .getJsonObject("afterSale").getString("afterSaleNo");
                assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/after-sales/" + asBNo + "/review",
                        tokenB, new JsonObject().put("decision", "REJECT").put("remark", "驳回")));
                assertStatus(200, send(env, "POST", "/api/v1/mall/after-sales/" + asBNo + "/escalate",
                        memberToken, new JsonObject().put("reason", "申诉")));
                assertStatus(200, send(env, "POST", "/api/v1/mall/admin/after-sales/" + asBNo + "/arbitrate",
                        adminToken, new JsonObject().put("decision", "APPROVE").put("remark", "仲裁垫付")));

                JsonObject adminDebtB = new JsonObject(assertStatus(200, send(env, "GET",
                        "/api/v1/mall/admin/merchants/" + merchantBId + "/debt", adminToken, null)).body());
                CONTRACT.validateResponse(OPS.get("mallAdminGetMerchantDebt"), adminDebtB);
                assertEquals(10_000L, adminDebtB.getLong("debtBalanceCents"));

                // Exceeding balance -> 409 MALL_MERCHANT_DEBT_REPAY_EXCEEDS_BALANCE
                HttpResponse<String> overRepay = assertStatus(409, send(env, "POST",
                        "/api/v1/mall/admin/merchants/" + merchantBId + "/debt/repay", adminToken,
                        new JsonObject().put("idempotencyKey", "repay-b-over").put("amountCents", 10_001)));
                assertEquals("MALL_MERCHANT_DEBT_REPAY_EXCEEDS_BALANCE",
                        new JsonObject(overRepay.body()).getString("errorCode"));

                // Valid offline repay 10000 -> debt=0, idempotent replay returns idempotentReplay=true
                JsonObject repayReq = new JsonObject()
                        .put("idempotencyKey", "repay-b-full")
                        .put("amountCents", 10_000)
                        .put("remark", "对公线下现金还款");
                JsonObject repayOk = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/merchants/" + merchantBId + "/debt/repay", adminToken, repayReq)).body());
                CONTRACT.validateResponse(OPS.get("mallAdminRepayMerchantDebt"), repayOk);
                assertFalse(repayOk.getBoolean("idempotentReplay"));
                assertEquals(0L, repayOk.getLong("debtBalanceCents"));
                assertEquals("OFFLINE_REPAY", repayOk.getJsonObject("log").getString("changeType"));

                JsonObject repayReplay = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/merchants/" + merchantBId + "/debt/repay", adminToken, repayReq)).body());
                CONTRACT.validateResponse(OPS.get("mallAdminRepayMerchantDebt"), repayReplay);
                assertTrue(repayReplay.getBoolean("idempotentReplay"));
                assertEquals(0L, repayReplay.getLong("debtBalanceCents"));
                assertEquals(0L, accountBalance(verifyPool, "MALL:MERCHANT_CLAWBACK_RECEIVABLE:" + merchantBId));

                ReconcileReport finalReport = await(
                        new LedgerFacade(verifyPool).reconciliation().reconcile("mall-default"));
                assertTrue(finalReport.balanced(), "Final ledger reconciliation must be balanced");
            } finally {
                await(verifyPool.close());
            }
        }
    }

    private String onboardApproveAndCreditMerchantB(TestEnvironment env, String adminToken,
                                                    String memberToken, String catId) throws Exception {
        String appNo = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/b2b2c/onboarding/applications", null,
                new JsonObject()
                        .put("idempotencyKey", "app-idem-merchant-b")
                        .put("merchantCode", "MCH_BETA")
                        .put("merchantName", "贝塔测试店")
                        .put("businessLicenseNo", "LIC-BETA-001")
                        .put("contactName", "李老板")
                        .put("contactMobile", "13833334444")
                        .put("settlementBankName", "工商银行")
                        .put("settlementBankAccountHolder", "FAIL_ALWAYS账户")
                        .put("settlementBankAccountNo", "6222089876543210999")
                        .put("ownerUsername", "beta_owner")
                        .put("ownerPassword", "BetaPass123!")
                        .put("requestedCommissionBps", 500))).body())
                .getJsonObject("application").getString("applicationNo");

        String mBId = new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/admin/merchants/applications/" + appNo + "/review", adminToken,
                new JsonObject().put("decision", "APPROVE"))).body())
                .getString("approvedMerchantId");

        String tokenB = loginMerchant(env, "beta_owner", "BetaPass123!");
        JsonObject spuB = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/merchant/spus", tokenB,
                new JsonObject()
                        .put("spuCode", "SPU-BETA-1")
                        .put("categoryId", catId)
                        .put("title", "贝塔测试商品")
                        .put("itemType", "PHYSICAL")
                        .put("skus", new JsonArray().add(new JsonObject()
                                .put("skuCode", "SKU-BETA-1")
                                .put("skuName", "标准")
                                .put("spec", new JsonObject().put("v", "1"))
                                .put("salePriceCents", 10_000)
                                .put("initialStock", 5))))).body());
        String spuBId = spuB.getJsonObject("spu").getString("id");
        String skuBId = spuB.getJsonArray("skus").getJsonObject(0).getString("id");
        assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuBId + "/publish", tokenB, null));
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuBId + "/audit", adminToken,
                new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));

        JsonObject placed = placeAndPayGatewayOrder(env, memberToken, skuBId, 1, null, "ord-b-1");
        String orderNo = placed.getJsonArray("orders").getJsonObject(0).getJsonObject("order").getString("orderNo");
        String orderItemId = placed.getJsonArray("orders").getJsonObject(0)
                .getJsonArray("items").getJsonObject(0).getString("id");
        assertStatus(201, send(env, "POST",
                "/api/v1/mall/merchant/orders/" + orderNo + "/shipments", tokenB,
                new JsonObject()
                        .put("carrierCode", "YD")
                        .put("carrierName", "韵达")
                        .put("trackingNo", "YD-B-001")
                        .put("items", new JsonArray().add(new JsonObject()
                                .put("orderItemId", orderItemId).put("quantity", 1)))));
        assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + orderNo + "/complete", memberToken, null));
        return mBId;
    }

    private JsonObject placeAndPayGatewayOrder(TestEnvironment env, String memberToken, String skuId,
                                               int qty, String couponNo, String idemKey) throws Exception {
        var req = new JsonObject()
                .put("idempotencyKey", idemKey)
                .put("fromCart", false)
                .put("items", new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", qty)))
                .put("payChannel", MockPaymentGateway.CHANNEL_CODE)
                .put("receiverName", "买家")
                .put("receiverMobile", "13600136001")
                .put("receiverAddress", "杭州市西湖区");
        if (couponNo != null) {
            req.put("couponNo", couponNo);
        }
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

    private List<HttpResponse<String>> fireConcurrentWithdrawals(TestEnvironment env, String finToken,
                                                                 long amountCents, int concurrency) throws Exception {
        var gate = new CountDownLatch(1);
        var exec = Executors.newFixedThreadPool(concurrency);
        var futures = new ArrayList<CompletableFuture<HttpResponse<String>>>(concurrency);
        try {
            for (int i = 0; i < concurrency; i++) {
                String idem = "conc-wd-" + i + "-" + UUID.randomUUID().toString().substring(0, 6);
                futures.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        gate.await(5, TimeUnit.SECONDS);
                        return send(env, "POST", "/api/v1/mall/merchant/withdrawals", finToken,
                                new JsonObject().put("idempotencyKey", idem).put("amountCents", amountCents));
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

    private String loginAdmin(TestEnvironment env) throws Exception {
        HttpResponse<String> resp = assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword)));
        return new JsonObject(resp.body()).getString("accessToken");
    }

    private String loginMerchant(TestEnvironment env, String username, String password) throws Exception {
        HttpResponse<String> resp = assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/auth/login", null,
                new JsonObject().put("username", username).put("password", password)));
        JsonObject json = new JsonObject(resp.body());
        CONTRACT.validateResponse(OPS.get("mallMerchantLogin"), json);
        return json.getString("accessToken");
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

    private static long accountBalance(Pool pool, String accountCode) throws Exception {
        var rows = await(pool.preparedQuery(
                        "SELECT balance FROM ledger_account WHERE ledger_code = 'mall-default' AND account_code = ?")
                .execute(Tuple.of(accountCode)));
        var it = rows.iterator();
        return it.hasNext() ? it.next().getLong(0) : 0L;
    }

    private static long accountFrozen(Pool pool, String accountCode) throws Exception {
        var rows = await(pool.preparedQuery(
                        "SELECT frozen FROM ledger_account WHERE ledger_code = 'mall-default' AND account_code = ?")
                .execute(Tuple.of(accountCode)));
        var it = rows.iterator();
        return it.hasNext() ? it.next().getLong(0) : 0L;
    }

    private static String queryString(Pool pool, String sql, Object... args) throws Exception {
        Row row = await(pool.preparedQuery(sql).execute(Tuple.wrap(args))).iterator().next();
        return row.getString(0);
    }

    private static long queryLong(Pool pool, String sql, Object... args) throws Exception {
        Row row = await(pool.preparedQuery(sql).execute(Tuple.wrap(args))).iterator().next();
        return row.getLong(0);
    }
}
