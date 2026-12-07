package io.ledgermall.itests;

import io.adminplatform.api.AdminExtension;
import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.MySqlPools;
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
import io.ledgermall.b2b2c.B2b2cMerchantScopePolicy;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.core.command.ListOrdersQuery;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.extension.LedgerGateMallLedgerPort;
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
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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
 * Real MySQL 8.4 + Redis 7.4 (MYSQL_POOL_SIZE=2) integration suite verifying all 6 Slice 1.3 scenarios:
 * dual-path cart/split/promo allocation, idempotency & atomic rollback, HMAC payment callback & double-entry ledger,
 * LEDGER_BALANCE hold/cancel/capture lifecycle, Outbox delayed timeout close, and callback-vs-timeout concurrency,
 * order completion commission settlement, and merchant/member isolation.
 */
final class MallTradeLedgerOutboxRealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-payment-hmac-secret-32-bytes";
    private static final Contract CONTRACT = Contract.load(List.of("META-INF/contracts/mall-core.json"));
    private static final Map<String, Contract.Operation> OPS = CONTRACT.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Test
    void scenario1B2cSingleOrderCartAndGatewayCapture(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path migrationsDir = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrationsDir = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");

        try (var env = new TestEnvironment(tempDir.resolve("s1-b2c"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", migrationsDir);
            env.migrateModule("mall-b2c", b2cMigrationsDir);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            var cfg = startConfig(env);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String catId = createCategory(env, adminToken, "CAT_B2C", "自营数码");

            // Create SPU with 2 SKUs (10000 cents & 5000 cents), publish (AUTO_APPROVED -> ON_SALE)
            JsonObject spuResp = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/spus",
                    adminToken, new JsonObject()
                            .put("spuCode", "SPU-B2C-T1")
                            .put("categoryId", catId)
                            .put("title", "B2C旗舰套装")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray()
                                    .add(new JsonObject().put("skuCode", "SKU-B2C-A").put("skuName", "主机")
                                            .put("spec", new JsonObject().put("part", "host"))
                                            .put("salePriceCents", 10000).put("initialStock", 10))
                                    .add(new JsonObject().put("skuCode", "SKU-B2C-B").put("skuName", "配件")
                                            .put("spec", new JsonObject().put("part", "acc"))
                                            .put("salePriceCents", 5000).put("initialStock", 10))))).body());
            String spuId = spuResp.getJsonObject("spu").getString("id");
            String skuA = spuResp.getJsonArray("skus").getJsonObject(0).getString("id");
            String skuB = spuResp.getJsonArray("skus").getJsonObject(1).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish", adminToken, null));

            String memberToken = registerAndLoginMember(env, "13900139001", "B2C买家");

            // Cart add 2 SKUs -> preview -> placeOrder fromCart=true -> collapses into 1 B2C order
            assertStatus(200, send(env, "PUT", "/api/v1/mall/cart/items", memberToken,
                    new JsonObject().put("skuId", skuA).put("quantity", 1).put("selected", true)));
            HttpResponse<String> cartPut2 = assertStatus(200, send(env, "PUT", "/api/v1/mall/cart/items", memberToken,
                    new JsonObject().put("skuId", skuB).put("quantity", 2).put("selected", true)));
            JsonObject cartJson = new JsonObject(cartPut2.body());
            CONTRACT.validateResponse(OPS.get("mallUpsertCartItem"), cartJson);
            assertEquals(20000L, cartJson.getLong("selectedSubtotalCents"));
            assertEquals(3, cartJson.getInteger("selectedTotalQty"));

            HttpResponse<String> previewResp = assertStatus(200, send(env, "POST", "/api/v1/mall/orders/preview",
                    memberToken, new JsonObject().put("fromCart", true)));
            JsonObject preview = new JsonObject(previewResp.body());
            CONTRACT.validateResponse(OPS.get("mallPreviewOrder"), preview);
            assertEquals(1, preview.getJsonArray("groups").size());
            assertEquals("1", preview.getJsonArray("groups").getJsonObject(0).getString("merchantId"));
            assertEquals(20000L, preview.getLong("payAmountCents"));

            HttpResponse<String> placeResp = assertStatus(201, send(env, "POST", "/api/v1/mall/orders", memberToken,
                    new JsonObject()
                            .put("idempotencyKey", "b2c-order-1")
                            .put("fromCart", true)
                            .put("payChannel", "MOCK_GATEWAY")
                            .put("receiverName", "张三")
                            .put("receiverMobile", "13900139001")
                            .put("receiverAddress", "上海市浦东新区1号")));
            JsonObject placed = new JsonObject(placeResp.body());
            CONTRACT.validateResponse(OPS.get("mallPlaceOrder"), placed);
            assertFalse(placed.getBoolean("idempotentReplay"));
            assertEquals(1, placed.getJsonArray("orders").size());
            String payOrderNo = placed.getJsonObject("payOrder").getString("payOrderNo");
            String orderNo = placed.getJsonArray("orders").getJsonObject(0).getJsonObject("order").getString("orderNo");

            // Cart cleared after checkout
            JsonObject cartAfter = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/cart", memberToken, null)).body());
            CONTRACT.validateResponse(OPS.get("mallGetCart"), cartAfter);
            assertEquals(0, cartAfter.getJsonArray("items").size());

            // Signed payment callback -> ship physical order -> complete order -> check B2C SELF_OPERATED_REVENUE
            JsonObject cbBody = new JsonObject()
                    .put("payOrderNo", payOrderNo)
                    .put("gatewayTradeNo", "GW-B2C-001")
                    .put("paidAmountCents", 20000L)
                    .put("currency", "CNY")
                    .put("status", "SUCCEEDED");
            assertStatus(200, sendSignedCallback(env, "MOCK_GATEWAY", cbBody, null));

            JsonArray b2cItems = placed.getJsonArray("orders").getJsonObject(0).getJsonArray("items");
            JsonArray shipItems = new JsonArray();
            for (int i = 0; i < b2cItems.size(); i++) {
                JsonObject item = b2cItems.getJsonObject(i);
                shipItems.add(new JsonObject()
                        .put("orderItemId", item.getString("id"))
                        .put("quantity", item.getInteger("quantity")));
            }
            assertStatus(201, send(env, "POST", "/api/v1/mall/admin/orders/" + orderNo + "/shipments",
                    adminToken, new JsonObject()
                            .put("carrierCode", "SF")
                            .put("carrierName", "顺丰速运")
                            .put("trackingNo", "SF-B2C-001")
                            .put("items", shipItems)));

            HttpResponse<String> completeResp = assertStatus(200, send(env, "POST",
                    "/api/v1/mall/orders/" + orderNo + "/complete", memberToken, null));
            JsonObject completed = new JsonObject(completeResp.body());
            CONTRACT.validateResponse(OPS.get("mallCompleteOrder"), completed);
            assertEquals("COMPLETED", completed.getJsonObject("order").getString("status"));
            assertNotNull(completed.getJsonObject("order").getString("settlementLedgerTxId"));

            Pool pool = MySqlPools.create(env.vertx, cfg.database());
            try {
                LedgerFacade ledger = new LedgerFacade(pool);
                ReconcileReport report = await(ledger.reconciliation().reconcile("mall-default"));
                assertTrue(report.balanced(), "B2C ledger must be balanced");
                assertEquals(20000L, accountBalance(pool, "MALL:SELF_OPERATED_REVENUE:1"));
                assertEquals(0L, accountBalance(pool, "MALL:PLATFORM_ESCROW_PAYABLE:1"));
            } finally {
                await(pool.close());
            }
        }
    }

    @Test
    void scenarios1To6B2b2cFullTradeLedgerOutboxConcurrencyAndIsolation(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path migrationsDir = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrationsDir = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        try (var env = new TestEnvironment(tempDir.resolve("s1-6-b2b2c"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", migrationsDir);
            env.migrateModule("mall-b2b2c", b2b2cMigrationsDir);
            await(env.setup.query("""
                    INSERT INTO mall_merchant (id, tenant_id, merchant_code, merchant_name, merchant_type, status)
                    VALUES (2, 'default', 'MCH_2', '严选商家二号', 'THIRD_PARTY', 'ACTIVE')
                    """).execute());
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            var cfg = startConfig(env, true);
            assertEquals(2, cfg.database().poolSize());
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String catId = createCategory(env, adminToken, "CAT_MKT", "全品类");

            // Create & approve Merchant 1 SKU (10000 cents, stock 10) and Merchant 2 SKU (10000 cents, stock 10)
            String skuM1 = createAndApproveB2b2cSku(env, adminToken, "1", catId, "SPU-M1", "SKU-M1", 10000L, 10L);
            String skuM2 = createAndApproveB2b2cSku(env, adminToken, "2", catId, "SPU-M2", "SKU-M2", 10000L, 10L);

            // Create SHARED 6000/4000 coupon template: threshold 15000, discount 2000 (1200 platform / 800 merchant)
            Instant validFrom = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
            Instant validTo = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS);
            HttpResponse<String> tplResp = assertStatus(201, send(env, "POST", "/api/v1/mall/admin/coupon-templates",
                    adminToken, new JsonObject()
                            .put("merchantId", "0")
                            .put("templateCode", "SHARED_20_OFF")
                            .put("name", "跨店满150减20联合券")
                            .put("discountType", "FIXED_AMOUNT")
                            .put("fundingParty", "SHARED")
                            .put("platformShareBps", 6000)
                            .put("thresholdCents", 15000)
                            .put("discountValue", 2000)
                            .put("maxDiscountCents", 0)
                            .put("totalQuota", 20)
                            .put("perMemberLimit", 5)
                            .put("validFrom", validFrom.toString())
                            .put("validTo", validTo.toString())));
            JsonObject tpl = new JsonObject(tplResp.body());
            CONTRACT.validateResponse(OPS.get("mallAdminCreateCouponTemplate"), tpl);
            String sharedTplId = tpl.getString("id");

            // Single-item 1000 off coupon for Scenario 4 & 5
            JsonObject tplSmall = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/coupon-templates",
                    adminToken, new JsonObject()
                            .put("merchantId", "0")
                            .put("templateCode", "PLAT_10_OFF")
                            .put("name", "平台10元立减券")
                            .put("discountType", "FIXED_AMOUNT")
                            .put("fundingParty", "PLATFORM")
                            .put("platformShareBps", 10000)
                            .put("thresholdCents", 5000)
                            .put("discountValue", 1000)
                            .put("maxDiscountCents", 0)
                            .put("totalQuota", 20)
                            .put("perMemberLimit", 5)
                            .put("validFrom", validFrom.toString())
                            .put("validTo", validTo.toString()))).body());
            String smallTplId = tplSmall.getString("id");

            // Register Member A and Member B
            String memberAToken = registerAndLoginMember(env, "13900139011", "买家A");
            String memberAId = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/members/me", memberAToken, null)).body()).getString("id");
            String memberBToken = registerAndLoginMember(env, "13900139012", "买家B");

            // Member A claims shared coupon + two small coupons
            JsonObject sharedCoupon = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/coupons/" + sharedTplId + "/claim", memberAToken, null)).body());
            CONTRACT.validateResponse(OPS.get("mallClaimCoupon"), sharedCoupon);
            String sharedCouponNo = sharedCoupon.getString("couponNo");

            String smallCoupon1 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/coupons/" + smallTplId + "/claim", memberAToken, null)).body()).getString("couponNo");
            String smallCoupon2 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/coupons/" + smallTplId + "/claim", memberAToken, null)).body()).getString("couponNo");

            // Verify coupon listing endpoint
            CONTRACT.validateResponse(OPS.get("mallListMyCoupons"), new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/coupons/mine?status=AVAILABLE", memberAToken, null)).body()));
            CONTRACT.validateResponse(OPS.get("mallAdminListCouponTemplates"), new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/admin/coupon-templates", adminToken, null)).body()));

            // === Scenario 1 & 2a: B2B2C Cart + Split + SHARED Promo + 4-concurrent Idempotency ===
            assertStatus(200, send(env, "PUT", "/api/v1/mall/cart/items", memberAToken,
                    new JsonObject().put("skuId", skuM1).put("quantity", 1).put("selected", true)));
            assertStatus(200, send(env, "PUT", "/api/v1/mall/cart/items", memberAToken,
                    new JsonObject().put("skuId", skuM2).put("quantity", 1).put("selected", true)));

            JsonObject preview = new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/orders/preview",
                    memberAToken, new JsonObject().put("fromCart", true).put("couponNo", sharedCouponNo))).body());
            CONTRACT.validateResponse(OPS.get("mallPreviewOrder"), preview);
            assertEquals(20000L, preview.getLong("goodsAmountCents"));
            assertEquals(2000L, preview.getLong("totalDiscountCents"));
            assertEquals(1200L, preview.getLong("platformDiscountCents"));
            assertEquals(800L, preview.getLong("merchantDiscountCents"));
            assertEquals(18000L, preview.getLong("payAmountCents"));
            assertEquals(2, preview.getJsonArray("groups").size());

            // Fire 4 concurrent placeOrder requests with the SAME idempotencyKey
            JsonObject placeReq = new JsonObject()
                    .put("idempotencyKey", "b2b2c-idem-shared-1")
                    .put("fromCart", true)
                    .put("couponNo", sharedCouponNo)
                    .put("payChannel", "MOCK_GATEWAY")
                    .put("receiverName", "李四")
                    .put("receiverMobile", "13900139011")
                    .put("receiverAddress", "北京市朝阳区100号");

            List<JsonObject> concurrentPlaced = fireConcurrentPlaceOrder(env, memberAToken, placeReq, 4);
            String payOrderNo1 = concurrentPlaced.getFirst().getJsonObject("payOrder").getString("payOrderNo");
            for (JsonObject res : concurrentPlaced) {
                CONTRACT.validateResponse(OPS.get("mallPlaceOrder"), res);
                assertEquals(payOrderNo1, res.getJsonObject("payOrder").getString("payOrderNo"));
                assertEquals(18000L, res.getJsonObject("payOrder").getLong("payAmountCents"));
                assertEquals(2, res.getJsonArray("orders").size());
            }

            // Extract M1 and M2 orderNos
            JsonObject firstRes = concurrentPlaced.getFirst();
            String orderNoM1 = firstRes.getJsonArray("orders").getJsonObject(0).getJsonObject("order").getString("orderNo");
            String orderNoM2 = firstRes.getJsonArray("orders").getJsonObject(1).getJsonObject("order").getString("orderNo");

            Pool pool = MySqlPools.create(env.vertx, cfg.database());
            try {
                LedgerFacade ledger = new LedgerFacade(pool);
                await(ledger.assets().registerAsset(new RegisterAssetCommand("CNY", "Chinese Yuan", 2, "¥")));

                // Verify DB conservation after 4-concurrent idempotent placement
                assertEquals(1L, countRows(pool, "SELECT COUNT(*) FROM mall_pay_order WHERE pay_order_no = ?", payOrderNo1));
                assertEquals(2L, countRows(pool, "SELECT COUNT(*) FROM mall_order WHERE pay_order_no = ?", payOrderNo1));
                assertEquals(2L, countRows(pool, "SELECT COUNT(*) FROM mall_order_promo_allocation WHERE pay_order_no = ?",
                        payOrderNo1));
                assertEquals(1L, countRows(pool, "SELECT COUNT(*) FROM sys_outbox_event WHERE biz_key = ?",
                        "ORDER_TIMEOUT:" + payOrderNo1));
                assertEquals(1L, queryLong(pool, "SELECT reserved_qty FROM mall_inventory WHERE sku_id = ?",
                        Long.parseLong(skuM1)));
                assertEquals(1L, queryLong(pool, "SELECT reserved_qty FROM mall_inventory WHERE sku_id = ?",
                        Long.parseLong(skuM2)));
                assertEquals("LOCKED", queryString(pool, "SELECT status FROM mall_user_coupon WHERE coupon_no = ?",
                        sharedCouponNo));

                // === Scenario 2b: Atomic Rollback on Insufficient Stock & Insufficient Balance ===
                // Stock failure (qty=99 > available 9) using smallCoupon1
                HttpResponse<String> stockFailResp = assertStatus(409, send(env, "POST", "/api/v1/mall/orders",
                        memberAToken, new JsonObject()
                                .put("idempotencyKey", "rollback-stock-fail")
                                .put("items", new JsonArray().add(new JsonObject().put("skuId", skuM1).put("quantity", 99)))
                                .put("couponNo", smallCoupon1)
                                .put("payChannel", "MOCK_GATEWAY")
                                .put("receiverName", "李四")
                                .put("receiverMobile", "13900139011")
                                .put("receiverAddress", "北京")));
                assertEquals("MALL_INSUFFICIENT_STOCK", new JsonObject(stockFailResp.body()).getString("errorCode"));
                assertEquals(0L, countRows(pool, "SELECT COUNT(*) FROM mall_pay_order WHERE idempotency_key = ?",
                        "rollback-stock-fail"));
                assertEquals("AVAILABLE", queryString(pool, "SELECT status FROM mall_user_coupon WHERE coupon_no = ?",
                        smallCoupon1));
                assertEquals(0L, countRows(pool, "SELECT COUNT(*) FROM sys_outbox_event WHERE biz_key LIKE ?",
                        "ORDER_TIMEOUT:%") - 1L);

                // Balance failure (buyer balance = 0, payAmount = 9000) using smallCoupon1 -> full rollback
                HttpResponse<String> balFailResp = assertStatus(409, send(env, "POST", "/api/v1/mall/orders",
                        memberAToken, new JsonObject()
                                .put("idempotencyKey", "rollback-bal-fail")
                                .put("items", new JsonArray().add(new JsonObject().put("skuId", skuM1).put("quantity", 1)))
                                .put("couponNo", smallCoupon1)
                                .put("payChannel", "LEDGER_BALANCE")
                                .put("receiverName", "李四")
                                .put("receiverMobile", "13900139011")
                                .put("receiverAddress", "北京")));
                assertEquals("MALL_INSUFFICIENT_BALANCE", new JsonObject(balFailResp.body()).getString("errorCode"));
                assertEquals(0L, countRows(pool, "SELECT COUNT(*) FROM mall_pay_order WHERE idempotency_key = ?",
                        "rollback-bal-fail"));
                assertEquals(1L, queryLong(pool, "SELECT reserved_qty FROM mall_inventory WHERE sku_id = ?",
                        Long.parseLong(skuM1)));
                assertEquals("AVAILABLE", queryString(pool, "SELECT status FROM mall_user_coupon WHERE coupon_no = ?",
                        smallCoupon1));
                assertEquals(0L, countRows(pool, "SELECT COUNT(*) FROM ledger_hold"));

                // === Scenario 3: Gateway Signature Verification + Callback Double-Entry + Replay ===
                JsonObject validCb = new JsonObject()
                        .put("payOrderNo", payOrderNo1)
                        .put("gatewayTradeNo", "GW-B2B2C-001")
                        .put("paidAmountCents", 18000L)
                        .put("currency", "CNY")
                        .put("status", "SUCCEEDED");
                // Tampered signature -> 401
                HttpResponse<String> badSig = assertStatus(401,
                        sendSignedCallback(env, "MOCK_GATEWAY", validCb, "deadbeef0000"));
                assertEquals("MALL_PAYMENT_SIGNATURE_INVALID", new JsonObject(badSig.body()).getString("errorCode"));

                // Tampered amount with valid signature -> 409 PAYMENT_AMOUNT_MISMATCH
                JsonObject badAmtCb = validCb.copy().put("paidAmountCents", 17999L);
                HttpResponse<String> badAmtResp = assertStatus(409,
                        sendSignedCallback(env, "MOCK_GATEWAY", badAmtCb, null));
                assertEquals("MALL_PAYMENT_AMOUNT_MISMATCH", new JsonObject(badAmtResp.body()).getString("errorCode"));

                // Valid callback -> PAID + inventory confirmed + coupon USED + balanced ledger
                HttpResponse<String> cbOk = assertStatus(200,
                        sendSignedCallback(env, "MOCK_GATEWAY", validCb, null));
                JsonObject cbOkJson = new JsonObject(cbOk.body());
                CONTRACT.validateResponse(OPS.get("mallPaymentCallback"), cbOkJson);
                assertFalse(cbOkJson.getBoolean("idempotentReplay"));
                assertEquals("PAID", cbOkJson.getJsonObject("payOrder").getString("status"));

                assertEquals(1L, queryLong(pool, "SELECT sold_qty FROM mall_inventory WHERE sku_id = ?",
                        Long.parseLong(skuM1)));
                assertEquals(1L, queryLong(pool, "SELECT sold_qty FROM mall_inventory WHERE sku_id = ?",
                        Long.parseLong(skuM2)));
                assertEquals("USED", queryString(pool, "SELECT status FROM mall_user_coupon WHERE coupon_no = ?",
                        sharedCouponNo));
                assertEquals(18000L, accountBalance(pool, "MALL:PLATFORM_CASH_CLEARING:1"));
                assertEquals(9000L, accountBalance(pool, "MALL:PLATFORM_ESCROW_PAYABLE:1"));
                assertEquals(9000L, accountBalance(pool, "MALL:PLATFORM_ESCROW_PAYABLE:2"));
                assertTrue(await(ledger.reconciliation().reconcile("mall-default")).balanced());

                long txCountAfterPay = countRows(pool, "SELECT COUNT(*) FROM ledger_tx");
                // Replay callback -> idempotentReplay = true, zero duplicate ledger tx
                JsonObject cbReplay = new JsonObject(assertStatus(200,
                        sendSignedCallback(env, "MOCK_GATEWAY", validCb, null)).body());
                assertTrue(cbReplay.getBoolean("idempotentReplay"));
                assertEquals(txCountAfterPay, countRows(pool, "SELECT COUNT(*) FROM ledger_tx"));

                // === Scenario 4: LEDGER_BALANCE Four-in-One Loop (Fund -> Hold -> Cancel -> Re-order -> PayBalance) ===
                long memberIdLong = Long.parseLong(memberAId);
                Account fundingAcct = await(ledger.accounts().createOrGetAccount(new CreateAccountCommand(
                        "mall-default", "MALL:FUNDING:1", "Test Funding Source", "CNY",
                        AccountType.ASSET, Direction.DEBIT, "PLATFORM", "1", OverdraftPolicy.ALLOW, null)));
                Account buyerAcct = await(ledger.accounts().createOrGetAccount(new CreateAccountCommand(
                        "mall-default", LedgerGateMallLedgerPort.accountCode("BUYER_BALANCE", memberIdLong),
                        "Buyer Balance #" + memberIdLong, "CNY",
                        AccountType.LIABILITY, Direction.CREDIT, "MEMBER", memberAId, OverdraftPolicy.FORBID, null)));
                await(ledger.posting().postTransaction(new PostTxCommand(
                        "mall-default", "seed-buyer-" + memberAId, TxType.GRANT,
                        List.of(
                                new EntryCommand(fundingAcct.id(), "CNY", Direction.DEBIT, 20000L),
                                new EntryCommand(buyerAcct.id(), "CNY", Direction.CREDIT, 20000L)),
                        "TOPUP", memberAId, "Seed member balance", null, "test")));

                // Place order with LEDGER_BALANCE + smallCoupon1 (10000 - 1000 = 9000 hold)
                JsonObject balPlace1 = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                        memberAToken, new JsonObject()
                                .put("idempotencyKey", "bal-order-cancel-1")
                                .put("items", new JsonArray().add(new JsonObject().put("skuId", skuM1).put("quantity", 1)))
                                .put("couponNo", smallCoupon1)
                                .put("payChannel", "LEDGER_BALANCE")
                                .put("receiverName", "李四")
                                .put("receiverMobile", "13900139011")
                                .put("receiverAddress", "北京"))).body());
                String balPayNo1 = balPlace1.getJsonObject("payOrder").getString("payOrderNo");
                String holdId1 = balPlace1.getJsonObject("payOrder").getString("ledgerHoldId");
                assertNotNull(holdId1);

                Account afterHold = await(ledger.accounts().getAccount("mall-default", buyerAcct.id()));
                assertEquals(20000L, afterHold.balance());
                assertEquals(9000L, afterHold.frozen());

                // Cancel -> inventory released, coupon restored AVAILABLE, ledger hold VOIDED
                HttpResponse<String> cancelResp = assertStatus(200, send(env, "POST",
                        "/api/v1/mall/pay-orders/" + balPayNo1 + "/cancel", memberAToken, null));
                CONTRACT.validateResponse(OPS.get("mallCancelPayOrder"), new JsonObject(cancelResp.body()));
                assertEquals("CLOSED", new JsonObject(cancelResp.body()).getString("status"));
                assertEquals("AVAILABLE", queryString(pool, "SELECT status FROM mall_user_coupon WHERE coupon_no = ?",
                        smallCoupon1));
                assertEquals(9L, queryLong(pool, "SELECT available_qty FROM mall_inventory WHERE sku_id = ?",
                        Long.parseLong(skuM1)));
                assertEquals(0L, queryLong(pool, "SELECT reserved_qty FROM mall_inventory WHERE sku_id = ?",
                        Long.parseLong(skuM1)));
                assertEquals("VOIDED", queryString(pool, "SELECT status FROM ledger_hold WHERE id = ?",
                        Long.parseLong(holdId1)));
                assertEquals(0L, await(ledger.accounts().getAccount("mall-default", buyerAcct.id())).frozen());

                // Re-order with restored smallCoupon1 and confirm balance payment
                JsonObject balPlace2 = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                        memberAToken, new JsonObject()
                                .put("idempotencyKey", "bal-order-pay-2")
                                .put("items", new JsonArray().add(new JsonObject().put("skuId", skuM1).put("quantity", 1)))
                                .put("couponNo", smallCoupon1)
                                .put("payChannel", "LEDGER_BALANCE")
                                .put("receiverName", "李四")
                                .put("receiverMobile", "13900139011")
                                .put("receiverAddress", "北京"))).body());
                String balPayNo2 = balPlace2.getJsonObject("payOrder").getString("payOrderNo");
                String holdId2 = balPlace2.getJsonObject("payOrder").getString("ledgerHoldId");

                HttpResponse<String> payBalResp = assertStatus(200, send(env, "POST",
                        "/api/v1/mall/pay-orders/" + balPayNo2 + "/pay-balance", memberAToken, null));
                JsonObject payBalJson = new JsonObject(payBalResp.body());
                CONTRACT.validateResponse(OPS.get("mallConfirmBalancePayment"), payBalJson);
                assertEquals("PAID", payBalJson.getJsonObject("payOrder").getString("status"));
                assertEquals("USED", queryString(pool, "SELECT status FROM mall_user_coupon WHERE coupon_no = ?",
                        smallCoupon1));
                assertEquals("SETTLED", queryString(pool, "SELECT status FROM ledger_hold WHERE id = ?",
                        Long.parseLong(holdId2)));

                Account afterSettle = await(ledger.accounts().getAccount("mall-default", buyerAcct.id()));
                assertEquals(11000L, afterSettle.balance());
                assertEquals(0L, afterSettle.frozen());
                assertTrue(await(ledger.reconciliation().reconcile("mall-default")).balanced());

                // === Scenario 5: Outbox Real Delayed Timeout Close (ttlSeconds=1) ===
                JsonObject timeoutPlace = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                        memberAToken, new JsonObject()
                                .put("idempotencyKey", "outbox-timeout-order-1")
                                .put("items", new JsonArray().add(new JsonObject().put("skuId", skuM2).put("quantity", 1)))
                                .put("couponNo", smallCoupon2)
                                .put("payChannel", "LEDGER_BALANCE")
                                .put("ttlSeconds", 1)
                                .put("receiverName", "李四")
                                .put("receiverMobile", "13900139011")
                                .put("receiverAddress", "北京"))).body());
                String timeoutPayNo = timeoutPlace.getJsonObject("payOrder").getString("payOrderNo");
                String timeoutHoldId = timeoutPlace.getJsonObject("payOrder").getString("ledgerHoldId");

                waitUntil(() -> "CLOSED".equals(queryString(pool,
                        "SELECT status FROM mall_pay_order WHERE pay_order_no = ?", timeoutPayNo))
                        && "DONE".equals(queryString(pool,
                        "SELECT status FROM sys_outbox_event WHERE biz_key = ?", "ORDER_TIMEOUT:" + timeoutPayNo)),
                        12_000L);

                assertEquals("PAYMENT_TIMEOUT", queryString(pool,
                        "SELECT close_reason FROM mall_pay_order WHERE pay_order_no = ?", timeoutPayNo));
                assertEquals("CLOSED", queryString(pool,
                        "SELECT status FROM mall_order WHERE pay_order_no = ?", timeoutPayNo));
                assertEquals(9L, queryLong(pool, "SELECT available_qty FROM mall_inventory WHERE sku_id = ?",
                        Long.parseLong(skuM2)));
                assertEquals("AVAILABLE", queryString(pool, "SELECT status FROM mall_user_coupon WHERE coupon_no = ?",
                        smallCoupon2));
                assertEquals("VOIDED", queryString(pool, "SELECT status FROM ledger_hold WHERE id = ?",
                        Long.parseLong(timeoutHoldId)));
                assertEquals(0L, await(ledger.accounts().getAccount("mall-default", buyerAcct.id())).frozen());

                // === Scenario 6a: Concurrent Race - Payment Callback vs Timeout Close ===
                JsonObject racePlace = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                        memberAToken, new JsonObject()
                                .put("idempotencyKey", "race-cb-vs-timeout")
                                .put("items", new JsonArray().add(new JsonObject().put("skuId", skuM2).put("quantity", 1)))
                                .put("couponNo", smallCoupon2)
                                .put("payChannel", "MOCK_GATEWAY")
                                .put("ttlSeconds", 120)
                                .put("receiverName", "李四")
                                .put("receiverMobile", "13900139011")
                                .put("receiverAddress", "北京"))).body());
                String racePayNo = racePlace.getJsonObject("payOrder").getString("payOrderNo");

                OrderService orderService = env.application == null ? null
                        : OrderService.create(
                        pool,
                        io.ledgermall.core.service.InventoryService.create(pool, new B2b2cMerchantScopePolicy()),
                        new B2b2cMerchantScopePolicy(),
                        new io.ledgermall.b2b2c.B2b2cGovernancePolicy(),
                        new io.ledgermall.b2b2c.B2b2cOrderSplitStrategy(),
                        new io.ledgermall.b2b2c.B2b2cPromoAllocationStrategy(),
                        new io.ledgermall.b2b2c.B2b2cSettlementStrategy(),
                        io.ledgermall.core.spi.PaymentGatewayRegistry.of(List.of(new MockPaymentGateway(PAYMENT_SECRET))),
                        new LedgerGateMallLedgerPort(ledger, null),
                        (conn, topic, bizKey, payloadJson, availableAt) -> FutureHelper.noopOutbox(
                                new io.adminplatform.persistence.OutboxRepository(pool), conn, topic, bizKey,
                                payloadJson, availableAt),
                        new io.adminplatform.infra.BizIdGenerator());

                JsonObject raceCb = new JsonObject()
                        .put("payOrderNo", racePayNo)
                        .put("gatewayTradeNo", "GW-RACE-001")
                        .put("paidAmountCents", 9000L)
                        .put("currency", "CNY")
                        .put("status", "SUCCEEDED");

                long expectedRaceEscrow2;
                var raceGate = new CountDownLatch(1);
                var executor = Executors.newFixedThreadPool(2);
                try {
                    var cbFuture = CompletableFuture.supplyAsync(() -> {
                        try {
                            raceGate.await();
                            return sendSignedCallback(env, "MOCK_GATEWAY", raceCb, null);
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    }, executor);
                    var closeFuture = CompletableFuture.supplyAsync(() -> {
                        try {
                            raceGate.await();
                            return await(orderService.timeoutClosePayOrder(MallScope.system("default"), racePayNo));
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    }, executor);
                    raceGate.countDown();
                    HttpResponse<String> cbRaceResp = cbFuture.get(15, TimeUnit.SECONDS);
                    var closeRaceRes = closeFuture.get(15, TimeUnit.SECONDS);

                    String finalPayStatus = queryString(pool,
                            "SELECT status FROM mall_pay_order WHERE pay_order_no = ?", racePayNo);
                    if ("PAID".equals(finalPayStatus)) {
                        assertEquals(200, cbRaceResp.statusCode());
                        assertFalse(closeRaceRes.closed());
                        assertEquals("USED", queryString(pool,
                                "SELECT status FROM mall_user_coupon WHERE coupon_no = ?", smallCoupon2));
                        expectedRaceEscrow2 = 9000L;
                    } else {
                        assertEquals("CLOSED", finalPayStatus);
                        assertEquals(409, cbRaceResp.statusCode());
                        assertTrue(closeRaceRes.closed());
                        assertEquals("AVAILABLE", queryString(pool,
                                "SELECT status FROM mall_user_coupon WHERE coupon_no = ?", smallCoupon2));
                        expectedRaceEscrow2 = 0L;
                    }
                    assertTrue(await(ledger.reconciliation().reconcile("mall-default")).balanced());
                } finally {
                    executor.shutdownNow();
                }

                // === Scenario 6b: Ship & Complete Merchant-2 Sub-Order (Caliber B 500 bps Commission Split) ===
                JsonObject m2Item0 = firstRes.getJsonArray("orders").getJsonObject(1)
                        .getJsonArray("items").getJsonObject(0);
                assertStatus(201, send(env, "POST", "/api/v1/mall/admin/orders/" + orderNoM2 + "/shipments",
                        adminToken, new JsonObject()
                                .put("carrierCode", "JD")
                                .put("carrierName", "京东物流")
                                .put("trackingNo", "JD-M2-001")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", m2Item0.getString("id"))
                                        .put("quantity", m2Item0.getInteger("quantity"))))));

                HttpResponse<String> completeResp = assertStatus(200, send(env, "POST",
                        "/api/v1/mall/orders/" + orderNoM2 + "/complete", memberAToken, null));
                JsonObject completedM2 = new JsonObject(completeResp.body());
                CONTRACT.validateResponse(OPS.get("mallCompleteOrder"), completedM2);
                assertEquals("COMPLETED", completedM2.getJsonObject("order").getString("status"));
                assertNotNull(completedM2.getJsonObject("order").getString("settlementLedgerTxId"));

                // Caliber B: grossBase = 9000 + 600 = 9600; 9600 * 500 / 10000 = 480 commission, 9120 merchant net
                assertEquals(600L, accountBalance(pool, "MALL:PLATFORM_PROMO_EXPENSE:1"));
                assertEquals(480L, accountBalance(pool, "MALL:PLATFORM_COMMISSION_REVENUE:1"));
                assertEquals(9120L, accountBalance(pool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:2"));
                assertEquals(expectedRaceEscrow2, accountBalance(pool, "MALL:PLATFORM_ESCROW_PAYABLE:2"));
                assertTrue(await(ledger.reconciliation().reconcile("mall-default")).balanced());

                // === Scenario 6c: Member & Merchant Isolation ===
                // Member A can view own orders & details; Member B gets 404
                CONTRACT.validateResponse(OPS.get("mallListMyOrders"), new JsonObject(assertStatus(200,
                        send(env, "GET", "/api/v1/mall/orders", memberAToken, null)).body()));
                CONTRACT.validateResponse(OPS.get("mallGetMyOrder"), new JsonObject(assertStatus(200,
                        send(env, "GET", "/api/v1/mall/orders/" + orderNoM2, memberAToken, null)).body()));
                assertStatus(404, send(env, "GET", "/api/v1/mall/orders/" + orderNoM2, memberBToken, null));

                // B-end HTTP admin endpoints
                CONTRACT.validateResponse(OPS.get("mallAdminListOrders"), new JsonObject(assertStatus(200,
                        send(env, "GET", "/api/v1/mall/admin/orders?merchantId=2", adminToken, null)).body()));
                CONTRACT.validateResponse(OPS.get("mallAdminGetOrder"), new JsonObject(assertStatus(200,
                        send(env, "GET", "/api/v1/mall/admin/orders/" + orderNoM2, adminToken, null)).body()));

                // MERCHANT_PORTAL cross-merchant isolation via OrderService
                MallScope m2Scope = MallScope.merchant("default", 2L, MallChannel.MERCHANT_PORTAL, 200L);
                var m2Page = await(orderService.listAdminOrders(m2Scope, new ListOrdersQuery(null, null, null, null, 1, 20)));
                assertTrue(m2Page.items().stream().allMatch(o -> o.merchantId() == 2L));
                OrderDetail m2Detail = await(orderService.getAdminOrder(m2Scope, orderNoM2));
                assertEquals(2L, m2Detail.order().merchantId());

                Exception crossThrown = assertThrows(Exception.class,
                        () -> await(orderService.getAdminOrder(m2Scope, orderNoM1)));
                Throwable crossCause = crossThrown.getCause() != null ? crossThrown.getCause() : crossThrown;
                assertInstanceOf(MallException.class, crossCause);
                assertEquals(MallErrorCode.MERCHANT_SCOPE_DENIED, ((MallException) crossCause).code());
            } finally {
                await(pool.close());
            }
        }
    }

    private io.adminplatform.runtime.AppConfig startConfig(TestEnvironment env) {
        return startConfig(env, false);
    }

    private io.adminplatform.runtime.AppConfig startConfig(TestEnvironment env, boolean b2b2c) {
        var settings = new java.util.LinkedHashMap<String, String>();
        settings.put("MYSQL_POOL_SIZE", "2");
        settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
        settings.put("OUTBOX_POLL_INTERVAL_MS", "150");
        settings.put("APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET);
        settings.put("APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix);
        settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");
        if (b2b2c) {
            settings.put("APP_MODULE_MALL_MERCHANT_JWT_SECRET",
                    "merchant-jwt-secret-" + env.suffix + "-" + env.suffix);
            settings.put("APP_MODULE_MALL_MERCHANT_CRYPTO_KEY",
                    java.util.Base64.getEncoder().encodeToString(
                            "0123456789abcdef0123456789abcdef".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }
        return env.config(env.port, false, settings);
    }

    private List<JsonObject> fireConcurrentPlaceOrder(TestEnvironment env, String memberToken,
                                                      JsonObject reqBody, int concurrency) throws Exception {
        var gate = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(concurrency);
        try {
            var futures = new ArrayList<CompletableFuture<HttpResponse<String>>>(concurrency);
            for (int i = 0; i < concurrency; i++) {
                futures.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        gate.await();
                        return send(env, "POST", "/api/v1/mall/orders", memberToken, reqBody);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }, executor));
            }
            gate.countDown();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(20, TimeUnit.SECONDS);
            var results = new ArrayList<JsonObject>(concurrency);
            for (var f : futures) {
                HttpResponse<String> resp = f.get();
                assertEquals(201, resp.statusCode(), resp.body());
                results.add(new JsonObject(resp.body()));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    private String createAndApproveB2b2cSku(TestEnvironment env, String adminToken, String merchantId,
                                            String categoryId, String spuCode, String skuCode,
                                            long priceCents, long initialStock) throws Exception {
        JsonObject spuResp = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/spus",
                adminToken, new JsonObject()
                        .put("merchantId", merchantId)
                        .put("spuCode", spuCode)
                        .put("categoryId", categoryId)
                        .put("title", "商品-" + spuCode)
                        .put("itemType", "PHYSICAL")
                        .put("skus", new JsonArray().add(new JsonObject()
                                .put("skuCode", skuCode)
                                .put("skuName", "标准")
                                .put("spec", new JsonObject().put("edition", skuCode))
                                .put("salePriceCents", priceCents)
                                .put("initialStock", initialStock))))).body());
        String spuId = spuResp.getJsonObject("spu").getString("id");
        String skuId = spuResp.getJsonArray("skus").getJsonObject(0).getString("id");
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish", adminToken, null));
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/audit", adminToken,
                new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));
        return skuId;
    }

    private String createCategory(TestEnvironment env, String adminToken, String code, String name) throws Exception {
        JsonObject resp = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/categories",
                adminToken, new JsonObject().put("parentId", "0").put("categoryCode", code).put("name", name))).body());
        return resp.getString("id");
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        HttpResponse<String> resp = assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword)));
        return new JsonObject(resp.body()).getString("accessToken");
    }

    private String registerAndLoginMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile).put("password", "Secret123!").put("nickname", nickname).put("channel", "H5")));
        HttpResponse<String> login = assertStatus(200, send(env, "POST", "/api/v1/mall/auth/login", null,
                new JsonObject().put("mobile", mobile).put("password", "Secret123!").put("channel", "H5")));
        return new JsonObject(login.body()).getString("accessToken");
    }

    private HttpResponse<String> sendSignedCallback(TestEnvironment env, String channel, JsonObject payload,
                                                    String overrideSignature) throws Exception {
        String rawBody = payload.encode();
        String sig = overrideSignature != null ? overrideSignature : MockPaymentGateway.sign(PAYMENT_SECRET, rawBody);
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port
                        + "/api/v1/mall/payments/callback/" + channel))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header(MockPaymentGateway.SIGNATURE_HEADER, sig)
                .POST(HttpRequest.BodyPublishers.ofString(rawBody))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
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
        return queryLong(pool, "SELECT balance FROM ledger_account WHERE ledger_code = 'mall-default' AND account_code = ?",
                accountCode);
    }

    private static long countRows(Pool pool, String sql, Object... args) throws Exception {
        return await(pool.preparedQuery(sql).execute(Tuple.wrap(args))).iterator().next().getLong(0);
    }

    private static long queryLong(Pool pool, String sql, Object... args) throws Exception {
        Row row = await(pool.preparedQuery(sql).execute(Tuple.wrap(args))).iterator().next();
        return row.getLong(0);
    }

    private static String queryString(Pool pool, String sql, Object... args) throws Exception {
        Row row = await(pool.preparedQuery(sql).execute(Tuple.wrap(args))).iterator().next();
        return row.getString(0);
    }

    private static void waitUntil(Check check, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (check.ok()) {
                return;
            }
            Thread.sleep(100);
        }
        fail("Condition was not satisfied within " + timeoutMs + " ms");
    }

    @FunctionalInterface
    private interface Check {
        boolean ok() throws Exception;
    }

    private static final class FutureHelper {
        static io.vertx.core.Future<Long> noopOutbox(io.adminplatform.persistence.OutboxRepository repo,
                                                     io.vertx.sqlclient.SqlConnection conn,
                                                     String topic, String bizKey, String payloadJson,
                                                     Instant availableAt) {
            return repo.append(conn, new io.adminplatform.api.OutboxPublishRequest(
                    topic, bizKey, new JsonObject(payloadJson), availableAt, 8, null));
        }
    }
}
