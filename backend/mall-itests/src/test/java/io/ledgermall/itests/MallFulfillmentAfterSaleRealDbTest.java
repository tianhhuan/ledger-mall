package io.ledgermall.itests;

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
import io.ledger.core.model.TxType;
import io.ledgermall.b2b2c.B2b2cGovernancePolicy;
import io.ledgermall.b2b2c.B2b2cMerchantScopePolicy;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.core.command.ArbitrateAfterSaleCommand;
import io.ledgermall.core.command.CreateShipmentCommand;
import io.ledgermall.core.command.CreateShipmentItemInput;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AfterSaleDecision;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.ShipmentService;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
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
 * Real MySQL 8.4 + Redis 7.4 (MYSQL_POOL_SIZE=2) integration suite verifying all 6 Slice 1.4 scenarios:
 * 1. Regional shipping templates & free-shipping thresholds;
 * 2. Multi-parcel split shipments, overship protection & cross-merchant isolation;
 * 3. B2C pre-shipment REFUND_ONLY direct to platform + dual-channel refund + inventory restock;
 * 4. B2B2C merchant review -> reject -> escalate -> platform arbitrate -> return -> confirm receipt Caliber B clawback;
 * 5. B2B2C merchant review timeout -> Outbox auto-escalation to PLATFORM_ARBITRATING;
 * 6. Multiple partial refunds zero-tail-loss & 4-account zeroing + concurrent anti-over-refund + idempotency.
 */
final class MallFulfillmentAfterSaleRealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-payment-hmac-secret-32-bytes";
    private static final Contract CONTRACT = Contract.load(List.of("META-INF/contracts/mall-core.json"));
    private static final Map<String, Contract.Operation> OPS = CONTRACT.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Test
    void scenario3B2cPreShipmentRefundOnlyDualChannelAndRestock(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path migrationsDir = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrationsDir = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");

        try (var env = new TestEnvironment(tempDir.resolve("s3-b2c-as"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", migrationsDir);
            env.migrateModule("mall-b2c", b2cMigrationsDir);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            var cfg = startConfig(env);
            assertEquals(2, cfg.database().poolSize());
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String catId = createCategory(env, adminToken, "CAT_B2C_AS", "自营百货");

            JsonObject spuResp = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/spus",
                    adminToken, new JsonObject()
                            .put("spuCode", "SPU-B2C-AS1")
                            .put("categoryId", catId)
                            .put("title", "B2C直退测试商品")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(new JsonObject()
                                    .put("skuCode", "SKU-B2C-AS1")
                                    .put("skuName", "标准装")
                                    .put("spec", new JsonObject().put("size", "M"))
                                    .put("salePriceCents", 5000)
                                    .put("initialStock", 10))))).body());
            String spuId = spuResp.getJsonObject("spu").getString("id");
            String skuId = spuResp.getJsonArray("skus").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish", adminToken, null));

            String memberToken = registerAndLoginMember(env, "13700137001", "B2C售后买家");
            String memberId = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/members/me", memberToken, null)).body()).getString("id");

            // Order A via MOCK_GATEWAY (5000 * 2 = 10000)
            JsonObject placedGw = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "b2c-as-gw-1")
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", 2)))
                            .put("payChannel", "MOCK_GATEWAY")
                            .put("receiverName", "王五")
                            .put("receiverMobile", "13700137001")
                            .put("receiverAddress", "上海"))).body());
            String gwPayNo = placedGw.getJsonObject("payOrder").getString("payOrderNo");
            String gwOrderNo = placedGw.getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            String gwItemId = placedGw.getJsonArray("orders").getJsonObject(0)
                    .getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(200, sendSignedCallback(env, "MOCK_GATEWAY", new JsonObject()
                    .put("payOrderNo", gwPayNo)
                    .put("gatewayTradeNo", "GW-AS-B2C-1")
                    .put("paidAmountCents", 10000L)
                    .put("currency", "CNY")
                    .put("status", "SUCCEEDED")));

            // Apply REFUND_ONLY (1 unit = 5000) -> direct to PLATFORM_REVIEWING
            JsonObject asGw = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/after-sales",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "as-b2c-gw-1")
                            .put("orderNo", gwOrderNo)
                            .put("afterSaleType", "REFUND_ONLY")
                            .put("reasonCode", "BUYER_CANCEL")
                            .put("description", "未发货直接退款")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", gwItemId).put("quantity", 1))))).body());
            CONTRACT.validateResponse(OPS.get("mallApplyAfterSale"), asGw);
            String asGwNo = asGw.getJsonObject("afterSale").getString("afterSaleNo");
            assertEquals("PLATFORM_REVIEWING", asGw.getJsonObject("afterSale").getString("status"));

            // Platform arbitrates APPROVE -> auto-refunds via MockPaymentGateway + restocks 1 unit
            JsonObject refundedGw = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/after-sales/" + asGwNo + "/arbitrate",
                    adminToken, new JsonObject().put("decision", "APPROVE").put("remark", "平台同意退款"))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminArbitrateAfterSale"), refundedGw);
            assertEquals("REFUNDED", refundedGw.getJsonObject("afterSale").getString("status"));
            assertTrue(refundedGw.getJsonObject("afterSale").getString("gatewayRefundNo").startsWith("GWREF-"));
            assertEquals(5000L, refundedGw.getJsonObject("afterSale").getLong("refundBuyerCents"));

            // Seed buyer balance & test LEDGER_BALANCE order B (5000 * 1 = 5000)
            Pool pool = MySqlPools.create(env.vertx, cfg.database());
            try {
                LedgerFacade ledger = new LedgerFacade(pool);
                await(ledger.assets().registerAsset(new RegisterAssetCommand("CNY", "Chinese Yuan", 2, "¥")));
                Account fundingAcct = await(ledger.accounts().createOrGetAccount(new CreateAccountCommand(
                        "mall-default", "MALL:FUNDING:1", "Funding", "CNY",
                        AccountType.ASSET, Direction.DEBIT, "PLATFORM", "1", OverdraftPolicy.ALLOW, null)));
                Account buyerAcct = await(ledger.accounts().createOrGetAccount(new CreateAccountCommand(
                        "mall-default", LedgerGateMallLedgerPort.accountCode("BUYER_BALANCE", Long.parseLong(memberId)),
                        "Buyer Balance", "CNY",
                        AccountType.LIABILITY, Direction.CREDIT, "MEMBER", memberId, OverdraftPolicy.FORBID, null)));
                await(ledger.posting().postTransaction(new PostTxCommand(
                        "mall-default", "seed-s3-buyer-" + memberId, TxType.GRANT,
                        List.of(
                                new EntryCommand(fundingAcct.id(), "CNY", Direction.DEBIT, 10000L),
                                new EntryCommand(buyerAcct.id(), "CNY", Direction.CREDIT, 10000L)),
                        "TOPUP", memberId, "Seed", null, "test")));

                JsonObject placedBal = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                        memberToken, new JsonObject()
                                .put("idempotencyKey", "b2c-as-bal-1")
                                .put("items", new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", 1)))
                                .put("payChannel", "LEDGER_BALANCE")
                                .put("receiverName", "王五")
                                .put("receiverMobile", "13700137001")
                                .put("receiverAddress", "上海"))).body());
                String balPayNo = placedBal.getJsonObject("payOrder").getString("payOrderNo");
                String balOrderNo = placedBal.getJsonArray("orders").getJsonObject(0)
                        .getJsonObject("order").getString("orderNo");
                String balItemId = placedBal.getJsonArray("orders").getJsonObject(0)
                        .getJsonArray("items").getJsonObject(0).getString("id");
                assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + balPayNo + "/pay-balance",
                        memberToken, null));
                assertEquals(5000L, await(ledger.accounts().getAccount("mall-default", buyerAcct.id())).balance());

                JsonObject asBal = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/after-sales",
                        memberToken, new JsonObject()
                                .put("idempotencyKey", "as-b2c-bal-1")
                                .put("orderNo", balOrderNo)
                                .put("afterSaleType", "REFUND_ONLY")
                                .put("reasonCode", "BUYER_CANCEL")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", balItemId).put("quantity", 1))))).body());
                String asBalNo = asBal.getJsonObject("afterSale").getString("afterSaleNo");
                assertEquals("PLATFORM_REVIEWING", asBal.getJsonObject("afterSale").getString("status"));

                JsonObject refundedBal = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/after-sales/" + asBalNo + "/arbitrate",
                        adminToken, new JsonObject().put("decision", "APPROVE"))).body());
                assertEquals("REFUNDED", refundedBal.getJsonObject("afterSale").getString("status"));
                assertNull(refundedBal.getJsonObject("afterSale").getString("gatewayRefundNo"));

                // Verify buyer balance restored to 10000, PLATFORM_REFUND_PAYABLE = 5000, stock restocked to 9, logs exist
                assertEquals(10000L, await(ledger.accounts().getAccount("mall-default", buyerAcct.id())).balance());
                assertEquals(5000L, accountBalance(pool, "MALL:PLATFORM_REFUND_PAYABLE:1"));
                assertEquals(9L, queryLong(pool, "SELECT available_qty FROM mall_inventory WHERE sku_id = ?",
                        Long.parseLong(skuId)));
                assertEquals(2L, countRows(pool,
                        "SELECT COUNT(*) FROM mall_inventory_log WHERE sku_id = ? AND change_type = 'REFUND_RESTOCK'",
                        Long.parseLong(skuId)));
                assertTrue(await(ledger.reconciliation().reconcile("mall-default")).balanced());
            } finally {
                await(pool.close());
            }
        }
    }

    @Test
    void scenarios12456B2b2cShippingShipmentsAfterSaleTimeoutAndPartialRefunds(@TempDir Path tempDir)
            throws Exception {
        TestEnvironment.requireServices();
        Path migrationsDir = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrationsDir = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        try (var env = new TestEnvironment(tempDir.resolve("s12456-b2b2c"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", migrationsDir);
            env.migrateModule("mall-b2b2c", b2b2cMigrationsDir);
            await(env.setup.query("""
                    INSERT INTO mall_merchant (id, tenant_id, merchant_code, merchant_name, merchant_type, status)
                    VALUES (2, 'default', 'MCH_2', '严选二号商户', 'THIRD_PARTY', 'ACTIVE')
                    """).execute());
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            var cfg = startConfig(env, true);
            assertEquals(2, cfg.database().poolSize());
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String catId = createCategory(env, adminToken, "CAT_FULFILL", "全品类履约");

            // === Scenario 1: Regional Shipping Template & Free Threshold ===
            JsonObject shipTplResp = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/shipping-templates", adminToken, new JsonObject()
                            .put("merchantId", "2")
                            .put("templateCode", "M2_BY_QTY")
                            .put("name", "二号店按件运费模板")
                            .put("chargeType", "BY_QTY")
                            .put("freeThresholdCents", 15000)
                            .put("rules", new JsonArray()
                                    .add(new JsonObject().put("regionCode", "DEFAULT")
                                            .put("firstUnit", 1).put("firstFeeCents", 800)
                                            .put("extraUnit", 1).put("extraFeeCents", 300))
                                    .add(new JsonObject().put("regionCode", "CN-31")
                                            .put("firstUnit", 1).put("firstFeeCents", 500)
                                            .put("extraUnit", 1).put("extraFeeCents", 200))))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminCreateShippingTemplate"), shipTplResp);
            String shipTplId = shipTplResp.getJsonObject("template").getString("id");
            CONTRACT.validateResponse(OPS.get("mallAdminListShippingTemplates"), new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/admin/shipping-templates?merchantId=2", adminToken, null)).body()));

            // Update shipping template round-trip check
            JsonObject updTpl = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/admin/shipping-templates/" + shipTplId, adminToken, new JsonObject()
                            .put("name", "二号店按件运费模板V2")
                            .put("chargeType", "BY_QTY")
                            .put("freeThresholdCents", 15000)
                            .put("status", "ACTIVE")
                            .put("version", 1)
                            .put("rules", new JsonArray()
                                    .add(new JsonObject().put("regionCode", "DEFAULT")
                                            .put("firstUnit", 1).put("firstFeeCents", 800)
                                            .put("extraUnit", 1).put("extraFeeCents", 300))
                                    .add(new JsonObject().put("regionCode", "CN-31")
                                            .put("firstUnit", 1).put("firstFeeCents", 500)
                                            .put("extraUnit", 1).put("extraFeeCents", 200))))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminUpdateShippingTemplate"), updTpl);

            // Bind shipping template to SPU (unit price 5000, stock 30)
            String skuShip = createAndApproveB2b2cSku(env, adminToken, "2", catId,
                    "SPU-SHIP-M2", "SKU-SHIP-M2", 5000L, 30L, shipTplId);
            // Unbound SPU (unit price 3334, stock 30) for Scenario 6 exact zeroing
            String skuZero = createAndApproveB2b2cSku(env, adminToken, "2", catId,
                    "SPU-ZERO-M2", "SKU-ZERO-M2", 3334L, 30L, null);
            // Merchant 1 SPU for cross-merchant shipment isolation test
            String skuM1 = createAndApproveB2b2cSku(env, adminToken, "1", catId,
                    "SPU-ISO-M1", "SKU-ISO-M1", 4000L, 20L, null);

            String memberToken = registerAndLoginMember(env, "13600136001", "履约买家");

            // 1a: CN-31, 2 qty -> shipping = 500 + 200 = 700, payAmount = 10700
            JsonObject prevCn31 = new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/orders/preview",
                    memberToken, new JsonObject()
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuShip).put("quantity", 2)))
                            .put("receiverRegionCode", "CN-31"))).body());
            CONTRACT.validateResponse(OPS.get("mallPreviewOrder"), prevCn31);
            assertEquals(700L, prevCn31.getLong("shippingAmountCents"));
            assertEquals(10700L, prevCn31.getLong("payAmountCents"));

            JsonObject placeCn31 = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "ship-cn31")
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuShip).put("quantity", 2)))
                            .put("receiverRegionCode", "CN-31")
                            .put("receiverName", "陈一")
                            .put("receiverMobile", "13600136001")
                            .put("receiverAddress", "上海市"))).body());
            assertEquals(700L, placeCn31.getJsonObject("payOrder").getLong("shippingAmountCents"));
            assertEquals(10700L, placeCn31.getJsonObject("payOrder").getLong("payAmountCents"));
            assertEquals(700L, placeCn31.getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getLong("shippingAmountCents"));

            // 1b: CN-44 fallback DEFAULT, 2 qty -> shipping = 800 + 300 = 1100, payAmount = 11100
            JsonObject placeCn44 = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "ship-cn44")
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuShip).put("quantity", 2)))
                            .put("receiverRegionCode", "CN-44")
                            .put("receiverName", "陈一")
                            .put("receiverMobile", "13600136001")
                            .put("receiverAddress", "广州市"))).body());
            assertEquals(1100L, placeCn44.getJsonObject("payOrder").getLong("shippingAmountCents"));
            assertEquals(11100L, placeCn44.getJsonObject("payOrder").getLong("payAmountCents"));

            // 1c: CN-31, 3 qty (15000 >= 15000 free threshold) -> shipping = 0, payAmount = 15000
            JsonObject placeFree = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "ship-free")
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuShip).put("quantity", 3)))
                            .put("receiverRegionCode", "CN-31")
                            .put("receiverName", "陈一")
                            .put("receiverMobile", "13600136001")
                            .put("receiverAddress", "上海市"))).body());
            assertEquals(0L, placeFree.getJsonObject("payOrder").getLong("shippingAmountCents"));
            assertEquals(15000L, placeFree.getJsonObject("payOrder").getLong("payAmountCents"));

            String s2PayNo = placeFree.getJsonObject("payOrder").getString("payOrderNo");
            String s2OrderNo = placeFree.getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            String s2ItemId = placeFree.getJsonArray("orders").getJsonObject(0)
                    .getJsonArray("items").getJsonObject(0).getString("id");

            // === Scenario 2: Multi-Parcel Split Shipment + Anti-Overship + Cross-Merchant Isolation ===
            assertStatus(200, sendSignedCallback(env, "MOCK_GATEWAY", new JsonObject()
                    .put("payOrderNo", s2PayNo).put("gatewayTradeNo", "GW-S2-001")
                    .put("paidAmountCents", 15000L).put("currency", "CNY").put("status", "SUCCEEDED")));

            // Parcel 1: ship 1 of 3 -> PARTIALLY_SHIPPED
            JsonObject shp1 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/orders/" + s2OrderNo + "/shipments", adminToken, new JsonObject()
                            .put("carrierCode", "SF").put("carrierName", "顺丰").put("trackingNo", "SF-001")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", s2ItemId).put("quantity", 1))))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminCreateShipment"), shp1);
            assertEquals("PARTIALLY_SHIPPED", new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/orders/" + s2OrderNo, memberToken, null)).body())
                    .getJsonObject("order").getString("status"));

            // Attempt complete while PARTIALLY_SHIPPED -> 409
            HttpResponse<String> earlyComplete = assertStatus(409, send(env, "POST",
                    "/api/v1/mall/orders/" + s2OrderNo + "/complete", memberToken, null));
            assertEquals("MALL_ORDER_STATE_CONFLICT", new JsonObject(earlyComplete.body()).getString("errorCode"));

            // Overship attempt while PARTIALLY_SHIPPED (1 shipped + 3 req > 3) -> 409 SHIPMENT_EXCEEDS_ORDER_QTY
            HttpResponse<String> overship = assertStatus(409, send(env, "POST",
                    "/api/v1/mall/admin/orders/" + s2OrderNo + "/shipments", adminToken, new JsonObject()
                            .put("carrierCode", "ZTO").put("carrierName", "中通").put("trackingNo", "ZTO-003")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", s2ItemId).put("quantity", 3)))));
            assertEquals("MALL_SHIPMENT_EXCEEDS_ORDER_QTY", new JsonObject(overship.body()).getString("errorCode"));

            // Parcel 2: ship remaining 2 of 3 -> SHIPPED
            assertStatus(201, send(env, "POST", "/api/v1/mall/admin/orders/" + s2OrderNo + "/shipments",
                    adminToken, new JsonObject()
                            .put("carrierCode", "YD").put("carrierName", "韵达").put("trackingNo", "YD-002")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", s2ItemId).put("quantity", 2)))));
            assertEquals("SHIPPED", new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/orders/" + s2OrderNo, memberToken, null)).body())
                    .getJsonObject("order").getString("status"));

            // Parcel 3 after already SHIPPED -> 409 ORDER_STATE_CONFLICT
            HttpResponse<String> shipAfterShipped = assertStatus(409, send(env, "POST",
                    "/api/v1/mall/admin/orders/" + s2OrderNo + "/shipments", adminToken, new JsonObject()
                            .put("carrierCode", "ZTO").put("carrierName", "中通").put("trackingNo", "ZTO-004")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", s2ItemId).put("quantity", 1)))));
            assertEquals("MALL_ORDER_STATE_CONFLICT",
                    new JsonObject(shipAfterShipped.body()).getString("errorCode"));

            // Query shipments from C-end & B-end
            JsonObject memberShipments = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/orders/" + s2OrderNo + "/shipments", memberToken, null)).body());
            CONTRACT.validateResponse(OPS.get("mallListMyOrderShipments"), memberShipments);
            assertEquals(2, memberShipments.getJsonArray("items").size());

            JsonObject adminShipments = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/admin/orders/" + s2OrderNo + "/shipments",
                            adminToken, null)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminListOrderShipments"), adminShipments);
            assertEquals(2, adminShipments.getJsonArray("items").size());

            // Complete s2OrderNo for Scenario 4!
            assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + s2OrderNo + "/complete",
                    memberToken, null));

            Pool pool = MySqlPools.create(env.vertx, cfg.database());
            try {
                LedgerFacade ledger = new LedgerFacade(pool);
                await(ledger.assets().registerAsset(new RegisterAssetCommand("CNY", "Chinese Yuan", 2, "¥")));
                var scopePolicy = new B2b2cMerchantScopePolicy();
                var govPolicy = new B2b2cGovernancePolicy();
                var outboxRepo = new io.adminplatform.persistence.OutboxRepository(pool);
                var idGen = new io.adminplatform.infra.BizIdGenerator();
                var invSvc = InventoryService.create(pool, scopePolicy);
                var shipmentSvc = ShipmentService.create(pool, scopePolicy,
                        (conn, topic, bizKey, payloadJson, availableAt) -> outboxRepo.append(conn,
                                new io.adminplatform.api.OutboxPublishRequest(
                                        topic, bizKey, new JsonObject(payloadJson), availableAt, 8, null)),
                        idGen);
                var afterSaleSvc = AfterSaleService.create(pool, invSvc, scopePolicy, govPolicy,
                        new io.ledgermall.b2b2c.B2b2cSettlementStrategy(),
                        PaymentGatewayRegistry.of(List.of(new MockPaymentGateway(PAYMENT_SECRET))),
                        new LedgerGateMallLedgerPort(ledger, null),
                        (conn, topic, bizKey, payloadJson, availableAt) -> outboxRepo.append(conn,
                                new io.adminplatform.api.OutboxPublishRequest(
                                        topic, bizKey, new JsonObject(payloadJson), availableAt, 8, null)),
                        idGen, 1L);

                // Cross-merchant shipment check: M1 order cannot be shipped by M2 MERCHANT_PORTAL
                JsonObject m1Place = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                        memberToken, new JsonObject()
                                .put("idempotencyKey", "m1-cross-ship")
                                .put("items", new JsonArray().add(new JsonObject().put("skuId", skuM1).put("quantity", 1)))
                                .put("receiverName", "陈一")
                                .put("receiverMobile", "13600136001")
                                .put("receiverAddress", "上海"))).body());
                String m1PayNo = m1Place.getJsonObject("payOrder").getString("payOrderNo");
                String m1OrderNo = m1Place.getJsonArray("orders").getJsonObject(0)
                        .getJsonObject("order").getString("orderNo");
                long m1ItemId = Long.parseLong(m1Place.getJsonArray("orders").getJsonObject(0)
                        .getJsonArray("items").getJsonObject(0).getString("id"));
                assertStatus(200, sendSignedCallback(env, "MOCK_GATEWAY", new JsonObject()
                        .put("payOrderNo", m1PayNo).put("gatewayTradeNo", "GW-M1-ISO")
                        .put("paidAmountCents", 4000L).put("currency", "CNY").put("status", "SUCCEEDED")));

                MallScope m2PortalScope = MallScope.merchant("default", 2L, MallChannel.MERCHANT_PORTAL, 200L);
                assertMallError(MallErrorCode.MERCHANT_SCOPE_DENIED, () -> await(shipmentSvc.createShipment(
                        m2PortalScope, m1OrderNo, new CreateShipmentCommand(
                                "SF", "顺丰", "SF-CROSS", null,
                                List.of(new CreateShipmentItemInput(m1ItemId, 1))))));

                // === Scenario 4: B2B2C Merchant Reject -> Escalate -> Platform Arbitrate -> Return -> Confirm Receipt ===
                JsonObject s4Apply = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/after-sales",
                        memberToken, new JsonObject()
                                .put("idempotencyKey", "as-s4-return")
                                .put("orderNo", s2OrderNo)
                                .put("afterSaleType", "RETURN_REFUND")
                                .put("reasonCode", "DEFECTIVE")
                                .put("description", "外观瑕疵申请退货")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", s2ItemId).put("quantity", 1))))).body());
                CONTRACT.validateResponse(OPS.get("mallApplyAfterSale"), s4Apply);
                String s4AsNo = s4Apply.getJsonObject("afterSale").getString("afterSaleNo");
                assertEquals("MERCHANT_REVIEWING", s4Apply.getJsonObject("afterSale").getString("status"));

                // Merchant rejects
                JsonObject s4Rejected = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/after-sales/" + s4AsNo + "/merchant-review",
                        adminToken, new JsonObject().put("decision", "REJECT").put("remark", "不影响使用"))).body());
                CONTRACT.validateResponse(OPS.get("mallAdminMerchantReviewAfterSale"), s4Rejected);
                assertEquals("MERCHANT_REJECTED", s4Rejected.getJsonObject("afterSale").getString("status"));

                // Buyer escalates -> PLATFORM_ARBITRATING
                JsonObject s4Escalated = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/after-sales/" + s4AsNo + "/escalate",
                        memberToken, new JsonObject().put("reason", "要求平台介入仲裁"))).body());
                CONTRACT.validateResponse(OPS.get("mallEscalateAfterSale"), s4Escalated);
                assertEquals("PLATFORM_ARBITRATING", s4Escalated.getJsonObject("afterSale").getString("status"));

                // Merchant portal tries to arbitrate -> 403 MERCHANT_SCOPE_DENIED
                assertMallError(MallErrorCode.MERCHANT_SCOPE_DENIED, () -> await(afterSaleSvc.arbitrate(
                        m2PortalScope, s4AsNo, new ArbitrateAfterSaleCommand(AfterSaleDecision.REJECT, "self"))));

                // Platform arbitrates APPROVE -> WAIT_BUYER_RETURN
                JsonObject s4Approved = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/after-sales/" + s4AsNo + "/arbitrate",
                        adminToken, new JsonObject().put("decision", "APPROVE").put("remark", "支持退货"))).body());
                CONTRACT.validateResponse(OPS.get("mallAdminArbitrateAfterSale"), s4Approved);
                assertEquals("WAIT_BUYER_RETURN", s4Approved.getJsonObject("afterSale").getString("status"));

                // Buyer submits return shipment -> BUYER_RETURNED
                JsonObject s4Returned = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/after-sales/" + s4AsNo + "/return-shipment",
                        memberToken, new JsonObject()
                                .put("returnCarrierCode", "SF")
                                .put("returnTrackingNo", "SF-RET-999"))).body());
                CONTRACT.validateResponse(OPS.get("mallSubmitReturnShipment"), s4Returned);
                assertEquals("BUYER_RETURNED", s4Returned.getJsonObject("afterSale").getString("status"));

                long stockBeforeReceipt = queryLong(pool, "SELECT available_qty FROM mall_inventory WHERE sku_id = ?",
                        Long.parseLong(skuShip));

                // Confirm receipt -> REFUNDED + restock + Caliber B clawback
                JsonObject s4Refunded = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/after-sales/" + s4AsNo + "/confirm-receipt",
                        adminToken, new JsonObject().put("restockOnRefund", true).put("remark", "验货入库"))).body());
                CONTRACT.validateResponse(OPS.get("mallAdminConfirmReturnReceipt"), s4Refunded);
                assertEquals("REFUNDED", s4Refunded.getJsonObject("afterSale").getString("status"));
                assertEquals(5000L, s4Refunded.getJsonObject("afterSale").getLong("refundBuyerCents"));
                assertEquals(250L, s4Refunded.getJsonObject("afterSale").getLong("refundCommissionCents"));
                assertEquals(stockBeforeReceipt + 1L, queryLong(pool,
                        "SELECT available_qty FROM mall_inventory WHERE sku_id = ?", Long.parseLong(skuShip)));
                assertTrue(s4Refunded.getJsonArray("logs").size() >= 7);
                assertTrue(await(ledger.reconciliation().reconcile("mall-default")).balanced());

                // Verify C-end & B-end query/list endpoints
                CONTRACT.validateResponse(OPS.get("mallListMyAfterSales"), new JsonObject(assertStatus(200,
                        send(env, "GET", "/api/v1/mall/after-sales?orderNo=" + s2OrderNo,
                                memberToken, null)).body()));
                CONTRACT.validateResponse(OPS.get("mallGetMyAfterSale"), new JsonObject(assertStatus(200,
                        send(env, "GET", "/api/v1/mall/after-sales/" + s4AsNo, memberToken, null)).body()));
                CONTRACT.validateResponse(OPS.get("mallAdminListAfterSales"), new JsonObject(assertStatus(200,
                        send(env, "GET", "/api/v1/mall/admin/after-sales?merchantId=2", adminToken, null)).body()));
                CONTRACT.validateResponse(OPS.get("mallAdminGetAfterSale"), new JsonObject(assertStatus(200,
                        send(env, "GET", "/api/v1/mall/admin/after-sales/" + s4AsNo, adminToken, null)).body()));

                // === Scenario 5: Merchant Review Timeout -> Outbox Auto-Escalates to PLATFORM_ARBITRATING ===
                JsonObject s5Apply = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/after-sales",
                        memberToken, new JsonObject()
                                .put("idempotencyKey", "as-s5-timeout")
                                .put("orderNo", m1OrderNo)
                                .put("afterSaleType", "REFUND_ONLY")
                                .put("reasonCode", "DELAY")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", Long.toString(m1ItemId)).put("quantity", 1))))).body());
                String s5AsNo = s5Apply.getJsonObject("afterSale").getString("afterSaleNo");
                assertEquals("MERCHANT_REVIEWING", s5Apply.getJsonObject("afterSale").getString("status"));

                waitUntil(() -> "PLATFORM_ARBITRATING".equals(queryString(pool,
                        "SELECT status FROM mall_after_sale WHERE after_sale_no = ?", s5AsNo))
                        && "DONE".equals(queryString(pool,
                        "SELECT status FROM sys_outbox_event WHERE biz_key = ?", "AS_MERCHANT_TIMEOUT:" + s5AsNo)),
                        12_000L);

                JsonObject s5Detail = new JsonObject(assertStatus(200,
                        send(env, "GET", "/api/v1/mall/after-sales/" + s5AsNo, memberToken, null)).body());
                assertEquals("PLATFORM_ARBITRATING", s5Detail.getJsonObject("afterSale").getString("status"));
                assertTrue(s5Detail.getJsonArray("logs").stream()
                        .map(JsonObject.class::cast)
                        .anyMatch(l -> "MERCHANT_TIMEOUT_ESCALATED".equals(l.getString("action"))));

                // Buyer cancel from PLATFORM_ARBITRATING -> CANCELLED
                JsonObject s5Cancelled = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/after-sales/" + s5AsNo + "/cancel", memberToken, null)).body());
                CONTRACT.validateResponse(OPS.get("mallCancelAfterSale"), s5Cancelled);
                assertEquals("CANCELLED", s5Cancelled.getJsonObject("afterSale").getString("status"));

                // === Scenario 6: Multiple Partial Refunds Zero-Tail-Loss & 4-Account Zeroing ===
                // Create isolated ledger verification by checking exact account deltas before & after Scenario 6!
                long esc2Before = accountBalance(pool, "MALL:PLATFORM_ESCROW_PAYABLE:2");
                long promoBefore = accountBalance(pool, "MALL:PLATFORM_PROMO_EXPENSE:1");
                long commBefore = accountBalance(pool, "MALL:PLATFORM_COMMISSION_REVENUE:1");
                long mch2Before = accountBalance(pool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:2");

                // Coupon: SHARED 60/40, threshold 10000, discount 1000 -> platform 600, merchant 400
                Instant validFrom = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
                Instant validTo = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS);
                String tplId = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/coupon-templates",
                        adminToken, new JsonObject()
                                .put("merchantId", "0")
                                .put("templateCode", "S6_SHARED_1000")
                                .put("name", "场景6联合满100减10")
                                .put("discountType", "FIXED_AMOUNT")
                                .put("fundingParty", "SHARED")
                                .put("platformShareBps", 6000)
                                .put("thresholdCents", 10000)
                                .put("discountValue", 1000)
                                .put("maxDiscountCents", 0)
                                .put("totalQuota", 10)
                                .put("perMemberLimit", 5)
                                .put("validFrom", validFrom.toString())
                                .put("validTo", validTo.toString()))).body()).getString("id");
                String s6CouponNo = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/coupons/" + tplId + "/claim", memberToken, null)).body()).getString("couponNo");

                // Order: 3 * 3334 = 10002, discount = 1000 (600 plat, 400 mch), pay = 9002
                JsonObject s6Place = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                        memberToken, new JsonObject()
                                .put("idempotencyKey", "s6-zero-order")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("skuId", skuZero).put("quantity", 3)))
                                .put("couponNo", s6CouponNo)
                                .put("receiverName", "陈一")
                                .put("receiverMobile", "13600136001")
                                .put("receiverAddress", "上海"))).body());
                String s6PayNo = s6Place.getJsonObject("payOrder").getString("payOrderNo");
                String s6OrderNo = s6Place.getJsonArray("orders").getJsonObject(0)
                        .getJsonObject("order").getString("orderNo");
                String s6ItemId = s6Place.getJsonArray("orders").getJsonObject(0)
                        .getJsonArray("items").getJsonObject(0).getString("id");
                assertEquals(9002L, s6Place.getJsonObject("payOrder").getLong("payAmountCents"));

                assertStatus(200, sendSignedCallback(env, "MOCK_GATEWAY", new JsonObject()
                        .put("payOrderNo", s6PayNo).put("gatewayTradeNo", "GW-S6-001")
                        .put("paidAmountCents", 9002L).put("currency", "CNY").put("status", "SUCCEEDED")));
                assertStatus(201, send(env, "POST", "/api/v1/mall/admin/orders/" + s6OrderNo + "/shipments",
                        adminToken, new JsonObject()
                                .put("carrierCode", "SF").put("carrierName", "顺丰").put("trackingNo", "SF-S6-1")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", s6ItemId).put("quantity", 3)))));
                JsonObject s6Completed = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/orders/" + s6OrderNo + "/complete", memberToken, null)).body());
                assertEquals(600L, s6Completed.getJsonObject("order").getLong("settledPlatformPromoCents"));
                assertEquals(480L, s6Completed.getJsonObject("order").getLong("settledCommissionCents"));

                // Check post-complete deltas: promo +600, comm +480, mch2 +9122, esc2 +0
                assertEquals(esc2Before, accountBalance(pool, "MALL:PLATFORM_ESCROW_PAYABLE:2"));
                assertEquals(promoBefore + 600L, accountBalance(pool, "MALL:PLATFORM_PROMO_EXPENSE:1"));
                assertEquals(commBefore + 480L, accountBalance(pool, "MALL:PLATFORM_COMMISSION_REVENUE:1"));
                assertEquals(mch2Before + 9122L, accountBalance(pool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:2"));

                // Partial Refund 1 (qty = 1 of 3)
                JsonObject s6As1Apply = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/after-sales",
                        memberToken, new JsonObject()
                                .put("idempotencyKey", "s6-part-1")
                                .put("orderNo", s6OrderNo)
                                .put("afterSaleType", "REFUND_ONLY")
                                .put("reasonCode", "PARTIAL_1")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", s6ItemId).put("quantity", 1))))).body());
                String s6As1No = s6As1Apply.getJsonObject("afterSale").getString("afterSaleNo");
                JsonObject s6As1Done = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/after-sales/" + s6As1No + "/merchant-review",
                        adminToken, new JsonObject().put("decision", "APPROVE").put("remark", "部分退1件"))).body());
                JsonObject as1 = s6As1Done.getJsonObject("afterSale");
                assertEquals("REFUNDED", as1.getString("status"));
                assertEquals(3000L, as1.getLong("refundBuyerCents"));
                assertEquals(200L, as1.getLong("refundPlatformPromoCents"));
                assertEquals(133L, as1.getLong("refundMerchantPromoCents"));
                assertEquals(159L, as1.getLong("refundCommissionCents"));

                // Partial Refund 2 (qty = 2 of 3)
                JsonObject s6As2Apply = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/after-sales",
                        memberToken, new JsonObject()
                                .put("idempotencyKey", "s6-part-2")
                                .put("orderNo", s6OrderNo)
                                .put("afterSaleType", "REFUND_ONLY")
                                .put("reasonCode", "PARTIAL_2")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", s6ItemId).put("quantity", 2))))).body());
                String s6As2No = s6As2Apply.getJsonObject("afterSale").getString("afterSaleNo");
                JsonObject s6As2Done = new JsonObject(assertStatus(200, send(env, "POST",
                        "/api/v1/mall/admin/after-sales/" + s6As2No + "/merchant-review",
                        adminToken, new JsonObject().put("decision", "APPROVE").put("remark", "退余下2件"))).body());
                JsonObject as2 = s6As2Done.getJsonObject("afterSale");
                assertEquals("REFUNDED", as2.getString("status"));
                assertEquals(6002L, as2.getLong("refundBuyerCents"));
                assertEquals(400L, as2.getLong("refundPlatformPromoCents"));
                assertEquals(267L, as2.getLong("refundMerchantPromoCents"));
                assertEquals(321L, as2.getLong("refundCommissionCents"));

                // Assert cumulative totals & exact 4-account zeroing back to pre-order balances!
                JsonObject s6OrderAfter = new JsonObject(assertStatus(200,
                        send(env, "GET", "/api/v1/mall/orders/" + s6OrderNo, memberToken, null)).body())
                        .getJsonObject("order");
                assertEquals(9002L, s6OrderAfter.getLong("refundedAmountCents"));
                assertEquals(600L, s6OrderAfter.getLong("refundedPlatformPromoCents"));
                assertEquals(480L, s6OrderAfter.getLong("refundedCommissionCents"));

                assertEquals(esc2Before, accountBalance(pool, "MALL:PLATFORM_ESCROW_PAYABLE:2"));
                assertEquals(promoBefore, accountBalance(pool, "MALL:PLATFORM_PROMO_EXPENSE:1"));
                assertEquals(commBefore, accountBalance(pool, "MALL:PLATFORM_COMMISSION_REVENUE:1"));
                assertEquals(mch2Before, accountBalance(pool, "MALL:MERCHANT_SETTLEMENT_PAYABLE:2"));
                assertTrue(await(ledger.reconciliation().reconcile("mall-default")).balanced());

                // === Scenario 6b: Concurrent 4x Idempotent Apply + 2x Concurrent Anti-Over-Refund ===
                JsonObject concPlace = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                        memberToken, new JsonObject()
                                .put("idempotencyKey", "s6-conc-order")
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("skuId", skuZero).put("quantity", 2)))
                                .put("receiverName", "陈一")
                                .put("receiverMobile", "13600136001")
                                .put("receiverAddress", "上海"))).body());
                String concPayNo = concPlace.getJsonObject("payOrder").getString("payOrderNo");
                String concOrderNo = concPlace.getJsonArray("orders").getJsonObject(0)
                        .getJsonObject("order").getString("orderNo");
                String concItemId = concPlace.getJsonArray("orders").getJsonObject(0)
                        .getJsonArray("items").getJsonObject(0).getString("id");
                assertStatus(200, sendSignedCallback(env, "MOCK_GATEWAY", new JsonObject()
                        .put("payOrderNo", concPayNo).put("gatewayTradeNo", "GW-S6-CONC")
                        .put("paidAmountCents", 6668L).put("currency", "CNY").put("status", "SUCCEEDED")));

                // 4 concurrent apply requests with SAME idempotencyKey (qty = 1)
                JsonObject idemApplyReq = new JsonObject()
                        .put("idempotencyKey", "conc-as-idem-1")
                        .put("orderNo", concOrderNo)
                        .put("afterSaleType", "REFUND_ONLY")
                        .put("reasonCode", "CONC_IDEM")
                        .put("items", new JsonArray().add(new JsonObject()
                                .put("orderItemId", concItemId).put("quantity", 1)));
                List<HttpResponse<String>> idemResps = fireConcurrentPosts(
                        env, "/api/v1/mall/after-sales", memberToken, List.of(
                                idemApplyReq, idemApplyReq, idemApplyReq, idemApplyReq));
                String expectedAsNo = new JsonObject(idemResps.getFirst().body())
                        .getJsonObject("afterSale").getString("afterSaleNo");
                for (HttpResponse<String> r : idemResps) {
                    assertEquals(201, r.statusCode(), r.body());
                    JsonObject j = new JsonObject(r.body());
                    CONTRACT.validateResponse(OPS.get("mallApplyAfterSale"), j);
                    assertEquals(expectedAsNo, j.getJsonObject("afterSale").getString("afterSaleNo"));
                }
                assertEquals(1L, countRows(pool, "SELECT COUNT(*) FROM mall_after_sale WHERE order_no = ?",
                        concOrderNo));

                // Remaining 1 unit: 2 concurrent apply requests with DIFFERENT idempotencyKeys -> 1 wins (201), 1 loses (409)
                JsonObject raceA = new JsonObject()
                        .put("idempotencyKey", "conc-as-race-A")
                        .put("orderNo", concOrderNo)
                        .put("afterSaleType", "REFUND_ONLY")
                        .put("reasonCode", "RACE")
                        .put("items", new JsonArray().add(new JsonObject()
                                .put("orderItemId", concItemId).put("quantity", 1)));
                JsonObject raceB = raceA.copy().put("idempotencyKey", "conc-as-race-B");
                List<HttpResponse<String>> raceResps = fireConcurrentPosts(
                        env, "/api/v1/mall/after-sales", memberToken, List.of(raceA, raceB));
                long wins = raceResps.stream().filter(r -> r.statusCode() == 201).count();
                long conflicts = raceResps.stream().filter(r -> r.statusCode() == 409).count();
                assertEquals(1L, wins, "Exactly 1 concurrent apply must win: " + raceResps);
                assertEquals(1L, conflicts, "Exactly 1 concurrent apply must get 409: " + raceResps);
                HttpResponse<String> loser = raceResps.stream().filter(r -> r.statusCode() == 409)
                        .findFirst().orElseThrow();
                assertEquals("MALL_AFTER_SALE_EXCEEDS_REFUNDABLE",
                        new JsonObject(loser.body()).getString("errorCode"));
                assertEquals(2L, countRows(pool, "SELECT COUNT(*) FROM mall_after_sale WHERE order_no = ?",
                        concOrderNo));
            } finally {
                await(pool.close());
            }
        }
    }

    private List<HttpResponse<String>> fireConcurrentPosts(TestEnvironment env, String path, String bearerToken,
                                                             List<JsonObject> bodies) throws Exception {
        int n = bodies.size();
        var gate = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(n);
        try {
            var futures = new ArrayList<CompletableFuture<HttpResponse<String>>>(n);
            for (JsonObject body : bodies) {
                futures.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        gate.await();
                        return send(env, "POST", path, bearerToken, body);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }, executor));
            }
            gate.countDown();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(20, TimeUnit.SECONDS);
            var results = new ArrayList<HttpResponse<String>>(n);
            for (var f : futures) {
                results.add(f.get());
            }
            return results;
        } finally {
            executor.shutdownNow();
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
        settings.put("APP_MODULE_MALL_AFTER_SALE_TIMEOUT_OVERRIDE_SECONDS", "1");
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

    private String createAndApproveB2b2cSku(TestEnvironment env, String adminToken, String merchantId,
                                            String categoryId, String spuCode, String skuCode,
                                            long priceCents, long initialStock, String shippingTemplateId)
            throws Exception {
        var req = new JsonObject()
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
                        .put("initialStock", initialStock)));
        if (shippingTemplateId != null) {
            req.put("shippingTemplateId", shippingTemplateId);
        }
        JsonObject spuResp = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/spus",
                adminToken, req)).body());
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

    private HttpResponse<String> sendSignedCallback(TestEnvironment env, String channel, JsonObject payload)
            throws Exception {
        String rawBody = payload.encode();
        String sig = MockPaymentGateway.sign(PAYMENT_SECRET, rawBody);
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

    private static void assertMallError(MallErrorCode expected, ThrowingCallable action) {
        Exception thrown = assertThrows(Exception.class, action::run);
        Throwable root = thrown;
        while ((root instanceof java.util.concurrent.CompletionException
                || root instanceof java.util.concurrent.ExecutionException)
                && root.getCause() != null) {
            root = root.getCause();
        }
        assertInstanceOf(MallException.class, root, "Unexpected cause: " + root);
        assertEquals(expected, ((MallException) root).code());
    }

    @FunctionalInterface
    private interface ThrowingCallable {
        void run() throws Exception;
    }

    private static long accountBalance(Pool pool, String accountCode) throws Exception {
        var rows = await(pool.preparedQuery(
                "SELECT balance FROM ledger_account WHERE ledger_code = 'mall-default' AND account_code = ?")
                .execute(Tuple.of(accountCode)));
        var it = rows.iterator();
        return it.hasNext() ? it.next().getLong(0) : 0L;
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
}
