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
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase J4 (promo x pickup matrix):
 * seckill promotions must never combine with pickup fulfillment. The expressible HTTP surface
 * (general checkout preview/submit with seckillActivityId) is rejected with 409
 * MALL_PICKUP_NOT_SUPPORTED on both preview and submit, leaves no pay order, no inventory
 * reservation and no seckill stock consumption, stays deterministic on idempotency-key retry,
 * and a delivery seckill control order proves the rejection is pickup-specific. Group-buy
 * orders are only expressible through the dedicated group-buy endpoint whose contract schema
 * has no fulfillment/pickup fields, so that combination cannot be represented over HTTP.
 */
final class MallPhaseJ4PromoPickupCrossRealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-j4-payment-hmac-secret-32b";

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Test
    void seckillPickupPreviewSubmitRejectedWithoutResidue(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        try (var env = new TestEnvironment(tempDir.resolve("j4"))) {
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
            String catId = createCategory(env, admin, "J4_CAT", "J4秒杀自提交叉");
            String merchantToken = onboardMerchant(env, admin, "J4_MA", "J4店铺A", "j4_owner_a");
            String tplA = createShippingTemplate(env, merchantToken, "J4_MA_SHIP", "A店运费", 800L);
            JsonObject spuA = createMerchantSpu(env, admin, merchantToken, catId, tplA,
                    "J4_SPU_A", "J4_SKU_A", 5000L, 20L);
            String spuAId = spuA.getString("spuId");
            String skuA = spuA.getString("skuId");

            String m1 = registerAndLoginMember(env, "13900779001", "J4会员甲");
            fundMemberBalance(env, getMyMemberId(env, m1), 100_000L);

            // Fully valid pickup side: global switch on, merchant store active, spu eligible.
            JsonObject storeA = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/stores", merchantToken,
                    storeBody("J4_STORE_A", "A店自提点", null))).body());
            String storeAId = storeA.getString("id");
            assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId + "/products", merchantToken,
                    new JsonObject().put("spuIds", new JsonArray().add(spuAId))));
            assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId + "/staff", merchantToken,
                    new JsonObject().put("staffNo", "J4_STAFF_1").put("name", "核销员甲")
                            .put("mobile", "13900779011").put("roleCode", "VERIFIER")));
            assertStatus(200, send(env, "PUT", "/api/v1/mall/admin/pickup/settings", admin,
                    new JsonObject().put("enabled", true).put("version", 1)));

            // Active seckill activity on the same SKU.
            Instant now = Instant.now();
            JsonObject secAct = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/seckill/activities", admin, new JsonObject()
                            .put("title", "J4限时秒杀")
                            .put("startAt", utc(now.minus(5, ChronoUnit.MINUTES)))
                            .put("endAt", utc(now.plus(1, ChronoUnit.DAYS)))
                            .put("status", "ACTIVE"))).body());
            String secActivityId = secAct.getJsonObject("activity").getString("id");
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/seckill/activities/" + secActivityId + "/items", admin,
                    new JsonObject().put("skuId", skuA).put("seckillPriceCents", 3000L)
                            .put("totalStock", 2).put("onceLimit", 1).put("userTotalLimit", 1)
                            .put("status", "ACTIVE")));

            // Control: the same seckill SKU previews fine as a delivery order at the seckill price.
            JsonObject deliverySecPreview = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/orders/preview", m1, new JsonObject()
                            .put("items", orderItems(skuA, 1)).put("fromCart", false)
                            .put("seckillActivityId", secActivityId)
                            .put("receiverRegionCode", "DEFAULT")
                            .put("fulfillmentType", "DELIVERY"))).body());
            assertEquals("DELIVERY", deliverySecPreview.getString("fulfillmentType"));
            // Seckill price 3000 + shipping 800 (sale price 5000 would total 5800).
            assertEquals(3800L, deliverySecPreview.getLong("payAmountCents"));

            // Expressible promo x pickup preview must be rejected.
            HttpResponse<String> secPickupPreview = send(env, "POST", "/api/v1/mall/orders/preview", m1,
                    new JsonObject().put("items", orderItems(skuA, 1)).put("fromCart", false)
                            .put("seckillActivityId", secActivityId)
                            .put("fulfillmentType", "PICKUP").put("pickupStoreId", storeAId));
            assertEquals(409, secPickupPreview.statusCode(), secPickupPreview.body());
            assertEquals("MALL_PICKUP_NOT_SUPPORTED",
                    new JsonObject(secPickupPreview.body()).getString("errorCode"));

            // Expressible promo x pickup submit must be rejected, deterministically on retry,
            // and leave no order/pay-order/inventory/seckill-stock residue.
            JsonObject secPickupPlace = new JsonObject()
                    .put("idempotencyKey", "j4-sec-pickup")
                    .put("items", orderItems(skuA, 1)).put("fromCart", false)
                    .put("seckillActivityId", secActivityId)
                    .put("payChannel", "LEDGER_BALANCE")
                    .put("fulfillmentType", "PICKUP").put("pickupStoreId", storeAId);
            HttpResponse<String> secPickupSubmit = send(env, "POST", "/api/v1/mall/orders", m1, secPickupPlace);
            assertEquals(409, secPickupSubmit.statusCode(), secPickupSubmit.body());
            assertEquals("MALL_PICKUP_NOT_SUPPORTED",
                    new JsonObject(secPickupSubmit.body()).getString("errorCode"));
            HttpResponse<String> secPickupRetry = send(env, "POST", "/api/v1/mall/orders", m1, secPickupPlace);
            assertEquals(409, secPickupRetry.statusCode(), secPickupRetry.body());
            assertEquals("MALL_PICKUP_NOT_SUPPORTED",
                    new JsonObject(secPickupRetry.body()).getString("errorCode"));

            assertEquals(0L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_pay_order WHERE tenant_id = 'default'"));
            assertEquals(0L, countRows(env, "SELECT COUNT(*) AS c FROM mall_order WHERE tenant_id = 'default'"));
            assertEquals(20L, inventoryQty(env, skuA, "available_qty"));
            assertEquals(0L, inventoryQty(env, skuA, "reserved_qty"));
            assertEquals(0L, inventoryQty(env, skuA, "sold_qty"));
            assertEquals(2L, seckillRemaining(env, secActivityId, skuA));

            // Control submit: delivery seckill order places normally -> rejection is pickup-specific.
            JsonObject secDeliveryPlace = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/orders", m1, new JsonObject()
                            .put("idempotencyKey", "j4-sec-delivery")
                            .put("items", orderItems(skuA, 1)).put("fromCart", false)
                            .put("seckillActivityId", secActivityId)
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("receiverName", "秒杀买家").put("receiverMobile", "13900779000")
                            .put("receiverAddress", "杭州市西湖区文三路 1 号")
                            .put("receiverRegionCode", "DEFAULT")
                            .put("fulfillmentType", "DELIVERY"))).body());
            String secOrderNo = secDeliveryPlace.getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            assertEquals("DELIVERY", secDeliveryPlace.getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("fulfillmentType"));
            assertEquals(1L, seckillRemaining(env, secActivityId, skuA));
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_order WHERE tenant_id = 'default' AND order_no = ?",
                    secOrderNo));

            // And the previously rejected pickup idempotency key still does not resurrect an order.
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_order WHERE tenant_id = 'default'"));
        }
    }

    private static String utc(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS).toString();
    }

    private static JsonArray orderItems(String skuId, int qty) {
        return new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", qty));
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
                .put("contactName", "A店店长").put("contactMobile", "13900779010")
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
                        .put("chargeType", "BY_QTY").put("freeThresholdCents", 20_000L)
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
                        .put("title", "J4商品-" + spuCode).put("itemType", "PHYSICAL")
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
                        .put("idempotencyKey", "j4-app-" + UUID.randomUUID())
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
                ledgerCode, "fund-j4-" + memberIdStr + "-" + UUID.randomUUID(), TxType.GRANT,
                List.of(
                        new EntryCommand(fundingAcct.id(), "CNY", Direction.DEBIT, amountCents),
                        new EntryCommand(buyerAcct.id(), "CNY", Direction.CREDIT, amountCents)),
                "TOPUP", memberIdStr, "Seed", null, "test")));
    }

    private static long countRows(TestEnvironment env, String sql, Object... args) throws Exception {
        if (args.length == 0) {
            var rows = await(env.setup.query(sql).execute()).iterator();
            return rows.hasNext() ? rows.next().getLong("c") : 0L;
        }
        var rows = await(env.setup.preparedQuery(sql).execute(Tuple.from(args))).iterator();
        return rows.hasNext() ? rows.next().getLong("c") : 0L;
    }

    private static long inventoryQty(TestEnvironment env, String skuId, String column) throws Exception {
        if (!List.of("available_qty", "reserved_qty", "sold_qty").contains(column)) {
            throw new IllegalArgumentException("Unsupported inventory column " + column);
        }
        return queryLong(env, "SELECT " + column + " FROM mall_inventory WHERE tenant_id = 'default' AND sku_id = ?",
                Long.parseLong(skuId));
    }

    private static long seckillRemaining(TestEnvironment env, String activityId, String skuId) throws Exception {
        return queryLong(env,
                "SELECT remaining_stock FROM mall_seckill_item WHERE tenant_id = 'default' AND activity_id = ? AND sku_id = ?",
                Long.parseLong(activityId), Long.parseLong(skuId));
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
