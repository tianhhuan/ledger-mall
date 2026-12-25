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
import io.ledgermall.channels.AlipayRsa2Crypto;
import io.ledgermall.extension.LedgerGateMallLedgerPort;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Tuple;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase H2:
 * group-buy expiry/failure state machine, late payment and last-slot expiry races,
 * automatic system refund through existing after-sale/ledger/inventory/outbox channels,
 * payment-channel refund timeout, duplicate callbacks, compensator reruns and manual retry,
 * plus failed-group settlement/commission protection.
 */
final class MallPhaseH2RealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-h2-payment-hmac-secret-32b";
    private static final String ALIPAY_APP_ID = "2021000000000002";
    private static final Contract CONTRACT = Contract.load(List.of(
            "META-INF/contracts/mall-core.json",
            "META-INF/contracts/mall-b2b2c.json"));
    private static final Map<String, Contract.Operation> OPS = CONTRACT.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));

    private static KeyPair aliMchKeyPair;
    private static KeyPair aliPlatformKeyPair;

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        aliMchKeyPair = kpg.generateKeyPair();
        aliPlatformKeyPair = kpg.generateKeyPair();
    }

    @Test
    void expiryRefundTimeoutDuplicateCallbackRetryAndRace(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        AtomicReference<String> aliRefundMode = new AtomicReference<>("TIMEOUT");
        AtomicReference<String> aliQueryMode = new AtomicReference<>("PENDING");
        Vertx mockVertx = Vertx.vertx();
        HttpServer upstream = mockVertx.createHttpServer().requestHandler(req -> req.bodyHandler(buf -> {
            if (!"/gateway.do".equals(req.path())) {
                req.response().setStatusCode(404).end();
                return;
            }
            Map<String, String> params = AlipayRsa2Crypto.parseFormUrlEncoded(buf.toString());
            if (!AlipayRsa2Crypto.verifyRequestSignature(params, aliMchKeyPair.getPublic())) {
                req.response().setStatusCode(400).end("bad ali request signature");
                return;
            }
            String method = params.get("method");
            JsonObject biz = new JsonObject(params.get("biz_content"));
            if ("alipay.trade.refund".equals(method)) {
                String mode = aliRefundMode.get();
                if ("TIMEOUT".equals(mode)) {
                    req.response().setStatusCode(500).end("simulated upstream refund timeout");
                } else if ("FAILED".equals(mode)) {
                    replySignedAlipay(req, "alipay_trade_refund_response", new JsonObject()
                            .put("code", "40004").put("msg", "Business Failed")
                            .put("sub_code", "ACQ.TRADE_HAS_CLOSE")
                            .put("sub_msg", "simulated refund rejection"));
                } else if ("PENDING".equals(mode)) {
                    replySignedAlipay(req, "alipay_trade_refund_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success")
                            .put("trade_no", "ALI-" + biz.getString("out_trade_no"))
                            .put("fund_change", "N")
                            .put("refund_fee", biz.getString("refund_amount")));
                } else {
                    replySignedAlipay(req, "alipay_trade_refund_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success")
                            .put("trade_no", "ALI-" + biz.getString("out_trade_no"))
                            .put("fund_change", "Y")
                            .put("refund_fee", biz.getString("refund_amount"))
                            .put("gmt_refund_pay", "2026-12-25 15:00:00"));
                }
            } else if ("alipay.trade.fastpay.refund.query".equals(method)) {
                String mode = aliQueryMode.get();
                if ("SUCCESS".equals(mode)) {
                    replySignedAlipay(req, "alipay_trade_fastpay_refund_query_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success")
                            .put("trade_no", "ALI-" + biz.getString("out_trade_no"))
                            .put("out_request_no", biz.getString("out_request_no"))
                            .put("refund_status", "REFUND_SUCCESS")
                            .put("refund_amount", "33.00")
                            .put("gmt_refund_pay", "2026-12-25 15:00:00"));
                } else if ("FAILED".equals(mode)) {
                    replySignedAlipay(req, "alipay_trade_fastpay_refund_query_response", new JsonObject()
                            .put("code", "40004").put("msg", "Business Failed")
                            .put("sub_code", "ACQ.REFUND_NOT_EXIST")
                            .put("sub_msg", "simulated refund not found"));
                } else {
                    replySignedAlipay(req, "alipay_trade_fastpay_refund_query_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success")
                            .put("trade_no", "ALI-" + biz.getString("out_trade_no"))
                            .put("out_request_no", biz.getString("out_request_no"))
                            .put("refund_status", "REFUND_PROCESSING"));
                }
            } else {
                req.response().setStatusCode(404).end();
            }
        }));
        int upstreamPort = upstream.listen(0, "127.0.0.1").toCompletionStage().toCompletableFuture()
                .get(5, TimeUnit.SECONDS).actualPort();

        try (var env = new TestEnvironment(tempDir.resolve("h2"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2b2c", b2b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());
            Path aliPriv = tempDir.resolve("ali_mch_key.pem");
            Path aliPub = tempDir.resolve("ali_platform_pub.pem");
            Files.writeString(aliPriv, toPem("PRIVATE KEY", aliMchKeyPair.getPrivate().getEncoded()));
            Files.writeString(aliPub, toPem("PUBLIC KEY", aliPlatformKeyPair.getPublic().getEncoded()));

            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET);
            settings.put("APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix);
            settings.put("APP_MODULE_MALL_MERCHANT_JWT_SECRET",
                    "merchant-jwt-secret-" + env.suffix + "-" + env.suffix);
            settings.put("APP_MODULE_MALL_MERCHANT_CRYPTO_KEY",
                    "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");
            settings.put("APP_MODULE_MALL_ALIPAY_APP_ID", ALIPAY_APP_ID);
            settings.put("APP_MODULE_MALL_ALIPAY_PRIVATE_KEY_PATH", aliPriv.toString());
            settings.put("APP_MODULE_MALL_ALIPAY_PUBLIC_KEY_PATH", aliPub.toString());
            settings.put("APP_MODULE_MALL_ALIPAY_GATEWAY_URL",
                    "http://127.0.0.1:" + upstreamPort + "/gateway.do");
            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(
                    new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String admin = loginAdmin(env);
            String catId = createCategory(env, admin, "H2_CAT", "H2拼团商品");
            String merchantToken = onboardMerchant(env, admin, "H2_MA", "H2店铺A", "h2_owner_a");
            String merchantId = merchantId(env, merchantToken);
            String skuId = createMerchantSku(env, admin, merchantToken, catId,
                    "H2_SPU_A", "H2_SKU_A", 5000L, 50L);
            String m1 = registerAndLoginMember(env, "13900239001", "H2买家1");
            String m2 = registerAndLoginMember(env, "13900239002", "H2买家2");
            String m3 = registerAndLoginMember(env, "13900239003", "H2买家3");
            String m4 = registerAndLoginMember(env, "13900239004", "H2买家4");
            String m5 = registerAndLoginMember(env, "13900239005", "H2买家5");
            long m1Id = getMyMemberId(env, m1);
            long m2Id = getMyMemberId(env, m2);
            long m3Id = getMyMemberId(env, m3);
            long m4Id = getMyMemberId(env, m4);
            long m5Id = getMyMemberId(env, m5);
            for (long id : List.of(m1Id, m2Id, m3Id, m4Id, m5Id)) {
                fundMemberBalance(env, id, 200_000L);
            }
            Instant now = Instant.now();
            String startAt = utc(now.minus(5, ChronoUnit.MINUTES));
            String endAt = utc(now.plus(1, ChronoUnit.DAYS));

            // ---- Scenario 1: expiry failure with balance + Alipay timeout + unpaid placeholder release ----
            String act1 = createActivity(env, merchantToken, "H2活动1", startAt, endAt);
            String item1 = createItem(env, merchantToken, act1, skuId, 3300L, 3, 5, 3, 10);

            JsonObject open1 = placeGroupOrder(env, m1, "h2-g1-open", item1, null, 1, "LEDGER_BALANCE");
            String group1No = open1.getJsonObject("group").getString("groupNo");
            String group1Id = open1.getJsonObject("group").getString("id");
            String m1PayNo = open1.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            String m1OrderNo = open1.getJsonObject("order").getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            payBalance(env, m1, m1PayNo);

            JsonObject join2 = placeGroupOrder(env, m2, "h2-g1-join2", item1, group1Id, 1, "ALIPAY");
            String m2PayNo = join2.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            String m2OrderNo = join2.getJsonObject("order").getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            String aliPayNotifyId = "ALI-H2-PAY-" + UUID.randomUUID();
            assertEquals(200, postForm(env.port, "/api/v1/mall/webhooks/alipay",
                    buildAlipayPayNotify(m2PayNo, "ALI-PAY-G1-M2", 3300L, aliPayNotifyId)).statusCode());
            // Duplicate payment callback with same event id is idempotent and does not double count
            assertEquals(200, postForm(env.port, "/api/v1/mall/webhooks/alipay",
                    buildAlipayPayNotify(m2PayNo, "ALI-PAY-G1-M2", 3300L, aliPayNotifyId)).statusCode());
            JsonObject g1AfterPay = getGroup(env, group1No);
            assertEquals("PENDING", g1AfterPay.getJsonObject("group").getString("status"));
            assertEquals(2, g1AfterPay.getJsonObject("group").getInteger("paidMembers"));
            assertEquals(2, g1AfterPay.getJsonObject("group").getInteger("joinedMembers"));

            JsonObject join3 = placeGroupOrder(env, m3, "h2-g1-join3", item1, group1Id, 1, "LEDGER_BALANCE");
            String m3PayNo = join3.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            String m3OrderNo = join3.getJsonObject("order").getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            assertEquals(3, join3.getJsonObject("group").getInteger("joinedMembers"));
            assertEquals(2L, groupItemStock(env, item1));
            assertEquals(47L, inventoryQty(env, skuId, "available_qty"));
            assertEquals(1L, inventoryQty(env, skuId, "reserved_qty"));
            assertEquals(2L, inventoryQty(env, skuId, "sold_qty"));

            // Force group expiry; gateway refund times out (HTTP 500) -> balance refund succeeds, Alipay stays REFUNDING
            aliRefundMode.set("TIMEOUT");
            aliQueryMode.set("PENDING");
            forceExpirePast(env, group1No);
            JsonObject comp1 = compensateNow(env, admin);
            CONTRACT.validateResponse(OPS.get("mallAdminTriggerPaymentCompensate"), comp1);
            assertTrue(comp1.getInteger("checkedExpiredGroupCount") >= 1);
            assertTrue(comp1.getInteger("failedGroupCount") >= 1);

            JsonObject failed1 = getGroup(env, group1No);
            CONTRACT.validateResponse(OPS.get("mallGetGroupBuyGroup"), failed1);
            assertEquals("FAILED", failed1.getJsonObject("group").getString("status"));
            assertNotNull(failed1.getJsonObject("group").getString("failedAt"));
            assertEquals("GROUP_BUY_EXPIRED", failed1.getJsonObject("group").getString("failureReason"));
            JsonObject p1M1 = participant(failed1, m1Id);
            JsonObject p1M2 = participant(failed1, m2Id);
            JsonObject p1M3 = participant(failed1, m3Id);
            assertEquals("REFUNDED", p1M1.getString("status"));
            assertNotNull(p1M1.getString("afterSaleNo"));
            assertNotNull(p1M1.getString("refundedAt"));
            waitUntil(() -> "REFUNDED".equals(participant(getGroupQuiet(env, group1No), m1Id)
                    .getString("status")), 5_000L);
            // m2 refund timed out -> participant stays REFUNDING with an idempotent system after-sale
            waitUntil(() -> List.of("REFUNDING", "REFUND_FAILED").contains(
                    participant(getGroupQuiet(env, group1No), m2Id).getString("status")), 5_000L);
            JsonObject refreshed1 = getGroup(env, group1No);
            p1M1 = participant(refreshed1, m1Id);
            p1M2 = participant(refreshed1, m2Id);
            p1M3 = participant(refreshed1, m3Id);
            assertEquals("REFUNDED", p1M1.getString("status"));
            assertNotNull(p1M2.getString("afterSaleNo"));
            assertTrue(List.of("REFUNDING", "REFUND_FAILED").contains(p1M2.getString("status")),
                    "Alipay timed-out refund should remain pending: " + p1M2);
            assertEquals("RELEASED", p1M3.getString("status"));
            String m1AsNo = p1M1.getString("afterSaleNo");
            String m2AsNo = p1M2.getString("afterSaleNo");
            assertNotNull(m2AsNo);
            assertEquals("CLOSED", queryString(env,
                    "SELECT status FROM mall_order WHERE order_no = ?", m3OrderNo));
            assertEquals("CLOSED", queryString(env,
                    "SELECT status FROM mall_pay_order WHERE pay_order_no = ?", m3PayNo));
            // Balance member restored, Alipay member not yet credited in ledger (escrow still holds 3300)
            assertEquals(200_000L, buyerBalance(env, m1Id));
            assertEquals(200_000L, buyerBalance(env, m2Id));
            assertEquals(3300L, accountBalance(env, merchantEscrowCode(merchantId)));
            assertEquals(0L, accountBalance(env, "MALL:PLATFORM_COMMISSION_REVENUE:1"));
            assertEquals(0L, accountBalance(env, merchantPayableCode(merchantId)));
            assertEquals(0L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_distribution_order WHERE tenant_id = 'default'"));
            assertEquals(0L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_merchant_settlement WHERE tenant_id = 'default'"));
            // Inventory: failed paid balance refund restocked (49/1), timed-out Alipay still held, m3 released
            assertEquals(49L, inventoryQty(env, skuId, "available_qty"));
            assertEquals(0L, inventoryQty(env, skuId, "reserved_qty"));
            assertEquals(1L, inventoryQty(env, skuId, "sold_qty"));
            assertEquals(5L, groupItemStock(env, item1));
            // Failed group remains unable to ship / complete before and after refunds
            assertStatus(409, send(env, "POST", "/api/v1/mall/orders/" + m1OrderNo + "/complete",
                    m1, null));

            // Rerun while gateway query still PENDING is idempotent: no duplicate refunds / ledger moves / stock
            JsonObject rerunPending = compensateNow(env, admin);
            CONTRACT.validateResponse(OPS.get("mallAdminTriggerPaymentCompensate"), rerunPending);
            assertEquals(0, rerunPending.getInteger("checkedExpiredGroupCount"));
            assertEquals(0, rerunPending.getInteger("failedGroupCount"));
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_after_sale WHERE tenant_id = 'default' AND order_no = ?",
                    m2OrderNo));
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_after_sale WHERE tenant_id = 'default' AND order_no = ?",
                    m1OrderNo));
            assertEquals(200_000L, buyerBalance(env, m1Id));
            assertEquals(3300L, accountBalance(env, merchantEscrowCode(merchantId)));

            // Gateway query eventually succeeds -> compensator rerun converges timed-out refund once
            aliRefundMode.set("SUCCESS");
            aliQueryMode.set("SUCCESS");
            waitUntil(() -> {
                JsonObject res = compensateNowRaw(env, admin);
                return res != null && "REFUNDED".equals(
                        participant(getGroupQuiet(env, group1No), m2Id).getString("status"));
            }, 10_000L);
            JsonObject converged1 = getGroup(env, group1No);
            CONTRACT.validateResponse(OPS.get("mallGetGroupBuyGroup"), converged1);
            p1M2 = participant(converged1, m2Id);
            assertEquals("REFUNDED", p1M2.getString("status"));
            assertNotNull(p1M2.getString("refundedAt"));
            assertEquals(m2AsNo, p1M2.getString("afterSaleNo"));
            assertEquals(200_000L, buyerBalance(env, m2Id));
            assertEquals(0L, accountBalance(env, merchantEscrowCode(merchantId)));
            assertEquals(3300L, accountBalance(env, "MALL:PLATFORM_REFUND_PAYABLE:1"));
            assertEquals(50L, inventoryQty(env, skuId, "available_qty"));
            assertEquals(0L, inventoryQty(env, skuId, "reserved_qty"));
            assertEquals(0L, inventoryQty(env, skuId, "sold_qty"));
            JsonObject m2As = adminGetAfterSale(env, admin, m2AsNo);
            CONTRACT.validateResponse(OPS.get("mallAdminGetAfterSale"), m2As);
            assertEquals("REFUNDED", m2As.getJsonObject("afterSale").getString("status"));
            assertEquals("SUCCEEDED", m2As.getJsonObject("afterSale").getString("refundStatusDetail"));
            assertEquals("PAID", queryString(env,
                    "SELECT status FROM mall_order WHERE order_no = ?", m2OrderNo));
            assertEquals(3300L, queryLong(env,
                    "SELECT refunded_amount_cents FROM mall_order WHERE order_no = ?", m2OrderNo));

            // Duplicate refund callback after convergence is idempotent (no ledger/stock duplication)
            String refundNotifyId = "ALI-H2-REF-" + UUID.randomUUID();
            String refundNotify = buildAlipayRefundNotify(m2PayNo, m2AsNo, 3300L, refundNotifyId);
            assertEquals(200, postForm(env.port, "/api/v1/mall/webhooks/alipay", refundNotify).statusCode());
            assertEquals(200, postForm(env.port, "/api/v1/mall/webhooks/alipay", refundNotify).statusCode());
            assertEquals(3300L, accountBalance(env, "MALL:PLATFORM_REFUND_PAYABLE:1"));
            assertEquals(50L, inventoryQty(env, skuId, "available_qty"));
            // Complete compensator rerun is a no-op
            JsonObject finalNoop1 = compensateNow(env, admin);
            assertEquals(0, finalNoop1.getInteger("checkedFailedGroupCount"));
            assertEquals(0, finalNoop1.getInteger("refundedParticipantCount"));
            assertEquals(0, finalNoop1.getInteger("failedRefundCount"));
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_after_sale WHERE tenant_id = 'default' AND order_no = ?",
                    m2OrderNo));

            // ---- Scenario 2: gateway refund FAILED -> manual retry converges and syncs participant ----
            aliRefundMode.set("FAILED");
            aliQueryMode.set("FAILED");
            String act2 = createActivity(env, merchantToken, "H2活动2", startAt, endAt);
            String item2 = createItem(env, merchantToken, act2, skuId, 2500L, 2, 5, 2, 10);
            JsonObject open2 = placeGroupOrder(env, m4, "h2-g2-open", item2, null, 1, "ALIPAY");
            String group2No = open2.getJsonObject("group").getString("groupNo");
            String group2Id = open2.getJsonObject("group").getString("id");
            String m4PayNo = open2.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            String m4OrderNo = open2.getJsonObject("order").getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            assertEquals(200, postForm(env.port, "/api/v1/mall/webhooks/alipay",
                    buildAlipayPayNotify(m4PayNo, "ALI-PAY-G2-M4", 2500L, "ALI-H2-PAY-G2")).statusCode());
            JsonObject join5 = placeGroupOrder(env, m5, "h2-g2-join5", item2, group2Id, 1, "LEDGER_BALANCE");
            String m5PayNo = join5.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            forceExpirePast(env, group2No);
            compensateNow(env, admin);
            waitUntil(() -> "REFUND_FAILED".equals(
                    participant(getGroupQuiet(env, group2No), m4Id).getString("status")), 8_000L);
            JsonObject failed2 = getGroup(env, group2No);
            CONTRACT.validateResponse(OPS.get("mallGetGroupBuyGroup"), failed2);
            assertEquals("FAILED", failed2.getJsonObject("group").getString("status"));
            JsonObject p2M4 = participant(failed2, m4Id);
            JsonObject p2M5 = participant(failed2, m5Id);
            assertEquals("REFUND_FAILED", p2M4.getString("status"));
            assertNotNull(p2M4.getString("refundFailureReason"));
            String m4AsNo = p2M4.getString("afterSaleNo");
            assertNotNull(m4AsNo);
            assertEquals("RELEASED", p2M5.getString("status"));
            assertEquals("CLOSED", queryString(env,
                    "SELECT status FROM mall_pay_order WHERE pay_order_no = ?", m5PayNo));
            JsonObject m4AsBefore = adminGetAfterSale(env, admin, m4AsNo);
            assertEquals("REFUNDING", m4AsBefore.getJsonObject("afterSale").getString("status"));
            assertEquals("FAILED", m4AsBefore.getJsonObject("afterSale").getString("refundStatusDetail"));
            // Failed gateway refund did not move ledger or restock m4 yet
            assertEquals(2500L, accountBalance(env, merchantEscrowCode(merchantId)));
            assertEquals(49L, inventoryQty(env, skuId, "available_qty"));
            assertEquals(1L, inventoryQty(env, skuId, "sold_qty"));
            assertEquals(5L, groupItemStock(env, item2));

            // Operator fixes upstream, manually retries refund twice (second is idempotent)
            aliRefundMode.set("SUCCESS");
            JsonObject retried = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/after-sales/" + m4AsNo + "/retry-refund", admin, null)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminRetryAfterSaleRefund"), retried);
            assertEquals("REFUNDED", retried.getJsonObject("afterSale").getString("status"));
            JsonObject retriedAgain = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/after-sales/" + m4AsNo + "/retry-refund", admin, null)).body());
            assertEquals("REFUNDED", retriedAgain.getJsonObject("afterSale").getString("status"));
            assertEquals(5800L, accountBalance(env, "MALL:PLATFORM_REFUND_PAYABLE:1"));
            assertEquals(50L, inventoryQty(env, skuId, "available_qty"));
            assertEquals(0L, inventoryQty(env, skuId, "sold_qty"));
            assertEquals(0L, accountBalance(env, merchantEscrowCode(merchantId)));
            assertEquals(2500L, queryLong(env,
                    "SELECT refunded_amount_cents FROM mall_order WHERE order_no = ?", m4OrderNo));

            // Compensator rerun syncs group participant to REFUNDED without re-executing refund
            waitUntil(() -> {
                compensateNowRaw(env, admin);
                return "REFUNDED".equals(participant(getGroupQuiet(env, group2No), m4Id)
                        .getString("status"));
            }, 8_000L);
            JsonObject done2 = getGroup(env, group2No);
            assertEquals("REFUNDED", participant(done2, m4Id).getString("status"));
            assertEquals(m4AsNo, participant(done2, m4Id).getString("afterSaleNo"));
            assertEquals(5800L, accountBalance(env, "MALL:PLATFORM_REFUND_PAYABLE:1"));
            assertEquals(50L, inventoryQty(env, skuId, "available_qty"));
            assertEquals(0L, accountBalance(env, "MALL:PLATFORM_COMMISSION_REVENUE:1"));
            assertEquals(0L, accountBalance(env, merchantPayableCode(merchantId)));
            assertEquals(0L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_distribution_order WHERE tenant_id = 'default'"));
            assertEquals(0L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_merchant_settlement WHERE tenant_id = 'default'"));

            // ---- Scenario 3: buyer cancel mid-group + late payment after group already FAILED ----
            aliRefundMode.set("SUCCESS");
            String act3 = createActivity(env, merchantToken, "H2活动3", startAt, endAt);
            String item3 = createItem(env, merchantToken, act3, skuId, 1800L, 2, 4, 2, 10);
            JsonObject open3 = placeGroupOrder(env, m1, "h2-g3-open", item3, null, 1, "LEDGER_BALANCE");
            String group3No = open3.getJsonObject("group").getString("groupNo");
            String group3Id = open3.getJsonObject("group").getString("id");
            String m1LatePayNo = open3.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            JsonObject joinLate = placeGroupOrder(env, m2, "h2-g3-join", item3, group3Id, 1, "LEDGER_BALANCE");
            String m2CancelPayNo = joinLate.getJsonObject("order").getJsonObject("payOrder")
                    .getString("payOrderNo");
            assertEquals(2L, groupItemStock(env, item3));
            // Buyer cancels unpaid placeholder while group is PENDING -> slot/stock returned once
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/pay-orders/" + m2CancelPayNo + "/cancel", m2, null));
            JsonObject afterCancel3 = getGroup(env, group3No);
            assertEquals("PENDING", afterCancel3.getJsonObject("group").getString("status"));
            assertEquals(1, afterCancel3.getJsonObject("group").getInteger("joinedMembers"));
            assertEquals("RELEASED", participant(afterCancel3, m2Id).getString("status"));
            assertEquals(3L, groupItemStock(env, item3));
            assertEquals(49L, inventoryQty(env, skuId, "available_qty"));
            assertEquals(1L, inventoryQty(env, skuId, "reserved_qty"));
            // Simulate race outcome where group terminal FAILED exists while m1 pay order is still UNPAID
            await(env.setup.preparedQuery("""
                    UPDATE mall_group_buy_group
                    SET status = 'FAILED', failed_at = UTC_TIMESTAMP(3),
                        failure_reason = 'GROUP_BUY_EXPIRED', version = version + 1,
                        updated_at = UTC_TIMESTAMP(3)
                    WHERE tenant_id = 'default' AND group_no = ?
                    """).execute(Tuple.of(group3No)));
            // Late payment arrives after failure -> captured then system-refunded, not counted as success
            payBalance(env, m1, m1LatePayNo);
            JsonObject lateGroup = getGroup(env, group3No);
            assertEquals("FAILED", lateGroup.getJsonObject("group").getString("status"));
            assertEquals(0, lateGroup.getJsonObject("group").getInteger("paidMembers"));
            waitUntil(() -> {
                compensateNowRaw(env, admin);
                return "REFUNDED".equals(participant(getGroupQuiet(env, group3No), m1Id)
                        .getString("status"));
            }, 10_000L);
            JsonObject afterLate3 = getGroup(env, group3No);
            CONTRACT.validateResponse(OPS.get("mallGetGroupBuyGroup"), afterLate3);
            assertEquals("FAILED", afterLate3.getJsonObject("group").getString("status"));
            assertEquals("REFUNDED", participant(afterLate3, m1Id).getString("status"));
            assertEquals("RELEASED", participant(afterLate3, m2Id).getString("status"));
            assertEquals(200_000L, buyerBalance(env, m1Id));
            assertEquals(200_000L, buyerBalance(env, m2Id));
            assertEquals(0L, accountBalance(env, merchantEscrowCode(merchantId)));
            assertEquals(4L, groupItemStock(env, item3));
            assertEquals(50L, inventoryQty(env, skuId, "available_qty"));
            assertEquals(0L, inventoryQty(env, skuId, "reserved_qty"));
            assertEquals(0L, inventoryQty(env, skuId, "sold_qty"));

            // ---- Scenario 4a: valid last-slot payment creates SUCCESS once; later expiry never overrides ----
            String act4 = createActivity(env, merchantToken, "H2活动4", startAt, endAt);
            String item4 = createItem(env, merchantToken, act4, skuId, 2100L, 2, 10, 5, 10);
            JsonObject open4 = placeGroupOrder(env, m3, "h2-g4-open", item4, null, 1, "LEDGER_BALANCE");
            String group4No = open4.getJsonObject("group").getString("groupNo");
            String group4Id = open4.getJsonObject("group").getString("id");
            String m3SuccessPayNo = open4.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            payBalance(env, m3, m3SuccessPayNo);
            JsonObject join4 = placeGroupOrder(env, m4, "h2-g4-join", item4, group4Id, 1, "LEDGER_BALANCE");
            String m4SuccessPayNo = join4.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            payBalance(env, m4, m4SuccessPayNo);
            JsonObject success4 = getGroup(env, group4No);
            assertEquals("SUCCESS", success4.getJsonObject("group").getString("status"));
            assertNotNull(success4.getJsonObject("group").getString("succeededAt"));
            assertEquals(2, success4.getJsonObject("group").getInteger("paidMembers"));
            forceExpirePast(env, group4No);
            JsonObject comp4a = compensateNow(env, admin);
            CONTRACT.validateResponse(OPS.get("mallAdminTriggerPaymentCompensate"), comp4a);
            JsonObject still4 = getGroup(env, group4No);
            assertEquals("SUCCESS", still4.getJsonObject("group").getString("status"));
            assertNull(still4.getJsonObject("group").getString("failedAt"));
            for (Object raw : still4.getJsonArray("participants")) {
                assertEquals("SUCCESS", ((JsonObject) raw).getString("status"));
            }
            assertEquals(8L, groupItemStock(env, item4));
            // success group has escrow 4200, inventory 48/0/2 and no failed-group after-sales
            assertEquals(4200L, accountBalance(env, merchantEscrowCode(merchantId)));
            assertEquals(48L, inventoryQty(env, skuId, "available_qty"));
            assertEquals(2L, inventoryQty(env, skuId, "sold_qty"));
            assertEquals(0L, countRows(env, """
                    SELECT COUNT(*) AS c FROM mall_after_sale
                    WHERE tenant_id = 'default' AND reason_code = 'GROUP_BUY_FAILED'
                      AND order_no IN (?, ?)
                    """, orderNoFromPayNo(env, m3SuccessPayNo), orderNoFromPayNo(env, m4SuccessPayNo)));

            // ---- Scenario 4b: concurrent expiry vs last-slot payment always yields one terminal state ----
            JsonObject openRace = placeGroupOrder(env, m5, "h2-race-open", item4, null, 1, "LEDGER_BALANCE");
            String raceGroupNo = openRace.getJsonObject("group").getString("groupNo");
            String raceGroupId = openRace.getJsonObject("group").getString("id");
            String m5RacePayNo = openRace.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            payBalance(env, m5, m5RacePayNo);
            JsonObject joinRace = placeGroupOrder(env, m1, "h2-race-join", item4, raceGroupId, 1,
                    "LEDGER_BALANCE");
            String m1RacePayNo = joinRace.getJsonObject("order").getJsonObject("payOrder")
                    .getString("payOrderNo");
            // Force expiry into the past so expiry and last-slot payment race on the same group row
            forceExpirePast(env, raceGroupNo);
            ExecutorService racePool = Executors.newFixedThreadPool(2);
            CountDownLatch gate = new CountDownLatch(1);
            try {
                CompletableFuture<HttpResponse<String>> payFuture = CompletableFuture.supplyAsync(() -> {
                    awaitGate(gate);
                    try {
                        return send(env, "POST", "/api/v1/mall/pay-orders/" + m1RacePayNo + "/pay-balance",
                                m1, null);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }, racePool);
                CompletableFuture<HttpResponse<String>> expireFuture = CompletableFuture.supplyAsync(() -> {
                    awaitGate(gate);
                    try {
                        return send(env, "POST", "/api/v1/mall/admin/payment-compensate-now", admin, null);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }, racePool);
                gate.countDown();
                HttpResponse<String> payResp = payFuture.get(30, TimeUnit.SECONDS);
                HttpResponse<String> expireResp = expireFuture.get(30, TimeUnit.SECONDS);
                assertEquals(200, expireResp.statusCode(), expireResp.body());
                assertTrue(payResp.statusCode() == 200 || payResp.statusCode() == 409,
                        "Payment race response unexpected: " + payResp.statusCode() + " " + payResp.body());
                if (payResp.statusCode() == 409) {
                    assertTrue(List.of("MALL_PAY_ORDER_ALREADY_CLOSED", "MALL_ORDER_STATE_CONFLICT")
                            .contains(new JsonObject(payResp.body()).getString("errorCode")), payResp.body());
                }
            } finally {
                racePool.shutdownNow();
            }
            waitUntil(() -> {
                JsonObject g = getGroupQuiet(env, raceGroupNo);
                JsonObject grp = g.getJsonObject("group");
                if (!"FAILED".equals(grp.getString("status"))) {
                    return false;
                }
                for (Object raw : g.getJsonArray("participants")) {
                    String st = ((JsonObject) raw).getString("status");
                    if (!List.of("REFUNDED", "RELEASED").contains(st)) {
                        return false;
                    }
                }
                return true;
            }, 12_000L);
            JsonObject raceGroup = getGroup(env, raceGroupNo);
            CONTRACT.validateResponse(OPS.get("mallGetGroupBuyGroup"), raceGroup);
            assertEquals("FAILED", raceGroup.getJsonObject("group").getString("status"));
            assertNotNull(raceGroup.getJsonObject("group").getString("failedAt"));
            JsonObject pRaceM5 = participant(raceGroup, m5Id);
            JsonObject pRaceM1 = participant(raceGroup, m1Id);
            assertEquals("REFUNDED", pRaceM5.getString("status"));
            assertTrue(List.of("REFUNDED", "RELEASED").contains(pRaceM1.getString("status")));
            String m1RaceOrderNo = orderNoFromPayNo(env, m1RacePayNo);
            long raceAfterSales = countRows(env, """
                    SELECT COUNT(*) AS c FROM mall_after_sale
                    WHERE tenant_id = 'default' AND reason_code = 'GROUP_BUY_FAILED'
                      AND order_no IN (?, ?)
                    """, orderNoFromPayNo(env, m5RacePayNo), m1RaceOrderNo);
            assertEquals("REFUNDED".equals(pRaceM1.getString("status")) ? 2L : 1L, raceAfterSales);
            assertEquals(200_000L, buyerBalance(env, m5Id));
            assertEquals(200_000L, buyerBalance(env, m1Id));
            // Only the successful group from 4a remains paid/sold and in escrow
            assertEquals(4200L, accountBalance(env, merchantEscrowCode(merchantId)));
            assertEquals(48L, inventoryQty(env, skuId, "available_qty"));
            assertEquals(0L, inventoryQty(env, skuId, "reserved_qty"));
            assertEquals(2L, inventoryQty(env, skuId, "sold_qty"));
            assertEquals(8L, groupItemStock(env, item4));
            assertEquals(0L, accountBalance(env, "MALL:PLATFORM_COMMISSION_REVENUE:1"));
            assertEquals(0L, accountBalance(env, merchantPayableCode(merchantId)));
            assertEquals(0L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_distribution_order WHERE tenant_id = 'default'"));

            // Ledger reconciliation remains balanced after all failure/refund races
            ReconcileReport report = await(new LedgerFacade(env.setup)
                    .reconciliation().reconcile("mall-default"));
            assertTrue(report.balanced(), "Expected balanced ledger: " + report);
        } finally {
            await(upstream.close());
            mockVertx.close();
        }
    }

    private static void awaitGate(CountDownLatch gate) {
        try {
            gate.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    private String createActivity(TestEnvironment env, String merchantToken, String title,
                                  String startAt, String endAt) throws Exception {
        JsonObject act = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/merchant/group-buys/activities", merchantToken, new JsonObject()
                        .put("title", title).put("startAt", startAt).put("endAt", endAt)
                        .put("buyerEntryEnabled", true).put("status", "ACTIVE"))).body());
        return act.getJsonObject("activity").getString("id");
    }

    private String createItem(TestEnvironment env, String merchantToken, String activityId, String skuId,
                              long priceCents, int groupSize, int totalStock, int purchaseLimit,
                              int validMinutes) throws Exception {
        JsonObject item = new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/merchant/group-buys/activities/" + activityId + "/items", merchantToken,
                new JsonObject().put("skuId", skuId).put("groupPriceCents", priceCents)
                        .put("groupSize", groupSize).put("totalStock", totalStock)
                        .put("purchaseLimit", purchaseLimit).put("groupValidMinutes", validMinutes)
                        .put("sortOrder", 0).put("status", "ACTIVE"))).body());
        return item.getString("id");
    }

    private JsonObject placeGroupOrder(TestEnvironment env, String token, String idemKey, String itemId,
                                       String groupId, int quantity, String payChannel) throws Exception {
        JsonObject body = new JsonObject()
                .put("idempotencyKey", idemKey)
                .put("itemId", itemId)
                .put("quantity", quantity)
                .put("payChannel", payChannel)
                .put("receiverName", "H2买家")
                .put("receiverMobile", "13900239000")
                .put("receiverAddress", "杭州市西湖区");
        if ("ALIPAY".equals(payChannel)) {
            body.put("tradeType", "PAGE");
        }
        if (groupId != null) {
            body.put("groupId", groupId);
        }
        return new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/group-buys/orders", token, body)).body());
    }

    private void payBalance(TestEnvironment env, String token, String payOrderNo) throws Exception {
        assertStatus(200, send(env, "POST",
                "/api/v1/mall/pay-orders/" + payOrderNo + "/pay-balance", token, null));
    }

    private JsonObject getGroup(TestEnvironment env, String groupNo) throws Exception {
        return new JsonObject(assertStatus(200, send(env, "GET",
                "/api/v1/mall/group-buys/groups/" + groupNo, null)).body());
    }

    private JsonObject getGroupQuiet(TestEnvironment env, String groupNo) {
        try {
            var resp = send(env, "GET", "/api/v1/mall/group-buys/groups/" + groupNo, null);
            if (resp.statusCode() != 200) {
                return new JsonObject().put("group", new JsonObject()).put("participants", new JsonArray());
            }
            return new JsonObject(resp.body());
        } catch (Exception e) {
            return new JsonObject().put("group", new JsonObject()).put("participants", new JsonArray());
        }
    }

    private static JsonObject participant(JsonObject groupDetail, long memberId) {
        return groupDetail.getJsonArray("participants").stream()
                .map(JsonObject.class::cast)
                .filter(p -> p.getString("memberId").equals(Long.toUnsignedString(memberId)))
                .findFirst().orElseThrow();
    }

    private JsonObject compensateNow(TestEnvironment env, String adminToken) throws Exception {
        return new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/admin/payment-compensate-now", adminToken, null)).body());
    }

    private JsonObject compensateNowRaw(TestEnvironment env, String adminToken) {
        try {
            var resp = send(env, "POST", "/api/v1/mall/admin/payment-compensate-now", adminToken, null);
            return resp.statusCode() == 200 ? new JsonObject(resp.body()) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private JsonObject adminGetAfterSale(TestEnvironment env, String adminToken, String afterSaleNo)
            throws Exception {
        return new JsonObject(assertStatus(200, send(env, "GET",
                "/api/v1/mall/admin/after-sales/" + afterSaleNo, adminToken, null)).body());
    }

    private String buildAlipayPayNotify(String payOrderNo, String tradeNo, long amountCents,
                                        String notifyId) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("app_id", ALIPAY_APP_ID);
        fields.put("out_trade_no", payOrderNo);
        fields.put("trade_no", tradeNo);
        fields.put("trade_status", "TRADE_SUCCESS");
        fields.put("total_amount", AlipayRsa2Crypto.centsToYuanString(amountCents));
        fields.put("notify_id", notifyId);
        return buildSignedAlipayNotify(fields, aliPlatformKeyPair.getPrivate());
    }

    private String buildAlipayRefundNotify(String payOrderNo, String afterSaleNo, long amountCents,
                                           String notifyId) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("app_id", ALIPAY_APP_ID);
        fields.put("out_trade_no", payOrderNo);
        fields.put("out_biz_no", afterSaleNo);
        fields.put("trade_no", "ALI-" + payOrderNo);
        fields.put("refund_fee", AlipayRsa2Crypto.centsToYuanString(amountCents));
        fields.put("notify_id", notifyId);
        return buildSignedAlipayNotify(fields, aliPlatformKeyPair.getPrivate());
    }

    private static String buildSignedAlipayNotify(Map<String, String> fields, PrivateKey key) {
        Map<String, String> params = new LinkedHashMap<>(fields);
        params.put("sign_type", "RSA2");
        params.put("sign", AlipayRsa2Crypto.signNotifyParams(params, key));
        return AlipayRsa2Crypto.encodeFormUrlEncoded(params);
    }

    private HttpResponse<String> postForm(int port, String path, String formBody) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(formBody))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void replySignedAlipay(HttpServerRequest req, String key, JsonObject node) {
        String nodeStr = node.encode();
        String sign = AlipayRsa2Crypto.signSha256WithRsa(nodeStr, aliPlatformKeyPair.getPrivate());
        String body = "{\"" + key + "\":" + nodeStr + ",\"sign\":\"" + sign + "\"}";
        req.response().setStatusCode(200)
                .putHeader("Content-Type", "application/json;charset=UTF-8").end(body);
    }

    private static String toPem(String type, byte[] der) {
        String b64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8)).encodeToString(der);
        return "-----BEGIN " + type + "-----\n" + b64 + "\n-----END " + type + "-----\n";
    }

    private static void forceExpirePast(TestEnvironment env, String groupNo) throws Exception {
        await(env.setup.preparedQuery("""
                UPDATE mall_group_buy_group
                SET created_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 10 SECOND),
                    expires_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 5 SECOND),
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = 'default' AND group_no = ?
                """).execute(Tuple.of(groupNo)));
    }

    private static long groupItemStock(TestEnvironment env, String itemId) throws Exception {
        return queryLong(env, "SELECT remaining_stock FROM mall_group_buy_item WHERE id = ?",
                Long.parseLong(itemId));
    }

    private static long inventoryQty(TestEnvironment env, String skuId, String column) throws Exception {
        if (!List.of("available_qty", "reserved_qty", "sold_qty").contains(column)) {
            throw new IllegalArgumentException("Unsupported inventory column " + column);
        }
        return queryLong(env, "SELECT " + column + " FROM mall_inventory WHERE tenant_id = 'default' AND sku_id = ?",
                Long.parseLong(skuId));
    }

    private static long buyerBalance(TestEnvironment env, long memberId) throws Exception {
        return accountBalance(env, LedgerGateMallLedgerPort.accountCode("BUYER_BALANCE", memberId));
    }

    private static String merchantEscrowCode(String merchantId) {
        return LedgerGateMallLedgerPort.accountCode("PLATFORM_ESCROW_PAYABLE", Long.parseLong(merchantId));
    }

    private static String merchantPayableCode(String merchantId) {
        return LedgerGateMallLedgerPort.accountCode("MERCHANT_SETTLEMENT_PAYABLE", Long.parseLong(merchantId));
    }

    private static long accountBalance(TestEnvironment env, String accountCode) throws Exception {
        var rows = await(env.setup.preparedQuery("""
                SELECT COALESCE(MAX(balance), 0) AS balance
                FROM ledger_account
                WHERE ledger_code = 'mall-default' AND account_code = ?
                """).execute(Tuple.of(accountCode)));
        return rows.iterator().next().getLong("balance");
    }

    private static String orderNoFromPayNo(TestEnvironment env, String payOrderNo) throws Exception {
        return queryString(env, "SELECT order_no FROM mall_order WHERE tenant_id = 'default' AND pay_order_no = ?",
                payOrderNo);
    }

    private static long countRows(TestEnvironment env, String sql, Object... args) throws Exception {
        var rows = await(env.setup.preparedQuery(sql).execute(Tuple.wrap(args))).iterator();
        return rows.next().getLong("c");
    }

    private static String queryString(TestEnvironment env, String sql, Object... args) throws Exception {
        var rows = await(env.setup.preparedQuery(sql).execute(Tuple.wrap(args))).iterator();
        if (!rows.hasNext()) {
            return null;
        }
        Object value = rows.next().getValue(0);
        return value == null ? null : String.valueOf(value);
    }

    private static long queryLong(TestEnvironment env, String sql, Object... args) throws Exception {
        var rows = await(env.setup.preparedQuery(sql).execute(Tuple.wrap(args))).iterator();
        return rows.next().getLong(0);
    }

    private static void waitUntil(BooleanSupplier condition, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100L);
        }
        fail("Condition not satisfied within " + timeoutMs + " ms");
    }

    private static String utc(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS).toString();
    }

    private static JsonObject sku(String code, String name, long price, long stock) {
        return new JsonObject().put("skuCode", code).put("skuName", name)
                .put("spec", new JsonObject().put("color", "default"))
                .put("salePriceCents", price).put("initialStock", stock);
    }

    private String createMerchantSku(TestEnvironment env, String adminToken, String merchantToken,
                                     String categoryId, String spuCode, String skuCode,
                                     long price, long stock) throws Exception {
        var createResp = send(env, "POST", "/api/v1/mall/merchant/spus", merchantToken,
                new JsonObject().put("spuCode", spuCode).put("categoryId", categoryId)
                        .put("title", "H2商品-" + spuCode).put("itemType", "PHYSICAL")
                        .put("skus", new JsonArray().add(sku(skuCode, "标准款", price, stock))));
        JsonObject spu = new JsonObject(assertStatus(201, createResp).body());
        String spuId = spu.getJsonObject("spu").getString("id");
        String skuId = spu.getJsonArray("skus").getJsonObject(0).getString("id");
        assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuId + "/publish",
                merchantToken, null));
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/audit", adminToken,
                new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));
        return skuId;
    }

    private String merchantId(TestEnvironment env, String token) throws Exception {
        return new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/merchant/me", token)).body())
                .getJsonObject("merchant").getString("merchantId");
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
                ledgerCode, "fund-h2-" + memberIdStr + "-" + UUID.randomUUID(), TxType.GRANT,
                List.of(
                        new EntryCommand(fundingAcct.id(), "CNY", Direction.DEBIT, amountCents),
                        new EntryCommand(buyerAcct.id(), "CNY", Direction.CREDIT, amountCents)),
                "TOPUP", memberIdStr, "Seed", null, "test")));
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
                        .put("idempotencyKey", "h2-app-" + UUID.randomUUID())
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
        return new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/auth/login", null,
                new JsonObject().put("username", username).put("password", "Merchant123!"))).body())
                .getString("accessToken");
    }
}
