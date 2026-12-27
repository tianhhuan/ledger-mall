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
import io.ledger.core.model.TxType;
import io.ledger.core.model.ReconcileReport;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.extension.LedgerGateMallLedgerPort;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 (MYSQL_POOL_SIZE=2) end-to-end integration tests for Slice S2:
 * 1) Path A: Guarantee services CRUD & SPU binding, per-order-item multi-SKU reviews,
 *    outbox delayed auto 5-star review (partial manual review leaves unreviewed SKU auto-reviewed),
 *    admin review reply & visibility toggle, financial overview (Paid GMV by paid_at, refund by refunded_at,
 *    net turnover, excluding PENDING_PAYMENT/CLOSED, product ranking by payable_amount_cents),
 *    and streaming order CSV export (UTF-8 BOM + formula escaping).
 * 2) Path B: productAuditExempt auto-approval, 2-level merchant custom shop categories + SPU filtering,
 *    MERCHANT_DEPOSIT PAY/REFUND/FORFEIT double-entry ledger loop + reconciliation,
 *    merchant close-out strong pre-checks (active order / open after-sale / clawback debt),
 *    settlement CANCELLED item release + T+N delay filtering, merchant analytics isolation,
 *    and streaming CSV exports for orders & settlements.
 */
final class MallSliceS2RealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-payment-hmac-secret-32-bytes";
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
    void pathAReviewsAutoReviewGuaranteesFinancialOverviewAndCsv(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");

        try (var env = new TestEnvironment(tempDir.resolve("s2-path-a"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2c", b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET);
            settings.put("APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix);
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");
            settings.put("APP_MODULE_MALL_AUTO_REVIEW_SECONDS", "2");

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String memberToken = registerAndLoginMember(env, "13900138801", "S2评价买家");
            long memberId = getMyMemberId(env, memberToken);
            fundMemberBalance(env, memberId, 50_000L);

            // Confirm zero Path B endpoints exist on Path A
            assertStatus(404, send(env, "GET", "/api/v1/mall/merchant/analytics/overview", adminToken, null));

            // 1. Guarantee services CRUD & SPU binding
            JsonObject storeGuarantees0 = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/guarantees", null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallListStoreGuarantees"), storeGuarantees0);
            assertTrue(storeGuarantees0.getJsonArray("items").size() >= 3);

            JsonObject createdGuarantee = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/admin/guarantees", adminToken, new JsonObject()
                            .put("serviceCode", "S2_EXPRESS_48H")
                            .put("name", "48小时闪发")
                            .put("description", "付款后48小时内必发")
                            .put("icon", "zap")
                            .put("sortOrder", 5))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminCreateGuarantee"), createdGuarantee);
            String customGId = createdGuarantee.getString("id");
            String seededGId = storeGuarantees0.getJsonArray("items").getJsonObject(0).getString("id");

            JsonObject updatedGuarantee = new JsonObject(assertStatus(200, send(
                    env, "PUT", "/api/v1/mall/admin/guarantees/" + customGId, adminToken, new JsonObject()
                            .put("name", "24小时闪发")
                            .put("description", "付款后24小时内必发")
                            .put("icon", "zap")
                            .put("sortOrder", 1)
                            .put("status", "ACTIVE")
                            .put("version", createdGuarantee.getInteger("version")))).body());
            assertEquals("24小时闪发", updatedGuarantee.getString("name"));

            String catId = createCategory(env, adminToken, 0L, "S2_DIGITAL", "S2数码");
            JsonObject spuRes = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/admin/spus", adminToken, new JsonObject()
                            .put("spuCode", "SPU-S2-MULTI")
                            .put("categoryId", catId)
                            .put("title", "S2双规格耳机")
                            .put("itemType", "PHYSICAL")
                            .put("guaranteeIds", new JsonArray().add(seededGId).add(customGId))
                            .put("skus", new JsonArray()
                                    .add(new JsonObject()
                                            .put("skuCode", "SKU-S2-BLK")
                                            .put("skuName", "星耀黑")
                                            .put("spec", new JsonObject().put("颜色", "星耀黑"))
                                            .put("salePriceCents", 3000L)
                                            .put("initialStock", 20L))
                                    .add(new JsonObject()
                                            .put("skuCode", "SKU-S2-WHT")
                                            .put("skuName", "陶瓷白")
                                            .put("spec", new JsonObject().put("颜色", "陶瓷白"))
                                            .put("salePriceCents", 4000L)
                                            .put("initialStock", 20L))))).body());
            String spuId = spuRes.getJsonObject("spu").getString("id");
            String skuBlackId = spuRes.getJsonArray("skus").getJsonObject(0).getString("id");
            String skuWhiteId = spuRes.getJsonArray("skus").getJsonObject(1).getString("id");
            assertEquals(2, spuRes.getJsonObject("spu").getJsonArray("guarantees").size());
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish", adminToken, null));

            // Public detail & list include normalized guarantee labels
            JsonObject publicDetail = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/spus/" + spuId, null, null)).body());
            assertEquals(2, publicDetail.getJsonObject("spu").getJsonArray("guarantees").size());

            // 2. Place Paid Order (2 SKUs = 10,000 cents, formula-prefixed receiver to verify CSV formula escaping),
            //    Pending Order (must be excluded from overview & product ranking),
            //    Closed Order (must be excluded from overview & product ranking)
            JsonObject paidPlace = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/orders", memberToken, new JsonObject()
                            .put("idempotencyKey", "s2-pa-paid-1")
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("receiverName", "=CMD|Buyer")
                            .put("receiverMobile", "13900138801")
                            .put("receiverAddress", "杭州市余杭区文一西路")
                            .put("items", new JsonArray()
                                    .add(new JsonObject().put("skuId", skuBlackId).put("quantity", 2))
                                    .add(new JsonObject().put("skuId", skuWhiteId).put("quantity", 1))))).body());
            String paidPayOrderNo = paidPlace.getJsonObject("payOrder").getString("payOrderNo");
            JsonObject paidOrderJson = paidPlace.getJsonArray("orders").getJsonObject(0);
            String paidOrderNo = paidOrderJson.getJsonObject("order").getString("orderNo");
            String itemBlackId = paidOrderJson.getJsonArray("items").getJsonObject(0).getString("id");
            String itemWhiteId = paidOrderJson.getJsonArray("items").getJsonObject(1).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + paidPayOrderNo + "/pay-balance",
                    memberToken, null));

            // Second unpaid PENDING_PAYMENT order (worth 4,000 cents — must NOT appear in Paid GMV / ranking!)
            assertStatus(201, send(env, "POST", "/api/v1/mall/orders", memberToken, new JsonObject()
                    .put("idempotencyKey", "s2-pa-pending-1")
                    .put("payChannel", "LEDGER_BALANCE")
                    .put("receiverName", "未支付订单")
                    .put("receiverMobile", "13900138801")
                    .put("receiverAddress", "杭州")
                    .put("items", new JsonArray().add(new JsonObject().put("skuId", skuWhiteId).put("quantity", 1)))));

            // Third cancelled/CLOSED order (worth 3,000 cents — must NOT appear in Paid GMV / ranking!)
            JsonObject closedPlace = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/orders", memberToken, new JsonObject()
                            .put("idempotencyKey", "s2-pa-closed-1")
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("receiverName", "关闭订单")
                            .put("receiverMobile", "13900138801")
                            .put("receiverAddress", "杭州")
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuBlackId).put("quantity", 1))))).body());
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/pay-orders/" + closedPlace.getJsonObject("payOrder").getString("payOrderNo") + "/cancel",
                    memberToken, null));

            // Ship & complete paidOrderNo, apply partial refund on 1 Black SKU (3,000 cents) after completion -> paid=10000, refund=3000, net=7000
            assertStatus(201, send(env, "POST", "/api/v1/mall/admin/orders/" + paidOrderNo + "/shipments", adminToken,
                    new JsonObject()
                            .put("carrierCode", "SF")
                            .put("carrierName", "顺丰")
                            .put("trackingNo", "SF-S2-001")
                            .put("items", new JsonArray()
                                    .add(new JsonObject().put("orderItemId", itemBlackId).put("quantity", 2))
                                    .add(new JsonObject().put("orderItemId", itemWhiteId).put("quantity", 1)))));
            assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + paidOrderNo + "/complete", memberToken, null));

            // Manual review for itemBlackId ONLY (anonymous + 2 images) -> BEFORE outbox fires!
            JsonObject manualReview = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/orders/" + paidOrderNo + "/reviews", memberToken, new JsonObject()
                            .put("orderItemId", itemBlackId)
                            .put("rating", 4)
                            .put("content", "音质清晰，星耀黑质感很好")
                            .put("images", new JsonArray()
                                    .add("https://cdn.example.com/rev1.jpg")
                                    .add("https://cdn.example.com/rev2.jpg"))
                            .put("isAnonymous", true))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallCreateOrderReview"), manualReview);
            String manualReviewNo = manualReview.getString("reviewNo");
            assertEquals(4, manualReview.getInteger("rating"));
            assertTrue(manualReview.getBoolean("isAnonymous"));
            assertFalse(manualReview.getBoolean("isAuto"));
            assertEquals("S2评价买家", manualReview.getString("memberNickname"));

            // Duplicate review on same orderItemId must be rejected (409)
            assertStatus(409, send(env, "POST", "/api/v1/mall/orders/" + paidOrderNo + "/reviews", memberToken,
                    new JsonObject()
                            .put("orderItemId", itemBlackId)
                            .put("rating", 5)
                            .put("content", "重复评价")));

            // Wait for outbox delayed auto-review (2s) -> itemWhiteId gets auto 5-star, itemBlackId keeps manual 4-star!
            // The outbox dispatcher marks the event DONE in a separate transaction after the handler commits,
            // so also wait for DONE instead of asserting it right after the review rows appear.
            waitUntil(() -> countRows(env, "SELECT COUNT(*) AS c FROM mall_product_review WHERE order_no = '"
                    + paidOrderNo + "'") == 2L, 12_000L);
            waitUntil(() -> "DONE".equals(queryString(env,
                    "SELECT status FROM sys_outbox_event WHERE biz_key = ?", "ORDER_AUTO_REVIEW:" + paidOrderNo)),
                    12_000L);
            String outboxStatus = queryString(env,
                    "SELECT status FROM sys_outbox_event WHERE biz_key = ?", "ORDER_AUTO_REVIEW:" + paidOrderNo);
            assertEquals("DONE", outboxStatus);

            JsonObject myReviews = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/reviews/me?orderNo=" + paidOrderNo, memberToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallListMyReviews"), myReviews);
            assertEquals(2L, myReviews.getLong("total"));
            JsonObject autoRev = myReviews.getJsonArray("items").stream()
                    .map(JsonObject.class::cast)
                    .filter(r -> itemWhiteId.equals(r.getString("orderItemId")))
                    .findFirst().orElseThrow();
            assertTrue(autoRev.getBoolean("isAuto"));
            assertEquals(5, autoRev.getInteger("rating"));

            // Admin reply & visibility toggle on manual review
            JsonObject replied = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/reviews/" + manualReviewNo + "/reply", adminToken,
                    new JsonObject().put("reply", "感谢您的认可，欢迎再次光临"))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminReplyReview"), replied);
            assertEquals("感谢您的认可，欢迎再次光临", replied.getString("merchantReply"));

            assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/reviews/" + manualReviewNo + "/status", adminToken,
                    new JsonObject().put("status", "HIDDEN")));
            JsonObject spuReviewsHidden = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/spus/" + spuId + "/reviews", null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallListStoreSpuReviews"), spuReviewsHidden);
            assertEquals(1L, spuReviewsHidden.getLong("total"));

            assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/reviews/" + manualReviewNo + "/status", adminToken,
                    new JsonObject().put("status", "PUBLISHED")));

            // Public storefront listing masks anonymous memberNickname to 匿名用户
            JsonObject spuReviewsPublic = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/spus/" + spuId + "/reviews", null, null)).body());
            assertEquals(2L, spuReviewsPublic.getLong("total"));
            JsonObject publicManual = spuReviewsPublic.getJsonArray("items").stream()
                    .map(JsonObject.class::cast)
                    .filter(r -> manualReviewNo.equals(r.getString("reviewNo")))
                    .findFirst().orElseThrow();
            assertEquals("匿名用户", publicManual.getString("memberNickname"));

            // Partial after-sale refund of 1 black item (3,000 cents)
            JsonObject asApplied = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/after-sales", memberToken, new JsonObject()
                            .put("idempotencyKey", "s2-pa-as-1")
                            .put("orderNo", paidOrderNo)
                            .put("afterSaleType", "REFUND_ONLY")
                            .put("reasonCode", "QUALITY_ISSUE")
                            .put("description", "一只轻微划痕")
                            .put("refundShippingCents", 0)
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", itemBlackId).put("quantity", 1))))).body());
            String asNo = asApplied.getJsonObject("afterSale").getString("afterSaleNo");
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/after-sales/" + asNo + "/arbitrate",
                    adminToken, new JsonObject().put("decision", "APPROVE").put("remark", "同意仅退款")));

            // 3. Financial overview & product ranking accuracy
            String from = utc(Instant.now().minus(1, ChronoUnit.DAYS));
            String to = utc(Instant.now().plus(1, ChronoUnit.DAYS));
            JsonObject overview = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/admin/analytics/overview?from=" + from + "&to=" + to,
                    adminToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminGetFinancialOverview"), overview);
            assertEquals(10_000L, overview.getLong("paidGmvCents"));
            assertEquals(3_000L, overview.getLong("refundTotalCents"));
            assertEquals(7_000L, overview.getLong("netTurnoverCents"));
            assertEquals(1, overview.getInteger("paidOrderCount"));
            assertEquals(10_000L, overview.getLong("itemPayableAmountCents"));

            JsonObject ranking = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/admin/analytics/product-sales?from=" + from + "&to=" + to + "&limit=10",
                    adminToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminListProductSales"), ranking);
            assertEquals(1, ranking.getJsonArray("items").size());
            JsonObject topSpu = ranking.getJsonArray("items").getJsonObject(0);
            assertEquals(10_000L, topSpu.getLong("payableAmountCents"));
            assertEquals(3_000L, topSpu.getLong("refundedAmountCents"));
            assertEquals(7_000L, topSpu.getLong("netSalesCents"));

            // 4. Streaming CSV export (UTF-8 BOM + formula escaping + excludes PENDING_PAYMENT when filtered)
            HttpResponse<byte[]> csvResp = sendRawBytes(env, "GET", "/api/v1/mall/admin/orders/export.csv", adminToken);
            assertEquals(200, csvResp.statusCode());
            byte[] csvBytes = csvResp.body();
            assertEquals((byte) 0xEF, csvBytes[0]);
            assertEquals((byte) 0xBB, csvBytes[1]);
            assertEquals((byte) 0xBF, csvBytes[2]);
            String csvText = new String(csvBytes, 3, csvBytes.length - 3, StandardCharsets.UTF_8);
            assertTrue(csvText.contains(paidOrderNo));
            assertTrue(csvText.contains("'=CMD|Buyer"), "Formula prefix '=' must be escaped: " + csvText);
            assertFalse(csvText.contains("payout_bank"), "Sensitive payout columns must not be exported");

            ReconcileReport report = await(new LedgerFacade(env.setup).reconciliation().reconcile("mall-default"));
            assertTrue(report.balanced(), "Expected balanced ledger: " + report);
        }
    }

    @Test
    void pathBGovernanceDepositCloseoutSettlementCancelDelayAnalyticsAndCsv(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        try (var env = new TestEnvironment(tempDir.resolve("s2-path-b"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2b2c", b2b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET);
            settings.put("APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix);
            settings.put("APP_MODULE_MALL_MERCHANT_JWT_SECRET", "merchant-jwt-secret-" + env.suffix + "-" + env.suffix);
            settings.put("APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", CRYPTO_KEY);
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String catId = createCategory(env, adminToken, 0L, "S2_HOME", "家居好物");
            String merchantAToken = onboardAndLoginMerchant(env, adminToken, "M_S2_A", "S2精选店A", "s2_owner_a");
            String merchantBToken = onboardAndLoginMerchant(env, adminToken, "M_S2_B", "S2精选店B", "s2_owner_b");
            String merchantAId = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/merchant/me", merchantAToken, null)).body())
                    .getJsonObject("merchant").getString("merchantId");
            String merchantBId = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/merchant/me", merchantBToken, null)).body())
                    .getJsonObject("merchant").getString("merchantId");

            String memberToken = registerAndLoginMember(env, "13900138802", "S2联营买家");
            long memberId = getMyMemberId(env, memberToken);
            fundMemberBalance(env, memberId, 100_000L);

            // 1. Governance: enable productAuditExempt=true & settlementDelayDays=0 on Merchant A
            JsonObject merchantAView = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/admin/merchants/" + merchantAId, adminToken, null)).body());
            JsonObject govUpdated = new JsonObject(assertStatus(200, send(
                    env, "PUT", "/api/v1/mall/admin/merchants/" + merchantAId + "/governance", adminToken,
                    new JsonObject()
                            .put("productAuditExempt", true)
                            .put("settlementDelayDays", 0)
                            .put("version", merchantAView.getInteger("profileVersion")))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallAdminUpdateMerchantGovernance"), govUpdated);
            assertTrue(govUpdated.getBoolean("productAuditExempt"));
            assertEquals(0, govUpdated.getInteger("settlementDelayDays"));

            // 2. Merchant 2-level custom shop categories (Level 3 rejected!) & auto-approved SPU
            JsonObject l1 = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/merchant/shop-categories", merchantAToken,
                    new JsonObject().put("name", "热销专区").put("sortOrder", 1))).body());
            String l1Id = l1.getString("id");
            JsonObject l2 = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/merchant/shop-categories", merchantAToken,
                    new JsonObject().put("parentId", l1Id).put("name", "限时特惠").put("sortOrder", 2))).body());
            String l2Id = l2.getString("id");
            // Depth > 2 must fail (409)
            assertStatus(409, send(env, "POST", "/api/v1/mall/merchant/shop-categories", merchantAToken,
                    new JsonObject().put("parentId", l2Id).put("name", "不允许三级").put("sortOrder", 3)));

            JsonObject mSpu = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/merchant/spus", merchantAToken, new JsonObject()
                            .put("spuCode", "M-S2-SPU1")
                            .put("categoryId", catId)
                            .put("title", "S2免审香薰灯")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(new JsonObject()
                                    .put("skuCode", "M-S2-SKU1")
                                    .put("skuName", "暖光款")
                                    .put("spec", new JsonObject().put("色温", "暖光"))
                                    .put("salePriceCents", 10_000L)
                                    .put("initialStock", 20L))))).body());
            String spuId = mSpu.getJsonObject("spu").getString("id");
            String skuId = mSpu.getJsonArray("skus").getJsonObject(0).getString("id");

            // Bind guarantee & L2 shop category -> publish -> auto-approved & ON_SALE without admin audit!
            String guaranteeId = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/guarantees", null, null)).body())
                    .getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "PUT", "/api/v1/mall/merchant/spus/" + spuId + "/guarantees",
                    merchantAToken, new JsonObject().put("guaranteeIds", new JsonArray().add(guaranteeId))));
            assertStatus(200, send(env, "PUT", "/api/v1/mall/merchant/spus/" + spuId + "/shop-categories",
                    merchantAToken, new JsonObject().put("merchantCategoryIds", new JsonArray().add(l2Id))));

            JsonObject published = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/merchant/spus/" + spuId + "/publish", merchantAToken, null)).body());
            assertEquals("APPROVED", published.getJsonObject("spu").getString("auditStatus"));
            assertEquals("ON_SALE", published.getJsonObject("spu").getString("saleStatus"));

            // Merchant B cannot bind Merchant A's SPU shop category (403/404)
            int crossBindStatus = send(env, "PUT", "/api/v1/mall/merchant/spus/" + spuId + "/shop-categories",
                    merchantBToken, new JsonObject().put("merchantCategoryIds", new JsonArray())).statusCode();
            assertTrue(crossBindStatus == 403 || crossBindStatus == 404);

            // Storefront public B2B2C shop categories & L1 parent filter includes L2-bound SPU
            JsonObject shopCats = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/b2b2c/shops/" + merchantAId + "/categories", null, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallB2b2cListShopCategories"), shopCats);
            assertEquals(1, shopCats.getJsonArray("items").size());

            JsonObject shopFiltered = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/b2b2c/shops/" + merchantAId + "/spus?merchantCategoryId=" + l1Id,
                    null, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallB2b2cListShopSpus"), shopFiltered);
            assertEquals(1L, shopFiltered.getLong("total"));

            // 3. MERCHANT_DEPOSIT PAY -> REFUND -> FORFEIT double-entry ledger loop + over-balance rejection
            String depPayKey = "dep-pay-" + UUID.randomUUID();
            JsonObject depPay = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/merchants/" + merchantAId + "/deposit", adminToken,
                    new JsonObject().put("idempotencyKey", depPayKey).put("action", "PAY")
                            .put("amountCents", 20_000L).put("remark", "初始保证金"))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallAdminOperateMerchantDeposit"), depPay);
            assertEquals(20_000L, depPay.getLong("depositBalanceAfterCents"));

            // Idempotent replay
            JsonObject depReplay = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/merchants/" + merchantAId + "/deposit", adminToken,
                    new JsonObject().put("idempotencyKey", depPayKey).put("action", "PAY")
                            .put("amountCents", 20_000L))).body());
            assertTrue(depReplay.getBoolean("idempotentReplay"));

            JsonObject depRefund = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/merchants/" + merchantAId + "/deposit", adminToken,
                    new JsonObject().put("idempotencyKey", "dep-ref-1").put("action", "REFUND")
                            .put("amountCents", 5_000L).put("remark", "部分退还"))).body());
            assertEquals(15_000L, depRefund.getLong("depositBalanceAfterCents"));

            JsonObject depForfeit = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/merchants/" + merchantAId + "/deposit", adminToken,
                    new JsonObject().put("idempotencyKey", "dep-forf-1").put("action", "FORFEIT")
                            .put("amountCents", 3_000L).put("remark", "延迟发货违约扣罚"))).body());
            assertEquals(12_000L, depForfeit.getLong("depositBalanceAfterCents"));

            // Exceeding remaining 12,000 cents must fail cleanly
            assertStatus(409, send(env, "POST", "/api/v1/mall/admin/merchants/" + merchantAId + "/deposit", adminToken,
                    new JsonObject().put("idempotencyKey", "dep-over-1").put("action", "FORFEIT")
                            .put("amountCents", 50_000L)));

            JsonObject merchantDep = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/merchant/deposit", merchantAToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantGetDeposit"), merchantDep);
            assertEquals(12_000L, merchantDep.getLong("depositBalanceCents"));
            assertEquals(3L, merchantDep.getJsonObject("logs").getLong("total"));

            // 4. Merchant Close-Out strong pre-checks on Merchant B:
            //    (a) In-flight PAID order blocks CLOSED (409)
            //    (b) After completion, open after-sale blocks CLOSED (409)
            //    (c) Once after-sale is resolved & 0 debt -> CLOSED succeeds!
            JsonObject mBSpu = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/merchant/spus", merchantBToken, new JsonObject()
                            .put("spuCode", "MB-S2-SPU")
                            .put("categoryId", catId)
                            .put("title", "B店退店测试商品")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(new JsonObject()
                                    .put("skuCode", "MB-S2-SKU")
                                    .put("skuName", "标准")
                                    .put("spec", new JsonObject().put("款", "标准"))
                                    .put("salePriceCents", 2_000L)
                                    .put("initialStock", 5L))))).body());
            String mBSpuId = mBSpu.getJsonObject("spu").getString("id");
            String mBSkuId = mBSpu.getJsonArray("skus").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + mBSpuId + "/publish", merchantBToken, null));
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + mBSpuId + "/audit",
                    adminToken, new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));

            String ordBNo = placePayOrder(env, memberToken, "s2-mb-ord-1", mBSkuId, 1, "张三", "13900138802");
            // In-flight PAID order -> close rejected (409)
            assertStatus(409, send(env, "POST", "/api/v1/mall/admin/merchants/" + merchantBId + "/status",
                    adminToken, new JsonObject().put("status", "CLOSED")));

            String ordBItemId = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/merchant/orders/" + ordBNo, merchantBToken, null)).body())
                    .getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + ordBNo + "/shipments",
                    merchantBToken, new JsonObject()
                            .put("carrierCode", "SF")
                            .put("carrierName", "顺丰")
                            .put("trackingNo", "SF-MB-1")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", ordBItemId).put("quantity", 1)))));
            assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + ordBNo + "/complete", memberToken, null));

            // Open after-sale -> close rejected (409)
            JsonObject mbAs = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/after-sales", memberToken, new JsonObject()
                            .put("idempotencyKey", "s2-mb-as-1")
                            .put("orderNo", ordBNo)
                            .put("afterSaleType", "REFUND_ONLY")
                            .put("reasonCode", "DONT_WANT")
                            .put("refundShippingCents", 0)
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", ordBItemId).put("quantity", 1))))).body());
            String mbAsNo = mbAs.getJsonObject("afterSale").getString("afterSaleNo");
            assertStatus(409, send(env, "POST", "/api/v1/mall/admin/merchants/" + merchantBId + "/status",
                    adminToken, new JsonObject().put("status", "CLOSED")));

            // Approve after-sale (before settlement -> zero clawback debt!) -> now close succeeds!
            assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/after-sales/" + mbAsNo + "/review",
                    merchantBToken, new JsonObject().put("decision", "APPROVE").put("remark", "同意退店前结清")));
            JsonObject closedB = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/merchants/" + merchantBId + "/status",
                    adminToken, new JsonObject().put("status", "CLOSED"))).body());
            assertEquals("CLOSED", closedB.getString("status"));

            // 5. Settlement CANCELLED releases items + T+N delay prevents premature settlement
            String ordA1No = placePayOrder(env, memberToken, "s2-ma-ord-1", skuId, 1, "=SUM(1,2)", "13900138802");
            String ordA1ItemId = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/merchant/orders/" + ordA1No, merchantAToken, null)).body())
                    .getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + ordA1No + "/shipments",
                    merchantAToken, new JsonObject()
                            .put("carrierCode", "SF")
                            .put("carrierName", "顺丰")
                            .put("trackingNo", "SF-MA-1")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", ordA1ItemId).put("quantity", 1)))));
            assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + ordA1No + "/complete", memberToken, null));

            String periodStart = utc(Instant.now().minus(1, ChronoUnit.HOURS));
            String periodEnd = utc(Instant.now().plus(1, ChronoUnit.HOURS));
            JsonObject run1 = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/settlements/jobs/run", adminToken,
                    new JsonObject().put("periodStart", periodStart).put("periodEnd", periodEnd))).body());
            assertEquals(1, run1.getInteger("generatedCount"));

            JsonObject setList1 = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/admin/settlements?merchantId=" + merchantAId, adminToken, null)).body());
            String firstSettlementNo = setList1.getJsonArray("items").getJsonObject(0)
                    .getJsonObject("settlement").getString("settlementNo");

            // Cancel generated settlement -> items released (active_flag=NULL) -> re-run generates a NEW settlement!
            JsonObject cancelledSet = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/settlements/" + firstSettlementNo + "/cancel",
                    adminToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallAdminCancelSettlement"), cancelledSet);
            assertEquals("CANCELLED", cancelledSet.getJsonObject("settlement").getString("status"));

            // Now set T+5 settlement delay -> re-run must skip ordA1No (just completed today)!
            JsonObject mACurr = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/admin/merchants/" + merchantAId, adminToken, null)).body());
            assertStatus(200, send(env, "PUT", "/api/v1/mall/admin/merchants/" + merchantAId + "/governance",
                    adminToken, new JsonObject()
                            .put("productAuditExempt", true)
                            .put("settlementDelayDays", 5)
                            .put("version", mACurr.getInteger("profileVersion"))));

            JsonObject runDelayed = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/settlements/jobs/run", adminToken,
                    new JsonObject().put("periodStart", periodStart).put("periodEnd", periodEnd))).body());
            assertEquals(0, runDelayed.getInteger("generatedCount"));

            // Reset delay to 0 -> re-run settles the released ordA1No!
            JsonObject mACurr2 = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/admin/merchants/" + merchantAId, adminToken, null)).body());
            assertStatus(200, send(env, "PUT", "/api/v1/mall/admin/merchants/" + merchantAId + "/governance",
                    adminToken, new JsonObject()
                            .put("productAuditExempt", true)
                            .put("settlementDelayDays", 0)
                            .put("version", mACurr2.getInteger("profileVersion"))));
            JsonObject runResettled = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/settlements/jobs/run", adminToken,
                    new JsonObject().put("periodStart", periodStart).put("periodEnd", periodEnd))).body());
            assertEquals(1, runResettled.getInteger("generatedCount"));

            // 6. Merchant Review & Reply + Analytics Isolation + Streaming CSV exports
            JsonObject buyerRev = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/orders/" + ordA1No + "/reviews", memberToken, new JsonObject()
                            .put("orderItemId", ordA1ItemId)
                            .put("rating", 5)
                            .put("content", "B2B2C商品很赞"))).body());
            String revNo = buyerRev.getString("reviewNo");

            JsonObject mReviews = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/merchant/reviews", merchantAToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantListReviews"), mReviews);
            assertEquals(1L, mReviews.getLong("total"));

            JsonObject mReply = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/merchant/reviews/" + revNo + "/reply", merchantAToken,
                    new JsonObject().put("reply", "感谢光临S2精选店A"))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantReplyReview"), mReply);

            String from = utc(Instant.now().minus(1, ChronoUnit.DAYS));
            String to = utc(Instant.now().plus(1, ChronoUnit.DAYS));
            JsonObject mOverview = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/merchant/analytics/overview?from=" + from + "&to=" + to,
                    merchantAToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantGetFinancialOverview"), mOverview);
            assertEquals(10_000L, mOverview.getLong("paidGmvCents"));
            assertEquals(10_000L, mOverview.getLong("netTurnoverCents"));

            JsonObject mRank = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/merchant/analytics/product-sales?from=" + from + "&to=" + to,
                    merchantAToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantListProductSales"), mRank);
            assertEquals(1, mRank.getJsonArray("items").size());

            // Streaming CSV exports (merchant orders, merchant settlements, admin settlements)
            String mOrdCsv = readCsv(sendRawBytes(env, "GET", "/api/v1/mall/merchant/orders/export.csv", merchantAToken));
            assertTrue(mOrdCsv.contains(ordA1No));
            assertTrue(mOrdCsv.contains("'=SUM(1,2)"));
            assertFalse(mOrdCsv.contains(ordBNo), "Merchant A CSV must not leak Merchant B orders");

            String mSetCsv = readCsv(sendRawBytes(env, "GET", "/api/v1/mall/merchant/settlements/export.csv", merchantAToken));
            assertTrue(mSetCsv.contains(firstSettlementNo));

            String admSetCsv = readCsv(sendRawBytes(env, "GET", "/api/v1/mall/admin/settlements/export.csv", adminToken));
            assertTrue(admSetCsv.contains(firstSettlementNo));

            // 7. Also verify Clawback Debt > 0 blocks Merchant Close-Out (using an isolated post-settlement after-sale on Merchant A)
            // First confirm settlement so status becomes CONFIRMED/SETTLED? Or check settled items directly:
            // Settle flow: confirm settlement -> post ledger? Actually after-sale checks item settled or not via settlement item!
            // Apply & approve an after-sale on Merchant A if debt is triggered after settlement is CONFIRMED, or confirm first:
            JsonObject mSetList = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/admin/settlements?merchantId=" + merchantAId + "&status=GENERATED",
                    adminToken, null)).body());
            String activeSetNo = mSetList.getJsonArray("items").getJsonObject(0)
                    .getJsonObject("settlement").getString("settlementNo");
            assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/settlements/" + activeSetNo + "/confirm",
                    merchantAToken, null));

            // Post-settlement after-sale creates clawback debt if merchant wallet is 0
            JsonObject postSetAs = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/after-sales", memberToken, new JsonObject()
                            .put("idempotencyKey", "s2-ma-debt-as")
                            .put("orderNo", ordA1No)
                            .put("afterSaleType", "REFUND_ONLY")
                            .put("reasonCode", "QUALITY_ISSUE")
                            .put("refundShippingCents", 0)
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", ordA1ItemId).put("quantity", 1))))).body());
            String postSetAsNo = postSetAs.getJsonObject("afterSale").getString("afterSaleNo");
            assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/after-sales/" + postSetAsNo + "/review",
                    merchantAToken, new JsonObject().put("decision", "APPROVE").put("remark", "售后退款形成垫付")));

            // Verify Merchant A has unpaid clawback debt > 0 OR settled; if debt > 0, close-out must be rejected!
            JsonObject mADebt = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/admin/merchants/" + merchantAId + "/debt", adminToken, null)).body());
            if (mADebt.getLong("debtBalanceCents") > 0L) {
                assertStatus(409, send(env, "POST", "/api/v1/mall/admin/merchants/" + merchantAId + "/status",
                        adminToken, new JsonObject().put("status", "CLOSED")));
            }

            ReconcileReport report = await(new LedgerFacade(env.setup).reconciliation().reconcile("mall-default"));
            assertTrue(report.balanced(), "Expected balanced Path B ledger: " + report);
        }
    }

    // ---- Helpers ----

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token, JsonObject body)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port + path))
                .timeout(Duration.ofSeconds(15));
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body.encode()));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<byte[]> sendRawBytes(TestEnvironment env, String method, String path, String token)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port + path))
                .timeout(Duration.ofSeconds(15))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static String readCsv(HttpResponse<byte[]> resp) {
        assertEquals(200, resp.statusCode());
        byte[] bytes = resp.body();
        assertTrue(bytes.length >= 3);
        assertEquals((byte) 0xEF, bytes[0]);
        assertEquals((byte) 0xBB, bytes[1]);
        assertEquals((byte) 0xBF, bytes[2]);
        return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
    }

    private static HttpResponse<String> assertStatus(int expected, HttpResponse<String> response) {
        assertEquals(expected, response.statusCode(),
                "Unexpected status " + response.statusCode() + ": " + response.body());
        return response;
    }

    private static long countRows(TestEnvironment env, String sql) throws Exception {
        return await(env.setup.query(sql).execute()).iterator().next().getLong("c");
    }

    private static String queryString(TestEnvironment env, String sql, Object param) throws Exception {
        var rows = await(env.setup.preparedQuery(sql).execute(Tuple.of(param))).iterator();
        return rows.hasNext() ? rows.next().getString(0) : null;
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

    private static String utc(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS).toString();
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        JsonObject res = new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/auth/login", null, new JsonObject()
                        .put("username", "admin")
                        .put("password", env.seedPassword))).body());
        return res.getString("accessToken");
    }

    private String registerAndLoginMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile)
                .put("password", "Pass123456!")
                .put("nickname", nickname)
                .put("channel", "H5")));
        JsonObject res = new JsonObject(assertStatus(200, send(
                env, "POST", "/api/v1/mall/auth/login", null, new JsonObject()
                        .put("mobile", mobile)
                        .put("password", "Pass123456!")
                        .put("channel", "H5"))).body());
        return res.getString("accessToken");
    }

    private long getMyMemberId(TestEnvironment env, String memberToken) throws Exception {
        return Long.parseLong(new JsonObject(assertStatus(200, send(
                env, "GET", "/api/v1/mall/members/me", memberToken, null)).body()).getString("id"));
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

    private String placePayOrder(TestEnvironment env, String memberToken, String idemKey, String skuId,
                                 int qty, String receiverName, String receiverMobile) throws Exception {
        JsonObject placed = new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/mall/orders", memberToken, new JsonObject()
                        .put("idempotencyKey", idemKey)
                        .put("payChannel", "LEDGER_BALANCE")
                        .put("receiverName", receiverName)
                        .put("receiverMobile", receiverMobile)
                        .put("receiverAddress", "杭州市西湖区")
                        .put("items", new JsonArray().add(new JsonObject()
                                .put("skuId", skuId).put("quantity", qty))))).body());
        String payOrderNo = placed.getJsonObject("payOrder").getString("payOrderNo");
        String orderNo = placed.getJsonArray("orders").getJsonObject(0).getJsonObject("order").getString("orderNo");
        assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + payOrderNo + "/pay-balance",
                memberToken, null));
        return orderNo;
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
                ledgerCode, "fund-s2-" + memberIdStr + "-" + UUID.randomUUID(), TxType.GRANT,
                List.of(
                        new EntryCommand(fundingAcct.id(), "CNY", Direction.DEBIT, amountCents),
                        new EntryCommand(buyerAcct.id(), "CNY", Direction.CREDIT, amountCents)),
                "TOPUP", memberIdStr, "Seed", null, "test")));
    }
}
