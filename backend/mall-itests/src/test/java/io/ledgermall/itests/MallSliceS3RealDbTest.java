package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledger.core.LedgerFacade;
import io.ledger.core.command.CreateAccountCommand;
import io.ledger.core.command.EntryCommand;
import io.ledger.core.command.PostTxCommand;
import io.ledger.core.command.RegisterAssetCommand;
import io.ledger.core.model.Account;
import io.ledger.core.model.AccountType;
import io.ledger.core.model.Direction;
import io.ledger.core.model.OverdraftPolicy;
import io.ledger.core.model.ReconcileReport;
import io.ledger.core.model.TxType;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.extension.LedgerGateMallLedgerPort;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Request;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 (MYSQL_POOL_SIZE=2) integration tests for Slice S3:
 * 1) Path A: Store coupon + B2C points deduction stacking, unpaid cancel coupon/points refund
 *    (unexpired -> AVAILABLE, expired -> EXPIRED), partial vs 100% after-sale coupon refund,
 *    concurrent Redis Lua seckill limits/rollback & REDIS_KEY_PREFIX isolation, promo exclusion on seckill,
 *    light ops slots & platform agreements, and multi-tenant isolation on mall_b2c_* tables.
 * 2) Path B: 1 platform coupon (merchant_id=0) + 2 merchant store coupons (merchant_id>0) stacked
 *    cross-merchant checkout, stack conflict rejection, 100% pay-order refund returning all stacked coupons,
 *    merchant seckill creation & exclusion from distribution, two-level distribution (L1 + L2) with
 *    ledger_hold freeze-period refund void, T+0 outbox delayed thaw -> SETTLED, post-thaw refund platform
 *    absorption (no clawback), and zero-discrepancy ledger reconciliation.
 */
final class MallSliceS3RealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-s3-payment-hmac-secret-32b";
    private static final String CRYPTO_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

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
    void pathAPointsCouponStackingSafeRefundSeckillOpsAndTenantIsolation(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");

        try (var env = new TestEnvironment(tempDir.resolve("s3-path-a"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2c", b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            String redisPrefix = "it_s3_a_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + ":";
            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET);
            settings.put("APP_MODULE_MALL_JWT_SECRET", "it-mall-s3-member-jwt-secret-key-32bytes");
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");
            settings.put("APP_MODULE_MALL_ORDER_AUTO_CONFIRM_SECONDS", "60");
            settings.put("APP_MODULE_MALL_AFTER_SALE_AUTO_TIMEOUT_SECONDS", "60");
            settings.put("APP_MODULE_MALL_AUTO_REVIEW_SECONDS", "60");
            settings.put("REDIS_KEY_PREFIX", redisPrefix);

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env, null);
            String memberAToken = registerAndLoginMember(env, null, "13900139901", "S3A买家A");
            String memberBToken = registerAndLoginMember(env, null, "13900139902", "S3A买家B");
            long memberAId = getMyMemberId(env, null, memberAToken);
            long memberBId = getMyMemberId(env, null, memberBToken);
            fundMemberBalance(env, memberAId, 100_000L);
            fundMemberBalance(env, memberBId, 100_000L);

            // Grant 300 B2C loyalty points to Member A
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/b2c/members/" + memberAId + "/points/adjust", adminToken,
                    new JsonObject()
                            .put("idempotencyKey", "pts-grant-" + memberAId)
                            .put("deltaPoints", 300L)
                            .put("remark", "S3测试赠积分")));

            // Create category & self-operated SPU/SKU (5,000 cents each)
            String catId = createCategory(env, adminToken, 0L, "S3_AUDIO", "S3音箱");
            JsonObject spuRes = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/admin/spus", adminToken, new JsonObject()
                            .put("spuCode", "SPU-S3-A1")
                            .put("categoryId", catId)
                            .put("title", "S3高保真桌面音箱")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(new JsonObject()
                                    .put("skuCode", "SKU-S3-A1")
                                    .put("skuName", "标准黑")
                                    .put("spec", new JsonObject().put("颜色", "黑"))
                                    .put("salePriceCents", 5000L)
                                    .put("initialStock", 30L))))).body());
            String spuId = spuRes.getJsonObject("spu").getString("id");
            String skuId = spuRes.getJsonArray("skus").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish", adminToken, null));

            // Create 2 self-operated coupons: one unexpired, one we will expire mid-flow
            Instant now = Instant.now();
            String cTpl1 = createCouponTemplate(env, adminToken, null, "S3A_C1", "S3自营满减1",
                    "PLATFORM", 10_000, 5000L, 1000L, now.plus(7, ChronoUnit.DAYS));
            String cTpl2 = createCouponTemplate(env, adminToken, null, "S3A_C2", "S3自营满减2",
                    "MERCHANT", 0, 5000L, 500L, now.plus(7, ChronoUnit.DAYS));
            String couponNo1 = claimCoupon(env, memberAToken, cTpl1);
            String couponNo2 = claimCoupon(env, memberAToken, cTpl2);

            // 1a) Preview coupon + points stacking (10,000 - 1,000 coupon - 200 points = 8,800)
            JsonObject preview = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/orders/preview", memberAToken, new JsonObject()
                            .put("couponNos", new JsonArray().add(couponNo1))
                            .put("pointsToUse", 200)
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", 2))))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallPreviewOrder"), preview);
            assertEquals(10_000L, preview.getLong("goodsAmountCents"));
            assertEquals(1_200L, preview.getLong("totalDiscountCents"));
            assertEquals(200L, preview.getLong("pointsUsed"));
            assertEquals(200L, preview.getLong("pointsDiscountCents"));
            assertEquals(8_800L, preview.getLong("payAmountCents"));

            // 1b) Place unpaid order with couponNo1 + 200 points -> cancel unpaid -> coupon returns AVAILABLE & points refunded!
            JsonObject cancelPlace = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/orders", memberAToken, new JsonObject()
                            .put("idempotencyKey", "s3a-cancel-1")
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("couponNos", new JsonArray().add(couponNo1))
                            .put("pointsToUse", 200)
                            .put("receiverName", "买家A")
                            .put("receiverMobile", "13900139901")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", 2))))).body());
            String cancelPayOrderNo = cancelPlace.getJsonObject("payOrder").getString("payOrderNo");
            assertEquals("LOCKED", queryString(env,
                    "SELECT status FROM mall_user_coupon WHERE coupon_no = ?", couponNo1));
            assertEquals(100L, getAvailablePoints(env, memberAToken));

            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + cancelPayOrderNo + "/cancel",
                    memberAToken, null));
            assertEquals("AVAILABLE", queryString(env,
                    "SELECT status FROM mall_user_coupon WHERE coupon_no = ?", couponNo1));
            assertEquals(300L, getAvailablePoints(env, memberAToken));

            // 1c) Place unpaid order with couponNo2, expire valid_to in DB, then cancel -> MUST transition to EXPIRED!
            JsonObject expCancelPlace = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/orders", memberAToken, new JsonObject()
                            .put("idempotencyKey", "s3a-cancel-exp-2")
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("couponNos", new JsonArray().add(couponNo2))
                            .put("receiverName", "买家A")
                            .put("receiverMobile", "13900139901")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", 2))))).body());
            await(env.setup.preparedQuery(
                    "UPDATE mall_user_coupon SET valid_to = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 MINUTE) WHERE coupon_no = ?")
                    .execute(Tuple.of(couponNo2)));
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/pay-orders/" + expCancelPlace.getJsonObject("payOrder").getString("payOrderNo") + "/cancel",
                    memberAToken, null));
            assertEquals("EXPIRED", queryString(env,
                    "SELECT status FROM mall_user_coupon WHERE coupon_no = ?", couponNo2));

            // 1d) Place paid order with couponNo1 + 200 points (qty=2, paid=8,800), partial 50% refund keeps coupon USED,
            //     100% refund (remaining 50%) returns unexpired couponNo1 to AVAILABLE and refunds all 200 points!
            JsonObject paidPlace = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/orders", memberAToken, new JsonObject()
                            .put("idempotencyKey", "s3a-paid-fullref")
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("couponNos", new JsonArray().add(couponNo1))
                            .put("pointsToUse", 200)
                            .put("receiverName", "买家A")
                            .put("receiverMobile", "13900139901")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", 2))))).body());
            String paidPayOrderNo = paidPlace.getJsonObject("payOrder").getString("payOrderNo");
            JsonObject ordJson = paidPlace.getJsonArray("orders").getJsonObject(0);
            String orderNo = ordJson.getJsonObject("order").getString("orderNo");
            String orderItemId = ordJson.getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + paidPayOrderNo + "/pay-balance",
                    memberAToken, null));
            assertEquals("USED", queryString(env,
                    "SELECT status FROM mall_user_coupon WHERE coupon_no = ?", couponNo1));

            // Ship & Complete
            assertStatus(201, send(env, "POST", "/api/v1/mall/admin/orders/" + orderNo + "/shipments", adminToken,
                    new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰").put("trackingNo", "SF-S3-1")
                            .put("items", new JsonArray().add(new JsonObject().put("orderItemId", orderItemId).put("quantity", 2)))));
            assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + orderNo + "/complete", memberAToken, null));

            // Partial 50% refund (qty=1) -> couponNo1 remains USED
            applyAndApproveRefund(env, adminToken, memberAToken, orderNo, orderItemId, 1, "s3a-ref-part1");
            assertEquals("USED", queryString(env,
                    "SELECT status FROM mall_user_coupon WHERE coupon_no = ?", couponNo1));

            // Remaining 50% refund (qty=1) -> 100% of pay_order refunded -> couponNo1 returns AVAILABLE & 200 points back!
            applyAndApproveRefund(env, adminToken, memberAToken, orderNo, orderItemId, 1, "s3a-ref-part2");
            assertEquals("AVAILABLE", queryString(env,
                    "SELECT status FROM mall_user_coupon WHERE coupon_no = ?", couponNo1));
            assertEquals(300L, getAvailablePoints(env, memberAToken));

            // 2) Seckill activity: concurrency stock guard, onceLimit/userTotalLimit, unpaid rollback, promo rejection
            JsonObject secAct = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/admin/seckill/activities", adminToken, new JsonObject()
                            .put("title", "S3PathA限时秒杀")
                            .put("startAt", utc(now.minus(5, ChronoUnit.MINUTES)))
                            .put("endAt", utc(now.plus(1, ChronoUnit.DAYS)))
                            .put("status", "ACTIVE"))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminCreateSeckillActivity"), secAct);
            String secActivityId = secAct.getJsonObject("activity").getString("id");

            JsonObject secItem = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/seckill/activities/" + secActivityId + "/items", adminToken,
                    new JsonObject()
                            .put("skuId", skuId)
                            .put("seckillPriceCents", 3000L)
                            .put("totalStock", 2)
                            .put("onceLimit", 1)
                            .put("userTotalLimit", 1)
                            .put("status", "ACTIVE"))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminUpsertSeckillItem"), secItem);

            // Assert Redis stock key is strictly prefixed with REDIS_KEY_PREFIX
            String expectedStockKey = redisPrefix + "mall:seckill:stock:default:" + secActivityId + ":" + skuId;
            var redisVal = await(env.redis.send(Request.cmd(Command.GET).arg(expectedStockKey)));
            assertNotNull(redisVal, "Expected prefixed Redis stock key: " + expectedStockKey);
            assertEquals("2", redisVal.toString());

            // Reject seckill with coupon or points (409 SECKILL_PROMO_NOT_ALLOWED)
            assertStatus(409, send(env, "POST", "/api/v1/mall/seckill/orders", memberAToken, new JsonObject()
                    .put("idempotencyKey", "sec-promo-reject")
                    .put("activityId", secActivityId)
                    .put("skuId", skuId)
                    .put("quantity", 1)
                    .put("couponNos", new JsonArray().add(couponNo1))
                    .put("payChannel", "LEDGER_BALANCE")
                    .put("receiverName", "秒杀买家")
                    .put("receiverMobile", "13900139901")
                    .put("receiverAddress", "杭州")));

            // Exceed onceLimit=1 -> 409
            assertStatus(409, send(env, "POST", "/api/v1/mall/seckill/orders", memberAToken, new JsonObject()
                    .put("idempotencyKey", "sec-once-limit")
                    .put("activityId", secActivityId)
                    .put("skuId", skuId)
                    .put("quantity", 2)
                    .put("payChannel", "LEDGER_BALANCE")
                    .put("receiverName", "秒杀买家")
                    .put("receiverMobile", "13900139901")
                    .put("receiverAddress", "杭州")));

            // Concurrent rush by Member A (3 threads x 1 qty) -> strictly 1 succeeds (userTotalLimit=1) & remaining stock becomes 1
            String secPayOrderToCancel;
            try (var exec = Executors.newFixedThreadPool(3)) {
                List<Future<HttpResponse<String>>> futs = new ArrayList<>();
                for (int i = 0; i < 3; i++) {
                    final int idx = i;
                    futs.add(exec.submit(() -> send(env, "POST", "/api/v1/mall/seckill/orders", memberAToken,
                            new JsonObject()
                                    .put("idempotencyKey", "sec-conc-a-" + idx)
                                    .put("activityId", secActivityId)
                                    .put("skuId", skuId)
                                    .put("quantity", 1)
                                    .put("payChannel", "LEDGER_BALANCE")
                                    .put("receiverName", "秒杀A")
                                    .put("receiverMobile", "13900139901")
                                    .put("receiverAddress", "杭州"))));
                }
                List<HttpResponse<String>> responses = new ArrayList<>();
                for (Future<HttpResponse<String>> f : futs) {
                    responses.add(f.get(15, TimeUnit.SECONDS));
                }
                List<HttpResponse<String>> wins = responses.stream().filter(r -> r.statusCode() == 201).toList();
                assertEquals(1, wins.size(), "Strict userTotalLimit=1 must allow only 1 win");
                secPayOrderToCancel = new JsonObject(wins.getFirst().body())
                        .getJsonObject("payOrder").getString("payOrderNo");
            }

            // Cancel Member A's unpaid seckill order -> Redis stock & user quota & DB remaining_stock atomically restored!
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + secPayOrderToCancel + "/cancel",
                    memberAToken, null));
            assertEquals("2", await(env.redis.send(Request.cmd(Command.GET).arg(expectedStockKey))).toString());
            // Member A can now buy 1 again because quota was restored on cancel!
            JsonObject secRebuy = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/seckill/orders",
                    memberAToken, new JsonObject()
                            .put("idempotencyKey", "sec-rebuy-a")
                            .put("activityId", secActivityId)
                            .put("skuId", skuId)
                            .put("quantity", 1)
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("receiverName", "秒杀A")
                            .put("receiverMobile", "13900139901")
                            .put("receiverAddress", "杭州"))).body());
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/pay-orders/" + secRebuy.getJsonObject("payOrder").getString("payOrderNo") + "/pay-balance",
                    memberAToken, null));

            // 3) Light Ops Slots & Platform Agreements
            JsonObject slotCreated = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/admin/ops/slots", adminToken, new JsonObject()
                            .put("slotType", "BANNER")
                            .put("title", "S3主Banner")
                            .put("subtitle", "立减直降")
                            .put("spuId", spuId)
                            .put("sortOrder", 10)
                            .put("status", "ACTIVE"))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminCreateOpsSlot"), slotCreated);
            JsonObject storeSlots = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/ops/slots?slotType=BANNER", null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallListStoreOpsSlots"), storeSlots);
            assertEquals(1, storeSlots.getJsonArray("items").size());

            JsonObject updatedAgreement = new JsonObject(assertStatus(200, send(
                    env, "PUT", "/api/v1/mall/admin/agreements/USER_TERMS", adminToken, new JsonObject()
                            .put("title", "LedgerMall 用户协议 v2")
                            .put("content", "S3合规模板条文：诚实信用与账本透明。")
                            .put("versionNo", "v2.0")
                            .put("status", "PUBLISHED"))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminUpsertAgreement"), updatedAgreement);
            JsonObject storeAgreement = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/agreements/USER_TERMS", null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallGetStoreAgreement"), storeAgreement);
            assertEquals("v2.0", storeAgreement.getString("versionNo"));

            // 4) Non-default tenant_id on mall_b2c_* & API isolation
            String tenantAToken = registerAndLoginMember(env, "tenant-a", "13900139910", "TenantA买家");
            long tenantAMemberId = getMyMemberId(env, "tenant-a", tenantAToken);
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/b2c/members/" + tenantAMemberId + "/points/adjust", adminToken,
                    new JsonObject()
                            .put("idempotencyKey", "pts-ta-" + tenantAMemberId)
                            .put("deltaPoints", 150L)
                            .put("remark", "TenantA赠积分"),
                    "tenant-a"));
            JsonObject tenantALoyalty = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/b2c/loyalty/me", tenantAToken, null, "tenant-a")).body());
            assertEquals(150L, tenantALoyalty.getJsonObject("account").getLong("pointsBalance"));
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_b2c_member_account WHERE tenant_id = 'tenant-a' AND member_id = "
                            + tenantAMemberId));
            // Tenant-b header cannot access tenant-a's member profile
            assertStatus(404, send(env, "GET",
                    "/api/v1/mall/admin/b2c/members/" + tenantAMemberId + "/loyalty", adminToken, null, "tenant-b"));

            ReconcileReport report = await(new LedgerFacade(env.setup).reconciliation().reconcile("mall-default"));
            assertTrue(report.balanced(), "Expected balanced Path A ledger: " + report);
        }
    }

    @Test
    void pathBMultiMerchantStackingSeckillAndTwoLevelDistribution(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        try (var env = new TestEnvironment(tempDir.resolve("s3-path-b"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2b2c", b2b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            String redisPrefix = "it_s3_b_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + ":";
            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET);
            settings.put("APP_MODULE_MALL_JWT_SECRET", "it-mall-s3b-member-jwt-secret-key-32bytes");
            settings.put("APP_MODULE_MALL_MERCHANT_JWT_SECRET", "it-mall-s3b-mch-jwt-secret-key-32bytes");
            settings.put("APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", CRYPTO_KEY);
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");
            settings.put("APP_MODULE_MALL_ORDER_AUTO_CONFIRM_SECONDS", "60");
            settings.put("APP_MODULE_MALL_AFTER_SALE_AUTO_TIMEOUT_SECONDS", "60");
            settings.put("APP_MODULE_MALL_AUTO_REVIEW_SECONDS", "60");
            settings.put("REDIS_KEY_PREFIX", redisPrefix);

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env, null);
            String m1Token = onboardAndLoginMerchant(env, adminToken, "S3_M1", "S3商户一", "s3m1owner");
            String m2Token = onboardAndLoginMerchant(env, adminToken, "S3_M2", "S3商户二", "s3m2owner");

            String catId = createCategory(env, adminToken, 0L, "S3B_GEN", "S3百货");
            String skuM1 = publishMerchantSku(env, adminToken, m1Token, catId, "SPU-S3B-M1", "商户一商品", 6000L);
            String skuM2 = publishMerchantSku(env, adminToken, m2Token, catId, "SPU-S3B-M2", "商户二商品", 4000L);

            // Register Grandparent (G), Parent (P), Buyer (B) and bind 2-level referral chain
            String gToken = registerAndLoginMember(env, null, "13900138001", "上级G");
            String pToken = registerAndLoginMember(env, null, "13900138002", "直推P");
            String bToken = registerAndLoginMember(env, null, "13900138003", "买家B");
            long gId = getMyMemberId(env, null, gToken);
            long pId = getMyMemberId(env, null, pToken);
            long bId = getMyMemberId(env, null, bToken);
            fundMemberBalance(env, bId, 200_000L);

            JsonObject gProf = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/distribution/me", gToken, null)).body());
            String gInvite = gProf.getString("inviteCode");

            // P binds G
            JsonObject pBound = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/distribution/bind", pToken,
                    new JsonObject().put("inviteCode", gInvite))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallBindDistributorReferrer"), pBound);
            assertEquals(Long.toUnsignedString(gId), pBound.getString("parentMemberId"));
            String pInvite = pBound.getString("inviteCode");

            // B binds P (gets parent=P, grandparent=G)
            JsonObject bBound = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/distribution/bind", bToken,
                    new JsonObject().put("inviteCode", pInvite))).body());
            assertEquals(Long.toUnsignedString(pId), bBound.getString("parentMemberId"));
            assertEquals(Long.toUnsignedString(gId), bBound.getString("grandparentMemberId"));

            // Reject self-referral & cycle
            JsonObject bProf = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/distribution/me", bToken, null)).body());
            assertStatus(409, send(env, "POST", "/api/v1/mall/distribution/bind", bToken,
                    new JsonObject().put("inviteCode", bProf.getString("inviteCode"))));
            assertStatus(409, send(env, "POST", "/api/v1/mall/distribution/bind", gToken,
                    new JsonObject().put("inviteCode", bProf.getString("inviteCode"))));

            // 1) Multi-coupon stacking: 1 platform (merchant_id=0) + M1 store + M2 store
            Instant now = Instant.now();
            String platTpl = createCouponTemplate(env, adminToken, "0", "S3B_PLAT_10", "平台满50减10",
                    "SHARED", 6000, 5000L, 1000L, now.plus(7, ChronoUnit.DAYS));
            String m1Tpl = createMerchantCouponTemplate(env, m1Token, "S3B_M1_5", "商户1减5",
                    3000L, 500L, now.plus(7, ChronoUnit.DAYS));
            String m1TplExtra = createMerchantCouponTemplate(env, m1Token, "S3B_M1_EX", "商户1互斥券",
                    1000L, 200L, now.plus(7, ChronoUnit.DAYS));
            String m2Tpl = createMerchantCouponTemplate(env, m2Token, "S3B_M2_3", "商户2减3",
                    2000L, 300L, now.plus(7, ChronoUnit.DAYS));

            String platCpn = claimCoupon(env, bToken, platTpl);
            String m1Cpn = claimCoupon(env, bToken, m1Tpl);
            String m1CpnExtra = claimCoupon(env, bToken, m1TplExtra);
            String m2Cpn = claimCoupon(env, bToken, m2Tpl);

            // Reject stacking 2 store coupons from the same merchant (409 COUPON_STACK_CONFLICT)
            assertStatus(409, send(env, "POST", "/api/v1/mall/orders/preview", bToken, new JsonObject()
                    .put("couponNos", new JsonArray().add(m1Cpn).add(m1CpnExtra))
                    .put("items", new JsonArray().add(new JsonObject().put("skuId", skuM1).put("quantity", 1)))));

            // Configure Distribution: freezeDays = 7 (L1=500 bps=5%, L2=200 bps=2%)
            JsonObject distCfg = new JsonObject(assertStatus(200, send(
                    env, "PUT", "/api/v1/mall/admin/distribution/config", adminToken, new JsonObject()
                            .put("enabled", true)
                            .put("level1Bps", 500)
                            .put("level2Bps", 200)
                            .put("freezeDays", 7))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallAdminUpdateDistributionConfig"), distCfg);

            // Place cross-merchant Order D1 with 3 stacked coupons [platCpn, m1Cpn, m2Cpn] -> goods=10,000, disc=1,800, pay=8,200
            JsonObject d1Place = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/orders", bToken, new JsonObject()
                            .put("idempotencyKey", "s3b-d1-stacked")
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("couponNos", new JsonArray().add(platCpn).add(m1Cpn).add(m2Cpn))
                            .put("receiverName", "买家B")
                            .put("receiverMobile", "13900138003")
                            .put("receiverAddress", "杭州市")
                            .put("items", new JsonArray()
                                    .add(new JsonObject().put("skuId", skuM1).put("quantity", 1))
                                    .add(new JsonObject().put("skuId", skuM2).put("quantity", 1))))).body());
            String d1PayOrderNo = d1Place.getJsonObject("payOrder").getString("payOrderNo");
            assertEquals(8200L, d1Place.getJsonObject("payOrder").getLong("payAmountCents"));
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + d1PayOrderNo + "/pay-balance",
                    bToken, null));

            JsonArray d1Orders = d1Place.getJsonArray("orders");
            assertEquals(2, d1Orders.size());

            // Ship & Complete BOTH suborders on D1 -> generates FROZEN commission + ledger_hold
            for (int i = 0; i < d1Orders.size(); i++) {
                JsonObject o = d1Orders.getJsonObject(i);
                String oNo = o.getJsonObject("order").getString("orderNo");
                String mTok = i == 0 ? m1Token : m2Token;
                String itemId = o.getJsonArray("items").getJsonObject(0).getString("id");
                // Determine merchant owning this order
                String ownerTok = Long.parseLong(o.getJsonObject("order").getString("merchantId")) == 1L
                        || queryLong(env, "SELECT id FROM mall_merchant WHERE merchant_code = 'S3_M1'")
                                == Long.parseLong(o.getJsonObject("order").getString("merchantId"))
                        ? m1Token : m2Token;
                assertNotNull(mTok);
                assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + oNo + "/shipments", ownerTok,
                        new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰").put("trackingNo", "SF-D1-" + i)
                                .put("items", new JsonArray().add(new JsonObject().put("orderItemId", itemId).put("quantity", 1)))));
                assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + oNo + "/complete", bToken, null));
            }

            // Verify P & G have FROZEN commissions
            JsonObject pFrozenProf = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/distribution/me", pToken, null)).body());
            assertTrue(pFrozenProf.getLong("frozenCommissionCents") > 0L);
            assertEquals(0L, pFrozenProf.getLong("availableCommissionCents"));

            // Refund BOTH D1 suborders during freeze period -> holds released -> RELEASED + ALL 3 coupons returned AVAILABLE!
            for (int i = 0; i < d1Orders.size(); i++) {
                JsonObject o = d1Orders.getJsonObject(i);
                String oNo = o.getJsonObject("order").getString("orderNo");
                String itemId = o.getJsonArray("items").getJsonObject(0).getString("id");
                String ownerTok = queryLong(env, "SELECT id FROM mall_merchant WHERE merchant_code = 'S3_M1'")
                        == Long.parseLong(o.getJsonObject("order").getString("merchantId"))
                        ? m1Token : m2Token;
                applyAndApproveMerchantRefund(env, ownerTok, bToken, oNo, itemId, 1, "s3b-d1-ref-" + i);
            }

            // All 3 stacked coupons returned AVAILABLE only after 100% of pay_order refunded!
            assertEquals("AVAILABLE", queryString(env, "SELECT status FROM mall_user_coupon WHERE coupon_no = ?", platCpn));
            assertEquals("AVAILABLE", queryString(env, "SELECT status FROM mall_user_coupon WHERE coupon_no = ?", m1Cpn));
            assertEquals("AVAILABLE", queryString(env, "SELECT status FROM mall_user_coupon WHERE coupon_no = ?", m2Cpn));

            // P & G frozen commissions are now 0 (RELEASED during freeze period)
            JsonObject pAfterVoidProf = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/distribution/me", pToken, null)).body());
            assertEquals(0L, pAfterVoidProf.getLong("frozenCommissionCents"));
            assertEquals(0L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_distribution_order WHERE status = 'FROZEN'"));

            // 2) Switch freezeDays = 0 -> Place Order D2 (M1 single item 6,000) -> wait for T+0 outbox thaw -> SETTLED!
            assertStatus(200, send(env, "PUT", "/api/v1/mall/admin/distribution/config", adminToken, new JsonObject()
                    .put("enabled", true)
                    .put("level1Bps", 500)
                    .put("level2Bps", 200)
                    .put("freezeDays", 0)));

            JsonObject d2Place = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/orders", bToken, new JsonObject()
                            .put("idempotencyKey", "s3b-d2-thaw")
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("receiverName", "买家B")
                            .put("receiverMobile", "13900138003")
                            .put("receiverAddress", "杭州市")
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuM1).put("quantity", 1))))).body());
            String d2PayNo = d2Place.getJsonObject("payOrder").getString("payOrderNo");
            JsonObject d2Ord = d2Place.getJsonArray("orders").getJsonObject(0);
            String d2OrderNo = d2Ord.getJsonObject("order").getString("orderNo");
            String d2ItemId = d2Ord.getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + d2PayNo + "/pay-balance", bToken, null));
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + d2OrderNo + "/shipments", m1Token,
                    new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰").put("trackingNo", "SF-D2")
                            .put("items", new JsonArray().add(new JsonObject().put("orderItemId", d2ItemId).put("quantity", 1)))));
            assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + d2OrderNo + "/complete", bToken, null));

            // Wait for outbox delayed thaw (1s delay for freezeDays=0)
            waitUntil(() -> countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_distribution_order WHERE order_no = '" + d2OrderNo
                            + "' AND status = 'SETTLED'") == 2L, 15_000L);
            // Expected L1 = 6000 * 5% = 300, L2 = 6000 * 2% = 120
            JsonObject pSettledProf = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/distribution/me", pToken, null)).body());
            assertEquals(300L, pSettledProf.getLong("availableCommissionCents"));
            assertEquals(300L, pSettledProf.getLong("ledgerAvailableCents"));

            JsonObject gSettledProf = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/distribution/me", gToken, null)).body());
            assertEquals(120L, gSettledProf.getLong("availableCommissionCents"));
            assertEquals(120L, gSettledProf.getLong("ledgerAvailableCents"));

            // Refund AFTER thaw -> platform absorbs loss, distributor settled commissions stay 300 / 120!
            applyAndApproveMerchantRefund(env, m1Token, bToken, d2OrderNo, d2ItemId, 1, "s3b-d2-postthaw-ref");
            JsonObject pPostRefundProf = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/distribution/me", pToken, null)).body());
            assertEquals(300L, pPostRefundProf.getLong("availableCommissionCents"));

            // 3) Merchant seckill activity & complete -> MUST NOT generate any distribution order!
            JsonObject m1SecAct = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/merchant/seckill/activities", m1Token, new JsonObject()
                            .put("title", "M1商户秒杀")
                            .put("startAt", utc(now.minus(1, ChronoUnit.MINUTES)))
                            .put("endAt", utc(now.plus(1, ChronoUnit.DAYS)))
                            .put("status", "ACTIVE"))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantCreateSeckillActivity"), m1SecAct);
            String m1SecId = m1SecAct.getJsonObject("activity").getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/seckill/activities/" + m1SecId + "/items", m1Token,
                    new JsonObject()
                            .put("skuId", skuM1)
                            .put("seckillPriceCents", 2500L)
                            .put("totalStock", 5)
                            .put("onceLimit", 2)
                            .put("userTotalLimit", 2)
                            .put("status", "ACTIVE")));

            JsonObject secOrderPlace = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/seckill/orders", bToken, new JsonObject()
                            .put("idempotencyKey", "s3b-sec-no-dist")
                            .put("activityId", m1SecId)
                            .put("skuId", skuM1)
                            .put("quantity", 1)
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("receiverName", "买家B")
                            .put("receiverMobile", "13900138003")
                            .put("receiverAddress", "杭州市"))).body());
            String secPayNo = secOrderPlace.getJsonObject("payOrder").getString("payOrderNo");
            JsonObject secOrd = secOrderPlace.getJsonArray("orders").getJsonObject(0);
            String secOrderNo = secOrd.getJsonObject("order").getString("orderNo");
            String secItemId = secOrd.getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + secPayNo + "/pay-balance", bToken, null));
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + secOrderNo + "/shipments", m1Token,
                    new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰").put("trackingNo", "SF-SEC")
                            .put("items", new JsonArray().add(new JsonObject().put("orderItemId", secItemId).put("quantity", 1)))));
            assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + secOrderNo + "/complete", bToken, null));

            assertEquals(0L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_distribution_order WHERE order_no = '" + secOrderNo + "'"));

            // Reconcile balanced
            ReconcileReport report = await(new LedgerFacade(env.setup).reconciliation().reconcile("mall-default"));
            assertTrue(report.balanced(), "Expected balanced Path B ledger: " + report);
        }
    }

    // ---- Helpers ----

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token, JsonObject body)
            throws Exception {
        return send(env, method, path, token, body, null);
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token, JsonObject body,
                                      String tenantHeader) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port + path))
                .timeout(Duration.ofSeconds(15));
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (tenantHeader != null && !tenantHeader.isBlank()) {
            builder.header("X-Tenant-Id", tenantHeader);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body.encode()));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> assertStatus(int expected, HttpResponse<String> response) {
        assertEquals(expected, response.statusCode(),
                "Unexpected status " + response.statusCode() + ": " + response.body());
        return response;
    }

    private static String utc(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS).toString();
    }

    private String loginAdmin(TestEnvironment env, String tenantHeader) throws Exception {
        JsonObject res = new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/auth/login", null, new JsonObject()
                        .put("username", "admin")
                        .put("password", env.seedPassword), tenantHeader)).body());
        return res.getString("accessToken");
    }

    private String registerAndLoginMember(TestEnvironment env, String tenantHeader, String mobile, String nickname)
            throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile)
                .put("password", "Pass123456!")
                .put("nickname", nickname)
                .put("channel", "H5"), tenantHeader));
        JsonObject res = new JsonObject(assertStatus(200, send(
                env, "POST", "/api/v1/mall/auth/login", null, new JsonObject()
                        .put("mobile", mobile)
                        .put("password", "Pass123456!")
                        .put("channel", "H5"), tenantHeader)).body());
        return res.getString("accessToken");
    }

    private long getMyMemberId(TestEnvironment env, String tenantHeader, String memberToken) throws Exception {
        return Long.parseLong(new JsonObject(assertStatus(200, send(
                env, "GET", "/api/v1/mall/members/me", memberToken, null, tenantHeader)).body()).getString("id"));
    }

    private long getAvailablePoints(TestEnvironment env, String memberToken) throws Exception {
        JsonObject profile = new JsonObject(assertStatus(200, send(
                env, "GET", "/api/v1/mall/b2c/loyalty/me", memberToken, null)).body());
        return profile.getJsonObject("account").getLong("pointsBalance");
    }

    private String createCategory(TestEnvironment env, String adminToken, long parentId, String code, String name)
            throws Exception {
        JsonObject res = new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/mall/admin/categories", adminToken, new JsonObject()
                        .put("parentId", Long.toUnsignedString(parentId))
                        .put("categoryCode", code)
                        .put("name", name)
                        .put("sortOrder", 1))).body());
        return res.getString("id");
    }

    private String createCouponTemplate(TestEnvironment env, String adminToken, String merchantId, String code,
                                        String name, String fundingParty, int platBps, long threshold,
                                        long discount, Instant validTo) throws Exception {
        Instant now = Instant.now();
        JsonObject req = new JsonObject()
                .put("templateCode", code)
                .put("name", name)
                .put("discountType", "FIXED_AMOUNT")
                .put("fundingParty", fundingParty)
                .put("platformShareBps", platBps)
                .put("thresholdCents", threshold)
                .put("discountValue", discount)
                .put("maxDiscountCents", 0)
                .put("totalQuota", 20)
                .put("perMemberLimit", 5)
                .put("validFrom", utc(now.minus(1, ChronoUnit.HOURS)))
                .put("validTo", utc(validTo));
        if (merchantId != null) {
            req.put("merchantId", merchantId);
        }
        return new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/mall/admin/coupon-templates", adminToken, req)).body()).getString("id");
    }

    private String createMerchantCouponTemplate(TestEnvironment env, String mToken, String code, String name,
                                                long threshold, long discount, Instant validTo) throws Exception {
        Instant now = Instant.now();
        return new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/mall/merchant/coupon-templates", mToken, new JsonObject()
                        .put("templateCode", code)
                        .put("name", name)
                        .put("discountType", "FIXED_AMOUNT")
                        .put("fundingParty", "MERCHANT")
                        .put("platformShareBps", 0)
                        .put("thresholdCents", threshold)
                        .put("discountValue", discount)
                        .put("maxDiscountCents", 0)
                        .put("totalQuota", 20)
                        .put("perMemberLimit", 5)
                        .put("validFrom", utc(now.minus(1, ChronoUnit.HOURS)))
                        .put("validTo", utc(validTo)))).body()).getString("id");
    }

    private String claimCoupon(TestEnvironment env, String memberToken, String templateId) throws Exception {
        return new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/mall/coupons/" + templateId + "/claim", memberToken, null)).body())
                .getString("couponNo");
    }

    private void applyAndApproveRefund(TestEnvironment env, String adminToken, String memberToken,
                                       String orderNo, String orderItemId, int qty, String idem) throws Exception {
        JsonObject applied = new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/mall/after-sales", memberToken, new JsonObject()
                        .put("idempotencyKey", idem)
                        .put("orderNo", orderNo)
                        .put("afterSaleType", "REFUND_ONLY")
                        .put("reasonCode", "BUYER_CHANGE")
                        .put("description", "S3退货测试")
                        .put("refundShippingCents", 0)
                        .put("items", new JsonArray().add(new JsonObject()
                                .put("orderItemId", orderItemId)
                                .put("quantity", qty))))).body());
        String asNo = applied.getJsonObject("afterSale").getString("afterSaleNo");
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/after-sales/" + asNo + "/arbitrate",
                adminToken, new JsonObject().put("decision", "APPROVE").put("remark", "agree")));
    }

    private void applyAndApproveMerchantRefund(TestEnvironment env, String merchantToken, String memberToken,
                                               String orderNo, String orderItemId, int qty, String idem)
            throws Exception {
        JsonObject applied = new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/mall/after-sales", memberToken, new JsonObject()
                        .put("idempotencyKey", idem)
                        .put("orderNo", orderNo)
                        .put("afterSaleType", "REFUND_ONLY")
                        .put("reasonCode", "BUYER_CHANGE")
                        .put("description", "S3商户退货测试")
                        .put("refundShippingCents", 0)
                        .put("items", new JsonArray().add(new JsonObject()
                                .put("orderItemId", orderItemId)
                                .put("quantity", qty))))).body());
        String asNo = applied.getJsonObject("afterSale").getString("afterSaleNo");
        assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/after-sales/" + asNo + "/review",
                merchantToken, new JsonObject().put("decision", "APPROVE").put("remark", "agree")));
    }

    private String onboardAndLoginMerchant(TestEnvironment env, String adminToken, String code,
                                           String name, String username) throws Exception {
        JsonObject app = new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/mall/b2b2c/onboarding/applications", null, new JsonObject()
                        .put("idempotencyKey", "app-" + UUID.randomUUID())
                        .put("merchantCode", code)
                        .put("merchantName", name)
                        .put("businessLicenseNo", "LIC-" + code)
                        .put("contactName", "联系人")
                        .put("contactMobile", "13800138000")
                        .put("settlementBankName", "招商银行")
                        .put("settlementBankAccountHolder", name)
                        .put("settlementBankAccountNo", "6214830011223344")
                        .put("ownerUsername", username)
                        .put("ownerPassword", "Merchant123!"))).body());
        String appNo = app.getJsonObject("application").getString("applicationNo");
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/merchants/applications/" + appNo + "/review",
                adminToken, new JsonObject().put("decision", "APPROVE").put("reviewRemark", "ok")));
        JsonObject login = new JsonObject(assertStatus(200, send(
                env, "POST", "/api/v1/mall/merchant/auth/login", null, new JsonObject()
                        .put("username", username)
                        .put("password", "Merchant123!"))).body());
        return login.getString("accessToken");
    }

    private String publishMerchantSku(TestEnvironment env, String adminToken, String mToken,
                                      String catId, String spuCode, String title, long priceCents) throws Exception {
        JsonObject spu = new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/mall/merchant/spus", mToken, new JsonObject()
                        .put("spuCode", spuCode)
                        .put("categoryId", catId)
                        .put("title", title)
                        .put("itemType", "PHYSICAL")
                        .put("skus", new JsonArray().add(new JsonObject()
                                .put("skuCode", spuCode + "-SKU")
                                .put("skuName", "标准")
                                .put("spec", new JsonObject().put("款", "A"))
                                .put("salePriceCents", priceCents)
                                .put("initialStock", 20L))))).body());
        String spuId = spu.getJsonObject("spu").getString("id");
        String skuId = spu.getJsonArray("skus").getJsonObject(0).getString("id");
        assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuId + "/publish", mToken, null));
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/audit", adminToken,
                new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));
        return skuId;
    }

    private void fundMemberBalance(TestEnvironment env, long memberId, long amountCents) throws Exception {
        LedgerFacade ledger = new LedgerFacade(env.setup);
        String ledgerCode = "mall-default";
        String memberIdStr = Long.toUnsignedString(memberId);
        await(ledger.assets().registerAsset(new RegisterAssetCommand("CNY", "Chinese Yuan", 2, "¥")));
        Account fundingAcct = await(ledger.accounts().createOrGetAccount(new CreateAccountCommand(
                ledgerCode, "MALL:FUNDING:1", "Funding", "CNY",
                AccountType.ASSET, Direction.DEBIT, "PLATFORM", "1", OverdraftPolicy.ALLOW, null)));
        Account buyerAcct = await(ledger.accounts().createOrGetAccount(new CreateAccountCommand(
                ledgerCode, LedgerGateMallLedgerPort.accountCode("BUYER_BALANCE", memberId),
                "Buyer Balance", "CNY",
                AccountType.LIABILITY, Direction.CREDIT, "MEMBER", memberIdStr, OverdraftPolicy.FORBID, null)));
        await(ledger.posting().postTransaction(new PostTxCommand(
                ledgerCode, "fund-s3-" + memberIdStr + "-" + UUID.randomUUID(), TxType.GRANT,
                List.of(
                        new EntryCommand(fundingAcct.id(), "CNY", Direction.DEBIT, amountCents),
                        new EntryCommand(buyerAcct.id(), "CNY", Direction.CREDIT, amountCents)),
                "TOPUP", memberIdStr, "Seed", null, "test")));
    }

    private static long countRows(TestEnvironment env, String sql) throws Exception {
        return await(env.setup.query(sql).execute()).iterator().next().getLong("c");
    }

    private static String queryString(TestEnvironment env, String sql, Object param) throws Exception {
        var rows = await(env.setup.preparedQuery(sql).execute(Tuple.of(param))).iterator();
        return rows.hasNext() ? rows.next().getString(0) : null;
    }

    private static long queryLong(TestEnvironment env, String sql) throws Exception {
        var rows = await(env.setup.query(sql).execute()).iterator();
        return rows.hasNext() ? rows.next().getLong(0) : -1L;
    }

    private static void waitUntil(Callable<Boolean> condition, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        Throwable last = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                if (Boolean.TRUE.equals(condition.call())) {
                    return;
                }
                last = null;
            } catch (Throwable t) {
                last = t;
            }
            Thread.sleep(150);
        }
        fail("Timed out waiting after " + timeoutMs + "ms" + (last == null ? "" : ": " + last.getMessage()));
    }
}
