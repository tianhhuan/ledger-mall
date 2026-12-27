package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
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
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.extension.LedgerGateMallLedgerPort;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Tuple;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 (MYSQL_POOL_SIZE=2) integration suite for Phase J5 fund consistency:
 * one fixed integer-cent sample (member funded 200000; order 6000 + 4000; pickup 3000;
 * commission 800 bps) links pay order -> sub orders -> after-sale -> ledger entries.
 * Scenario 1: multi-line order paid by balance, completed, backdated by two days (cross-day),
 * settled for the earlier period and confirmed, then partially refunded the day after the
 * settlement period closed: commission clawback and merchant payable must converge exactly
 * (refund 4000 = clawback 320 + payable 3680) and reconcile stays balanced.
 * Scenario 2: pickup order verified by the merchant-bound staff, completed, then fully refunded
 * post-completion: escrow/commission/payable/buyer balance must return to exact pre-verification
 * reference values with no duplicate entries, and the ops reconcile-now endpoint reports
 * balanced=true. Failed-group refund ledger consistency is covered by MallPhaseH2RealDbTest,
 * pre-verification pickup refund races by MallPhaseI2RealDbTest, and gateway refund retries and
 * duplicate/late callbacks by MallPhaseH2RealDbTest / MallTradeLedgerOutboxRealDbTest.
 */
final class MallPhaseJ5FundConsistencyRealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-j5-payment-hmac-secret-32b";

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Test
    void crossDayRefundPickupPostVerifyLedgerAndReconcileConverge(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        try (var env = new TestEnvironment(tempDir.resolve("j5"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2b2c", b2b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());
            var cfg = env.config(env.port, false, Map.of(
                    "MYSQL_POOL_SIZE", "2",
                    "APP_LEDGER_EXTENSION_ENABLED", "true",
                    "APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET,
                    "APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_JWT_SECRET", "merchant-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
                    "APP_MODULE_MALL_BCRYPT_COST", "4"));
            await(env.start(cfg, List.of(
                    new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String admin = loginAdmin(env);
            String catId = createCategory(env, admin, "J5_CAT", "J5资金一致性");
            String merchantA = onboardMerchant(env, admin, "J5_MA", "J5店铺A", "j5_owner_a");
            String merchantAId = merchantId(env, merchantA);
            String tplA = createShippingTemplate(env, merchantA, "J5_MA_SHIP", "A店运费", 800L);
            JsonObject spuA = createMerchantSpu(env, admin, merchantA, catId, tplA,
                    "J5_SPU_A", "J5_SKU_A", 6000L, 10L);
            JsonObject spuA2 = createMerchantSpu(env, admin, merchantA, catId, tplA,
                    "J5_SPU_A2", "J5_SKU_A2", 4000L, 10L);
            JsonObject spuP = createMerchantSpu(env, admin, merchantA, catId, tplA,
                    "J5_SPU_P", "J5_SKU_P", 3000L, 10L);
            String skuA = spuA.getString("skuId");
            String skuA2 = spuA2.getString("skuId");
            String skuP = spuP.getString("skuId");

            String m1 = registerAndLoginMember(env, "13900889001", "J5会员甲");
            String m2 = registerAndLoginMember(env, "13900889002", "J5会员乙");
            long m1Id = getMyMemberId(env, m1);
            long m2Id = getMyMemberId(env, m2);
            fundMemberBalance(env, m1Id, 200_000L);
            fundMemberBalance(env, m2Id, 200_000L);

            String escrowA = LedgerGateMallLedgerPort.accountCode("PLATFORM_ESCROW_PAYABLE",
                    Long.parseLong(merchantAId));
            String payableA = LedgerGateMallLedgerPort.accountCode("MERCHANT_SETTLEMENT_PAYABLE",
                    Long.parseLong(merchantAId));

            // =====================================================================
            // Scenario 1: fixed sample 6000 + 4000 = 10000 paid by balance.
            // =====================================================================
            JsonObject placed = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    m1, new JsonObject().put("idempotencyKey", "j5-order-1")
                            .put("items", new JsonArray()
                                    .add(new JsonObject().put("skuId", skuA).put("quantity", 1))
                                    .add(new JsonObject().put("skuId", skuA2).put("quantity", 1)))
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("receiverName", "J5买家").put("receiverMobile", "13900889000")
                            .put("receiverAddress", "杭州市西湖区文三路 1 号")
                            .put("receiverRegionCode", "DEFAULT"))).body());
            String orderNo = placed.getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            String itemAId = placed.getJsonArray("orders").getJsonObject(0).getJsonArray("items")
                    .getJsonObject(0).getString("id");
            String itemA2Id = placed.getJsonArray("orders").getJsonObject(0).getJsonArray("items")
                    .getJsonObject(1).getString("id");
            String payNo = placed.getJsonObject("payOrder").getString("payOrderNo");
            assertEquals(1, placed.getJsonArray("orders").size(), "Single-merchant order must not split");
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + payNo + "/pay-balance", m1, null));

            // Expected: escrow 10000, buyer 190000, no commission/payable yet.
            assertEquals(10_000L, accountBalance(env, escrowA));
            assertEquals(190_000L, accountBalance(env, LedgerGateMallLedgerPort.accountCode("BUYER_BALANCE", m1Id)));
            assertEquals(0L, accountBalance(env, "MALL:PLATFORM_COMMISSION_REVENUE:1"));
            assertEquals(0L, accountBalance(env, payableA));
            assertTrue(reconcileNowBalanced(env, admin));

            // Complete -> commission 800 (8%), payable 9200, escrow 0.
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + orderNo + "/shipments",
                    merchantA, new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰")
                            .put("trackingNo", "SF-J5-001")
                            .put("items", new JsonArray()
                                    .add(new JsonObject().put("orderItemId", itemAId).put("quantity", 1))
                                    .add(new JsonObject().put("orderItemId", itemA2Id).put("quantity", 1)))));
            assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + orderNo + "/complete", m1, null));
            assertEquals(0L, accountBalance(env, escrowA));
            assertEquals(800L, accountBalance(env, "MALL:PLATFORM_COMMISSION_REVENUE:1"));
            assertEquals(9_200L, accountBalance(env, payableA));
            assertTrue(reconcileNowBalanced(env, admin));

            // Cross-day: backdate order and payment to two days ago.
            Instant twoDaysAgo = Instant.now().minus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS);
            String backdated = utcDateTime(twoDaysAgo);
            await(env.setup.preparedQuery(
                    "UPDATE mall_order SET created_at = ?, completed_at = ? WHERE tenant_id = 'default' AND order_no = ?")
                    .execute(Tuple.of(backdated, backdated, orderNo)));
            await(env.setup.preparedQuery(
                    "UPDATE mall_pay_order SET created_at = ?, paid_at = ? WHERE tenant_id = 'default' AND pay_order_no = ?")
                    .execute(Tuple.of(backdated, backdated, payNo)));

            // Settle the closed earlier period and confirm it: gross 10000, commission 800, no clawback yet.
            Instant periodStart = twoDaysAgo.minus(1, ChronoUnit.DAYS);
            Instant periodEnd = twoDaysAgo.plus(1, ChronoUnit.DAYS);
            JsonObject settle = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/settlements/generate", admin,
                    new JsonObject().put("merchantId", merchantAId)
                            .put("periodStart", periodStart.toString())
                            .put("periodEnd", periodEnd.toString()))).body());
            JsonObject settleRow = settle.getJsonObject("settlement");
            String settlementNo = settleRow.getString("settlementNo");
            assertEquals(1, settleRow.getInteger("orderCount"));
            assertEquals(10_000L, settleRow.getLong("grossOrderAmountCents"));
            assertEquals(800L, settleRow.getLong("commissionCents"));
            assertEquals(0L, settleRow.getLong("refundClawbackCents"));
            assertEquals(9_200L, settleRow.getLong("netSettlementCents"));
            assertEquals("CONFIRMED", new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/settlements/" + settlementNo + "/confirm", merchantA, null)).body())
                    .getJsonObject("settlement").getString("status"));

            // Cross-day partial refund AFTER the settlement period closed: refund 4000,
            // clawback 320, payable decreases by the net 3680. No duplicate entries.
            JsonObject asApply = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/after-sales", m1,
                    new JsonObject().put("idempotencyKey", "j5-as-1")
                            .put("orderNo", orderNo).put("afterSaleType", "REFUND_ONLY")
                            .put("reasonCode", "DEFECT").put("description", "跨日部分退款")
                            .put("refundShippingCents", 0)
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", itemA2Id).put("quantity", 1))))).body());
            String afterSaleNo = asApply.getJsonObject("afterSale").getString("afterSaleNo");
            JsonObject refunded = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/after-sales/" + afterSaleNo + "/review", merchantA,
                    new JsonObject().put("decision", "APPROVE").put("remark", "跨日部分退款同意"))).body());
            assertEquals("REFUNDED", refunded.getJsonObject("afterSale").getString("status"));

            assertEquals(0L, accountBalance(env, escrowA));
            assertEquals(480L, accountBalance(env, "MALL:PLATFORM_COMMISSION_REVENUE:1"));
            assertEquals(5_520L, accountBalance(env, payableA));
            assertEquals(194_000L, accountBalance(env, LedgerGateMallLedgerPort.accountCode("BUYER_BALANCE", m1Id)));
            assertEquals(4_000L, queryLong(env,
                    "SELECT refunded_amount_cents FROM mall_order WHERE tenant_id = 'default' AND order_no = ?",
                    orderNo));
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_after_sale WHERE tenant_id = 'default' AND order_no = ?",
                    orderNo));
            assertTrue(reconcileNowBalanced(env, admin));

            // =====================================================================
            // Scenario 2: pickup order verified, completed, then fully refunded.
            // =====================================================================
            assertStatus(200, send(env, "PUT", "/api/v1/mall/admin/pickup/settings", admin,
                    new JsonObject().put("enabled", true).put("version", 1)));
            JsonObject storeA = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/stores", merchantA,
                    storeBody("J5_STORE_A", "J5自提店", null))).body());
            String storeAId = storeA.getString("id");
            assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId + "/products", merchantA,
                    new JsonObject().put("spuIds", new JsonArray().add(spuP.getString("spuId")))));
            String ownerOperatorId = myOperatorId(env, merchantA);
            assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId + "/staff", merchantA,
                    new JsonObject().put("staffNo", "J5_STAFF_1").put("name", "J5核销员")
                            .put("mobile", "13900889011").put("roleCode", "VERIFIER")
                            .put("operatorId", ownerOperatorId)));

            JsonObject pickupPlaced = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/orders", m2, new JsonObject()
                            .put("idempotencyKey", "j5-pickup-1")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("skuId", skuP).put("quantity", 1)))
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("fulfillmentType", "PICKUP").put("pickupStoreId", storeAId))).body());
            String pickupNo = pickupPlaced.getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            String pickupPayNo = pickupPlaced.getJsonObject("payOrder").getString("payOrderNo");
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + pickupPayNo + "/pay-balance", m2, null));
            assertEquals(3_000L, accountBalance(env, escrowA));
            assertEquals(197_000L, accountBalance(env, LedgerGateMallLedgerPort.accountCode("BUYER_BALANCE", m2Id)));

            JsonObject cred = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/orders/" + pickupNo + "/pickup-credential", m2, null)).body());
            String token = cred.getString("credentialToken");
            JsonObject preview = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/lookup", merchantA,
                    new JsonObject().put("code", token))).body());
            JsonObject completed = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/confirm", merchantA,
                    new JsonObject().put("code", token)
                            .put("orderNo", preview.getString("orderNo"))
                            .put("storeId", preview.getString("storeId"))
                            .put("previewId", preview.getString("previewId")))).body());
            assertEquals("COMPLETED", completed.getJsonObject("order").getString("status"));
            // Verification completes the order: escrow 0, commission 480+240=720, payable 5520+2760=8280.
            assertEquals(0L, accountBalance(env, escrowA));
            assertEquals(720L, accountBalance(env, "MALL:PLATFORM_COMMISSION_REVENUE:1"));
            assertEquals(8_280L, accountBalance(env, payableA));
            assertTrue(reconcileNowBalanced(env, admin));

            // Post-completion full refund of the verified pickup order.
            String pickupItemId = pickupPlaced.getJsonArray("orders").getJsonObject(0)
                    .getJsonArray("items").getJsonObject(0).getString("id");
            JsonObject as2 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/after-sales", m2,
                    new JsonObject().put("idempotencyKey", "j5-as-2")
                            .put("orderNo", pickupNo).put("afterSaleType", "REFUND_ONLY")
                            .put("reasonCode", "QUALITY_ISSUE").put("description", "核销后退款")
                            .put("refundShippingCents", 0)
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", pickupItemId).put("quantity", 1))))).body());
            String as2No = as2.getJsonObject("afterSale").getString("afterSaleNo");
            JsonObject refunded2 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/after-sales/" + as2No + "/review", merchantA,
                    new JsonObject().put("decision", "APPROVE").put("remark", "核销后全额退款"))).body());
            assertEquals("REFUNDED", refunded2.getJsonObject("afterSale").getString("status"));

            // Final convergence: refund 3000 = clawback 240 + payable 2760; buyer restored; escrow stays 0.
            assertEquals(0L, accountBalance(env, escrowA));
            assertEquals(480L, accountBalance(env, "MALL:PLATFORM_COMMISSION_REVENUE:1"));
            assertEquals(5_520L, accountBalance(env, payableA));
            assertEquals(200_000L, accountBalance(env, LedgerGateMallLedgerPort.accountCode("BUYER_BALANCE", m2Id)));
            assertEquals(3_000L, queryLong(env,
                    "SELECT refunded_amount_cents FROM mall_order WHERE tenant_id = 'default' AND order_no = ?",
                    pickupNo));
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_after_sale WHERE tenant_id = 'default' AND order_no = ?",
                    pickupNo));
            assertEquals(1L, countRows(env, """
                    SELECT COUNT(*) AS c FROM sys_outbox_event
                    WHERE topic = 'mall.order.completed' AND biz_key = ?
                    """, "ORDER_COMPLETED:" + pickupNo));
            assertTrue(reconcileNowBalanced(env, admin));

            // Ops patrol endpoint agrees with direct ledger reconciliation and persists an audit log.
            JsonObject patrol = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/ops/reconcile-now", admin, null)).body());
            assertTrue(patrol.getBoolean("balanced"));
            JsonObject logs = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/ops/reconcile-logs?page=1&pageSize=5", admin)).body());
            assertTrue(logs.getLong("total") >= 1L);
        }
    }

    private boolean reconcileNowBalanced(TestEnvironment env, String admin) throws Exception {
        JsonObject patrol = new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/admin/ops/reconcile-now", admin, null)).body());
        return patrol.getBoolean("balanced");
    }

    private static String utcDateTime(Instant instant) {
        return instant.toString().replace("T", " ").replace("Z", "");
    }

    private static JsonArray fullWeekHours() {
        var arr = new JsonArray();
        for (int day = 1; day <= 7; day++) {
            arr.add(new JsonObject().put("dayOfWeek", day)
                    .put("openTime", day == 7 ? "10:00" : "09:00")
                    .put("closeTime", day == 7 ? "16:00" : "18:00")
                    .put("closed", false));
        }
        return arr;
    }

    private static JsonObject storeBody(String storeNo, String name, String merchantId) {
        var body = new JsonObject()
                .put("storeNo", storeNo).put("name", name)
                .put("contactName", "A店店长").put("contactMobile", "13900889010")
                .put("provinceName", "浙江省").put("cityName", "杭州市").put("districtName", "西湖区")
                .put("detailAddress", "文三路 99 号").put("regionCode", "330106")
                .put("businessHours", fullWeekHours()).put("status", "ACTIVE");
        if (merchantId != null) {
            body.put("merchantId", merchantId);
        }
        return body;
    }

    private String createShippingTemplate(TestEnvironment env, String merchantToken, String code,
                                          String name, long firstFeeCents) throws Exception {
        JsonObject tpl = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/merchant/shipping-templates", merchantToken, new JsonObject()
                        .put("templateCode", code).put("name", name)
                        .put("chargeType", "BY_QTY").put("freeThresholdCents", 100L)
                        .put("rules", new JsonArray().add(new JsonObject()
                                .put("regionCode", "DEFAULT").put("firstUnit", 1)
                                .put("firstFeeCents", firstFeeCents)
                                .put("extraUnit", 1).put("extraFeeCents", 100L))))).body());
        return tpl.getJsonObject("template").getString("id");
    }

    private JsonObject createMerchantSpu(TestEnvironment env, String adminToken, String merchantToken,
                                         String categoryId, String shippingTemplateId,
                                         String spuCode, String skuCode, long price, long stock)
            throws Exception {
        var createResp = send(env, "POST", "/api/v1/mall/merchant/spus", merchantToken,
                new JsonObject().put("spuCode", spuCode).put("categoryId", categoryId)
                        .put("title", "J5商品-" + spuCode).put("itemType", "PHYSICAL")
                        .put("shippingTemplateId", shippingTemplateId)
                        .put("skus", new JsonArray().add(sku(skuCode, "标准款", price, stock))));
        JsonObject spu = new JsonObject(assertStatus(201, createResp).body());
        String spuId = spu.getJsonObject("spu").getString("id");
        assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuId + "/publish",
                merchantToken, null));
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/audit", adminToken,
                new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));
        return new JsonObject().put("spuId", spuId)
                .put("skuId", spu.getJsonArray("skus").getJsonObject(0).getString("id"));
    }

    private static JsonObject sku(String code, String name, long price, long stock) {
        return new JsonObject().put("skuCode", code).put("skuName", name)
                .put("spec", new JsonObject().put("color", "default"))
                .put("salePriceCents", price).put("initialStock", stock);
    }

    private String createCategory(TestEnvironment env, String adminToken, String code, String name)
            throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", "0").put("categoryCode", code).put("name", name))).body())
                .getString("id");
    }

    private String onboardMerchant(TestEnvironment env, String adminToken, String code,
                                   String name, String username) throws Exception {
        JsonObject app = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/b2b2c/onboarding/applications", null, new JsonObject()
                        .put("idempotencyKey", "j5-app-" + UUID.randomUUID())
                        .put("merchantCode", code).put("merchantName", name)
                        .put("businessLicenseNo", "LIC-" + code).put("contactName", "联系人")
                        .put("contactMobile", "13800138000")
                        .put("settlementBankName", "招商银行")
                        .put("settlementBankAccountHolder", name)
                        .put("settlementBankAccountNo", "6214830011223344")
                        .put("ownerUsername", username).put("ownerPassword", "Merchant123!"))).body());
        String appNo = app.getJsonObject("application").getString("applicationNo");
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/merchants/applications/" + appNo + "/review",
                adminToken, new JsonObject().put("decision", "APPROVE").put("reviewRemark", "ok")));
        String token = new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/auth/login", null,
                new JsonObject().put("username", username).put("password", "Merchant123!"))).body())
                .getString("accessToken");
        // Fixed 800 bps commission so the sample's expected cent values are deterministic.
        JsonObject me = new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/merchant/me", token)).body());
        long version = me.getJsonObject("merchant").getLong("version");
        assertStatus(200, send(env, "PUT", "/api/v1/mall/admin/merchants/" + merchantId(env, token) + "/commission",
                adminToken, new JsonObject().put("defaultCommissionBps", 800)
                        .put("minWithdrawCents", 100L).put("version", version)));
        return token;
    }

    private String merchantId(TestEnvironment env, String token) throws Exception {
        return new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/merchant/me", token)).body())
                .getJsonObject("merchant").getString("merchantId");
    }

    private String myOperatorId(TestEnvironment env, String merchantToken) throws Exception {
        return new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/merchant/me", merchantToken)).body())
                .getJsonObject("operator").getString("id");
    }

    private String registerAndLoginMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile).put("password", "Pass123456!")
                .put("nickname", nickname).put("channel", "H5")));
        return new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/auth/login", null, new JsonObject()
                .put("mobile", mobile).put("password", "Pass123456!").put("channel", "H5"))).body())
                .getString("accessToken");
    }

    private long getMyMemberId(TestEnvironment env, String token) throws Exception {
        return Long.parseLong(new JsonObject(assertStatus(200, send(env, "GET",
                "/api/v1/mall/members/me", token)).body()).getString("id"));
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
                ledgerCode, "fund-j5-" + memberIdStr + "-" + UUID.randomUUID(), TxType.GRANT,
                List.of(
                        new EntryCommand(fundingAcct.id(), "CNY", Direction.DEBIT, amountCents),
                        new EntryCommand(buyerAcct.id(), "CNY", Direction.CREDIT, amountCents)),
                "TOPUP", memberIdStr, "Seed", null, "test")));
    }

    private static long accountBalance(TestEnvironment env, String accountCode) throws Exception {
        var rows = await(env.setup.preparedQuery("""
                SELECT COALESCE(MAX(balance), 0) AS balance
                FROM ledger_account
                WHERE ledger_code = 'mall-default' AND account_code = ?
                """).execute(Tuple.of(accountCode)));
        return rows.iterator().next().getLong("balance");
    }

    private static long countRows(TestEnvironment env, String sql, Object... args) throws Exception {
        if (args.length == 0) {
            var rows = await(env.setup.query(sql).execute()).iterator();
            return rows.hasNext() ? rows.next().getLong("c") : 0L;
        }
        var rows = await(env.setup.preparedQuery(sql).execute(Tuple.from(args))).iterator();
        return rows.hasNext() ? rows.next().getLong("c") : 0L;
    }

    private static long queryLong(TestEnvironment env, String sql, Object... args) throws Exception {
        var rows = args.length == 0
                ? await(env.setup.query(sql).execute())
                : await(env.setup.preparedQuery(sql).execute(Tuple.from(args)));
        var it = rows.iterator();
        assertTrue(it.hasNext(), "Expected one row for: " + sql);
        return it.next().getLong(0);
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token)
            throws Exception {
        return send(env, method, path, token, null);
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token,
                                      JsonObject body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + env.port + path)).timeout(Duration.ofSeconds(30));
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

    private static HttpResponse<String> assertStatus(int expected, HttpResponse<String> response) {
        assertEquals(expected, response.statusCode(),
                "Unexpected status " + response.statusCode() + ": " + response.body());
        return response;
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        JsonObject payload = new JsonObject().put("username", "admin").put("password", env.seedPassword);
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/auth/login", null, payload)).body())
                .getString("accessToken");
    }
}
