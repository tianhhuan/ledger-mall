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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase I2:
 * buyer pickup credential (hashed only, short TTL), authorized staff scoped to own store, QR/short-code lookup,
 * concurrent confirmation once, completion/settlement/notification once, expired code, attempt/rate limits,
 * cross-store and revoked-staff rejection, refund race/open after-sale cancellation, full refund rejection,
 * and audit logs without plaintext credential codes.
 */
final class MallPhaseI2RealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-i2-payment-hmac-secret-32b";
    private static final Contract CONTRACT = Contract.load(List.of(
            "META-INF/contracts/mall-core.json",
            "META-INF/contracts/mall-b2b2c.json"));
    private static final Map<String, Contract.Operation> OPS = CONTRACT.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private static final String ADMIN_PICKUP = "/api/v1/mall/admin/pickup";
    private static final String VERIFY = ADMIN_PICKUP + "/verification/";

    @Test
    void platformPickupWithoutMerchantModule(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path modules = MallContractTest.repoRoot().resolve("db/migrations/modules");
        try (var env = new TestEnvironment(tempDir.resolve("j1"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", modules.resolve("mall-core"));
            env.migrateModule("mall-b2c", modules.resolve("mall-b2c"));
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'").execute());
            await(env.setup.query("""
                    INSERT INTO sys_user (username, nickname, password_hash, enabled, is_super_admin)
                    SELECT 'pickup-reader', 'Reader', password_hash, TRUE, FALSE FROM sys_user WHERE username = 'admin'
                    """).execute());
            await(env.setup.query("""
                    INSERT INTO sys_user (username, nickname, password_hash, enabled, is_super_admin)
                    SELECT 'pickup-verifier', 'Verifier', password_hash, TRUE, FALSE FROM sys_user WHERE username = 'admin'
                    """).execute());
            await(env.setup.query("""
                    INSERT INTO sys_user_role (user_id, role_id)
                    SELECT u.id, r.id FROM sys_user u JOIN sys_role r ON r.code = 'OPERATOR'
                    WHERE u.username = 'pickup-verifier'
                    """).execute());
            await(env.setup.query("""
                    INSERT INTO sys_role_menu (role_id, menu_id)
                    SELECT r.id, m.id FROM sys_role r JOIN sys_menu m ON m.permission = 'mall:pickup:verify'
                    WHERE r.code = 'OPERATOR'
                    """).execute());
            var cfg = env.config(env.port, false, Map.of(
                    "MYSQL_POOL_SIZE", "2", "APP_LEDGER_EXTENSION_ENABLED", "true",
                    "APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET,
                    "APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_BCRYPT_COST", "4"));
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2cExtension(), new MallExtension())));
            String admin = loginAdmin(env);
            String reader = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                    new JsonObject().put("username", "pickup-reader").put("password", env.seedPassword))).body())
                    .getString("accessToken");
            assertStatus(403, send(env, "GET", VERIFY + "logs", reader));
            assertStatus(401, send(env, "GET", VERIFY + "logs", null));
            assertStatus(403, send(env, "GET", VERIFY + "logs", admin));
            String member = registerAndLoginMember(env, "13900669003", "自营买家");
            assertStatus(401, send(env, "GET", VERIFY + "logs", member));
            long memberId = getMyMemberId(env, member);
            fundMemberBalance(env, memberId, 20_000L);
            String catId = createCategory(env, admin, "J1_CAT", "自营商品");
            JsonObject spu = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/spus", admin,
                    new JsonObject().put("spuCode", "J1_SPU").put("categoryId", catId).put("title", "自提商品")
                            .put("itemType", "PHYSICAL").put("skus", new JsonArray()
                                    .add(sku("J1_SKU", "标准", 3000L, 20))))).body());
            String spuId = spu.getJsonObject("spu").getString("id");
            String skuId = spu.getJsonArray("skus").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish", admin));
            JsonObject store = new JsonObject(assertStatus(201, send(env, "POST", ADMIN_PICKUP + "/stores", admin,
                    storeBody("J1_STORE", "平台店", null))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminCreatePickupStore"), store);
            String storeId = store.getString("id");
            assertEquals("0", store.getString("merchantId"));
            String stores = ADMIN_PICKUP + "/stores/" + storeId;
            assertStatus(200, send(env, "PUT", stores + "/products", admin,
                    new JsonObject().put("spuIds", new JsonArray().add(spuId))));
            JsonObject binding = new JsonObject().put("staffNo", "J1_OP").put("name", "平台核销员")
                    .put("mobile", "13900669004").put("roleCode", "VERIFIER").put("operatorId", "1");
            JsonObject staff = new JsonObject(assertStatus(201, send(env, "POST", stores + "/staff", admin, binding)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminCreatePickupStaff"), staff);
            assertStatus(403, send(env, "GET", VERIFY + "logs?storeId=99999", admin));
            HttpRequest otherTenant = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port + VERIFY + "logs"))
                    .header("Authorization", "Bearer " + admin).header("X-Tenant-Id", "other").build();
            assertStatus(403, http.send(otherTenant, HttpResponse.BodyHandlers.ofString()));
            JsonObject orderBody = new JsonObject().put("idempotencyKey", "j1-disabled")
                    .put("items", new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", 1)))
                    .put("payChannel", "LEDGER_BALANCE").put("fulfillmentType", "PICKUP").put("pickupStoreId", storeId);
            assertEquals("MALL_PICKUP_DISABLED", new JsonObject(assertStatus(409, send(env, "POST",
                    "/api/v1/mall/orders", member, orderBody)).body()).getString("errorCode"));
            assertStatus(200, send(env, "PUT", ADMIN_PICKUP + "/settings", admin,
                    new JsonObject().put("enabled", true).put("version", 1)));
            JsonObject options = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/pickup/options?merchantId=0&spuIds=" + spuId, null)).body());
            CONTRACT.validateResponse(OPS.get("mallGetPickupOptions"), options);
            assertTrue(options.getJsonArray("stores").getJsonObject(0).getJsonArray("staff").isEmpty());
            JsonObject order = placePickupOrder(env, member, "j1-order", skuId, storeId);
            String no = order.getString("orderNo");
            JsonObject raceOrder = placePickupOrder(env, member, "j1-race", skuId, storeId);
            assertStatus(200, send(env, "PUT", ADMIN_PICKUP + "/settings", admin,
                    new JsonObject().put("enabled", false).put("version", 2)));
            assertStatus(409, send(env, "POST", "/api/v1/mall/orders", member, orderBody.put("idempotencyKey", "j1-off")));
            JsonObject credential = issueCredential(env, member, no);
            JsonObject qr = new JsonObject().put("code", credential.getString("credentialToken")).put("storeId", storeId);
            JsonObject code = new JsonObject().put("code", credential.getString("shortCode"));
            String staffPath = ADMIN_PICKUP + "/staff/" + staff.getString("id");
            assertStatus(200, send(env, "DELETE", staffPath, admin));
            assertStatus(403, send(env, "POST", VERIFY + "confirm", admin, qr));
            binding.remove("staffNo");
            assertStatus(200, send(env, "PUT", staffPath, admin, binding.put("version", 2).put("status", "ACTIVE")));
            JsonObject update = storeBody("J1_STORE", "平台店", null);
            update.remove("storeNo");
            assertStatus(200, send(env, "PUT", stores, admin, update.put("status", "DISABLED").put("version", 1)));
            assertStatus(403, send(env, "POST", VERIFY + "lookup", admin, code));
            assertStatus(200, send(env, "PUT", stores, admin, update.put("status", "ACTIVE").put("version", 2)));
            // Exercise a second, independently rate-limited operator, authorized for this same store.
            String verifier = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                    new JsonObject().put("username", "pickup-verifier").put("password", env.seedPassword))).body())
                    .getString("accessToken");
            String verifierId = queryString(env, "SELECT CAST(id AS CHAR) FROM sys_user WHERE username = 'pickup-verifier'");
            assertNotNull(verifierId);
            assertStatus(201, send(env, "POST", stores + "/staff", admin, new JsonObject()
                    .put("staffNo", "J2_OP").put("name", "核销人员").put("roleCode", "VERIFIER")
                    .put("mobile", "13900669006").put("operatorId", verifierId)));
            assertStatus(409, send(env, "POST", VERIFY + "confirm", verifier, qr));
            String raceNo = raceOrder.getString("orderNo");
            String oldToken = issueCredential(env, member, raceNo).getString("credentialToken");
            JsonObject oldPreview = lookup(env, verifier, VERIFY, oldToken);
            String replacement = issueCredential(env, member, raceNo).getString("credentialToken");
            assertStatus(409, send(env, "POST", VERIFY + "confirm", verifier, confirmation(oldPreview, replacement)));
            JsonObject checked = lookup(env, verifier, VERIFY, qr.getString("code"));
            assertStatus(409, send(env, "POST", VERIFY + "confirm", admin, confirmation(checked, qr.getString("code"))));
            assertStatus(409, send(env, "POST", VERIFY + "confirm", verifier,
                    confirmation(checked, qr.getString("code")).put("orderNo", raceNo)));
            assertStatus(409, send(env, "POST", VERIFY + "confirm", verifier,
                    confirmation(checked, replacement).put("orderNo", raceNo)));
            assertStatus(409, send(env, "POST", VERIFY + "confirm", verifier, new JsonObject().put("code", replacement)));
            assertStatus(403, send(env, "POST", VERIFY + "confirm", verifier,
                    confirmation(checked, qr.getString("code")).put("storeId", "99999")));
            assertEquals("PICKUP_PENDING_VERIFY", orderStatus(env, member, raceNo));
            assertEquals("PICKUP_PENDING_VERIFY", orderStatus(env, member, no));
            assertEquals(0L, accountBalance(env, "SELF_OPERATED_REVENUE", 1));
            assertEquals(0L, countRows(env, "SELECT COUNT(*) AS c FROM mall_pickup_credential WHERE status = 'USED'"));
            for (JsonObject input : List.of(qr, code)) {
                JsonObject preview = new JsonObject(assertStatus(200, send(env, "POST", VERIFY + "lookup", admin, input)).body());
                CONTRACT.validateResponse(OPS.get("mallAdminLookupPickupVerification"), preview);
                assertEquals(no, preview.getString("orderNo"));
                input.mergeIn(confirmation(preview, input.getString("code")));
            }
            var confirms = parallel(() -> send(env, "POST", VERIFY + "confirm", admin, qr),
                    () -> send(env, "POST", VERIFY + "confirm", admin, code));
            assertEquals(List.of(200, 409), confirms.stream().map(HttpResponse::statusCode).sorted().toList());
            JsonObject completed = new JsonObject(confirms.stream().filter(r -> r.statusCode() == 200).findFirst().orElseThrow().body());
            CONTRACT.validateResponse(OPS.get("mallAdminConfirmPickupVerification"), completed);
            assertEquals("COMPLETED", completed.getJsonObject("order").getString("status"));
            assertEquals(3000L, accountBalance(env, "SELF_OPERATED_REVENUE", 1));
            assertEquals(1L, countRows(env, "SELECT COUNT(*) AS c FROM sys_outbox_event WHERE biz_key = ?", "ORDER_COMPLETED:" + no));
            JsonObject logs = new JsonObject(assertStatus(200, send(env, "GET", VERIFY + "logs?storeId=" + storeId, admin)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminListPickupVerificationLogs"), logs);
            assertFalse(logs.encode().contains(qr.getString("code")));
            assertEquals(1L, logs.getJsonArray("items").stream().map(JsonObject.class::cast)
                    .filter(l -> "CONFIRM".equals(l.getString("action")) && "SUCCESS".equals(l.getString("result"))
                            && no.equals(l.getString("orderNo")) && staff.getString("id").equals(l.getString("staffId"))).count());
            approveRefund(env, admin, applyAfterSale(env, member, no, order.getString("orderItemId"), "j1-as"));
            assertEquals(0L, accountBalance(env, "SELF_OPERATED_REVENUE", 1));

            JsonObject raceCode = confirmation(lookup(env, admin, VERIFY, replacement), replacement);
            var race = parallel(() -> send(env, "POST", VERIFY + "confirm", admin, raceCode),
                    () -> send(env, "POST", "/api/v1/mall/after-sales", member,
                            refundBody(raceNo, raceOrder.getString("orderItemId"), "j1-as-race")));
            assertTrue(List.of(200, 409).contains(race.getFirst().statusCode()));
            boolean won = race.getFirst().statusCode() == 200;
            assertEquals(won ? 3000L : 0L, accountBalance(env, "SELF_OPERATED_REVENUE", 1));
            assertEquals(won ? 1L : 0L, countRows(env, "SELECT COUNT(*) AS c FROM mall_pickup_credential WHERE order_no=? AND status='USED'", raceNo));
            approveRefund(env, admin, new JsonObject(assertStatus(201, race.getLast()).body())
                    .getJsonObject("afterSale").getString("afterSaleNo"));
            assertStatus(409, send(env, "POST", VERIFY + "confirm", admin, raceCode));
            assertEquals(0L, accountBalance(env, "SELF_OPERATED_REVENUE", 1));
            assertEquals(20_000L, accountBalance(env, "BUYER_BALANCE", memberId));
            assertTrue(await(new LedgerFacade(env.setup).reconciliation().reconcile("mall-default")).balanced());
        }
    }

    private static final String MERCHANT_VERIFY = "/api/v1/mall/merchant/pickup/verification/";

    private JsonObject lookup(TestEnvironment env, String operator, String path, String code) throws Exception {
        return new JsonObject(assertStatus(200, send(env, "POST", path + "lookup", operator,
                new JsonObject().put("code", code))).body());
    }

    private static JsonObject confirmation(JsonObject preview, String code) {
        return new JsonObject().put("code", code).put("orderNo", preview.getString("orderNo"))
                .put("storeId", preview.getString("storeId")).put("previewId", preview.getString("previewId"));
    }

    private void approveRefund(TestEnvironment env, String admin, String afterSaleNo) throws Exception {
        var result = new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/admin/after-sales/" + afterSaleNo + "/arbitrate", admin,
                new JsonObject().put("decision", "APPROVE").put("remark", "自提退款"))).body());
        assertEquals("REFUNDED", result.getJsonObject("afterSale").getString("status"));
    }

    @Test
    void pickupVerificationCredentialConcurrencyAuditAndAfterSaleRace(@TempDir Path tempDir)
            throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        try (var env = new TestEnvironment(tempDir.resolve("i2"))) {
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
            String catId = createCategory(env, admin, "I2_CAT", "I2自提核销");
            String merchantA = onboardMerchant(env, admin, "I2_MA", "I2店铺A", "i2_owner_a");
            String merchantB = onboardMerchant(env, admin, "I2_MB", "I2店铺B", "i2_owner_b");
            String merchantAId = merchantId(env, merchantA);
            String tplA = createShippingTemplate(env, merchantA, "I2_MA_SHIP", "A店运费", 800L);
            JsonObject spuA = createMerchantSpu(env, admin, merchantA, catId, tplA,
                    "I2_SPU_A", "I2_SKU_A", 3000L, 30L);
            String spuAId = spuA.getString("spuId");
            String skuA = spuA.getString("skuId");
            String ownerOperatorId = myOperatorId(env, merchantA);
            String merchantBOperatorId = myOperatorId(env, merchantB);

            String m1 = registerAndLoginMember(env, "13900669001", "I2买家甲");
            String m2 = registerAndLoginMember(env, "13900669002", "I2买家乙");
            fundMemberBalance(env, getMyMemberId(env, m1), 200_000L);
            fundMemberBalance(env, getMyMemberId(env, m2), 200_000L);

            // Enable pickup and create two stores for merchant A; bind staff to store A only.
            JsonObject setting = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/admin/pickup/settings", admin,
                    new JsonObject().put("enabled", true).put("version", 1))).body());
            assertTrue(setting.getBoolean("enabled"));
            JsonObject storeA = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/stores", merchantA,
                    storeBody("I2_STORE_A", "I2自提A店", null))).body());
            JsonObject storeB = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/stores", merchantA,
                    storeBody("I2_STORE_B", "I2自提B店", null))).body());
            String storeAId = storeA.getString("id");
            String storeBId = storeB.getString("id");
            for (String storeId : List.of(storeAId, storeBId)) {
                assertStatus(200, send(env, "PUT",
                        "/api/v1/mall/merchant/pickup/stores/" + storeId + "/products", merchantA,
                        new JsonObject().put("spuIds", new JsonArray().add(spuAId))));
            }
            JsonObject ownerStaff = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId + "/staff", merchantA,
                    new JsonObject().put("staffNo", "I2_STAFF_A").put("name", "核销员A")
                            .put("mobile", "13900669011").put("roleCode", "VERIFIER")
                            .put("operatorId", ownerOperatorId))).body());
            String ownerStaffId = ownerStaff.getString("id");
            HttpResponse<String> merchantBStaffAttempt = send(env, "POST",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId + "/staff", merchantB,
                    new JsonObject().put("staffNo", "I2_BAD").put("name", "跨店核销")
                            .put("mobile", "13900669012").put("roleCode", "VERIFIER"));
            assertEquals(403, merchantBStaffAttempt.statusCode(), merchantBStaffAttempt.body());

            // Create a second merchant-A operator and bind it to store A for revoke/rate-limit checks.
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/operators", merchantA,
                    new JsonObject().put("username", "i2_operator")
                            .put("password", "Operator123!").put("displayName", "I2核销员")
                            .put("roleCode", "OPERATOR")));
            String operatorToken = loginMerchant(env, "i2_operator", "Operator123!");
            String operatorId = myOperatorId(env, operatorToken);
            JsonObject opStaff = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId + "/staff", merchantA,
                    new JsonObject().put("staffNo", "I2_STAFF_OP").put("name", "核销操作员")
                            .put("mobile", "13900669013").put("roleCode", "VERIFIER")
                            .put("operatorId", operatorId))).body());
            String opStaffId = opStaff.getString("id");

            // Order 1 at store A (member 1): issue credential, verify hashes & safe logs, concurrent confirm once.
            JsonObject order1 = placePickupOrder(env, m1, "i2-order-1", skuA, storeAId);
            String order1No = order1.getString("orderNo");
            String order1PayNo = order1.getString("payOrderNo");
            assertEquals("PICKUP_PENDING_VERIFY", orderStatus(env, m1, order1No));
            JsonObject cred1 = issueCredential(env, m1, order1No);
            String token1 = cred1.getString("credentialToken");
            String code1 = cred1.getString("shortCode");
            assertEquals(6, code1.length());
            assertEquals(5, cred1.getInteger("maxAttempts"));
            assertEquals("A店店长", storeBody("X", "X", null).getString("contactName"));
            assertTrue(cred1.getString("storeAddress").contains("文三路 99 号"));
            JsonObject credRow = queryRow(env, """
                    SELECT token_hash, short_code_hash, short_code_salt, status, attempts, max_attempts
                    FROM mall_pickup_credential WHERE tenant_id = 'default' AND order_no = ?
                    ORDER BY id DESC LIMIT 1
                    """, order1No);
            assertEquals(64, credRow.getString("token_hash").length());
            assertNotEquals(token1, credRow.getString("token_hash"));
            assertNotEquals(code1, credRow.getString("short_code_hash"));
            assertFalse(credRow.getString("token_hash").contains(token1));
            assertFalse(credRow.getString("short_code_hash").contains(code1));
            assertEquals("ACTIVE", credRow.getString("status"));

            // Cross-store: merchant B has no staff binding; merchant A owner is bound to store A only.
            JsonObject order2 = placePickupOrder(env, m2, "i2-order-2", skuA, storeBId);
            String order2No = order2.getString("orderNo");
            JsonObject cred2 = issueCredential(env, m2, order2No);
            String token2 = cred2.getString("credentialToken");
            HttpResponse<String> merchantBLookup = send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/lookup", merchantB,
                    new JsonObject().put("code", token2));
            assertEquals(403, merchantBLookup.statusCode(), merchantBLookup.body());
            assertEquals("MALL_PICKUP_STAFF_NOT_AUTHORIZED",
                    new JsonObject(merchantBLookup.body()).getString("errorCode"));
            HttpResponse<String> crossStoreOwner = send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/confirm", merchantA,
                    new JsonObject().put("code", token2));
            assertEquals(403, crossStoreOwner.statusCode(), crossStoreOwner.body());
            assertEquals("MALL_PICKUP_STAFF_NOT_AUTHORIZED",
                    new JsonObject(crossStoreOwner.body()).getString("errorCode"));
            HttpResponse<String> wrongStoreParam = send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/lookup", merchantA,
                    new JsonObject().put("code", token1).put("storeId", storeBId));
            assertEquals(403, wrongStoreParam.statusCode(), wrongStoreParam.body());

            // Even with the same numeric operator ID and a platform binding, Admin cannot verify a merchant order.
            JsonObject platform = new JsonObject(assertStatus(201, send(env, "POST", ADMIN_PICKUP + "/stores", admin,
                    storeBody("J1_PLATFORM", "平台门店", null))).body());
            String platformId = platform.getString("id");
            assertStatus(201, send(env, "POST", ADMIN_PICKUP + "/stores/" + platformId + "/staff", admin,
                    new JsonObject().put("staffNo", "J1_PLATFORM_OP").put("name", "平台人员")
                            .put("mobile", "13900669005").put("roleCode", "VERIFIER").put("operatorId", "1")));
            assertStatus(409, send(env, "PUT", ADMIN_PICKUP + "/stores/" + platformId + "/products", admin,
                    new JsonObject().put("spuIds", new JsonArray().add(spuAId))));
            assertStatus(403, send(env, "POST", VERIFY + "confirm", admin, new JsonObject().put("code", token1)));
            assertStatus(403, send(env, "GET", VERIFY + "logs?storeId=" + storeAId, admin));
            assertStatus(403, send(env, "GET", "/api/v1/mall/merchant/pickup/verification/logs?storeId=" + platformId, merchantA));
            assertStatus(401, send(env, "GET", VERIFY + "logs", merchantA));
            assertStatus(401, send(env, "GET", "/api/v1/mall/merchant/pickup/verification/logs", admin));
            assertEquals(0L, countRows(env, "SELECT COUNT(*) AS c FROM mall_pickup_verify_log WHERE actor_merchant_id IS NULL AND order_no = ?", order1No));

            // Authorized owner lookup by QR token and by 6-digit short code (does not consume credential).
            JsonObject preview1 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/lookup", merchantA,
                    new JsonObject().put("code", token1))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantLookupPickupVerification"), preview1);
            assertEquals(order1No, preview1.getString("orderNo"));
            assertEquals("PICKUP_PENDING_VERIFY", preview1.getString("orderStatus"));
            assertEquals("PICKUP", preview1.getString("fulfillmentType"));
            assertEquals(storeAId, preview1.getString("storeId"));
            assertEquals("I2自提A店", preview1.getString("storeName"));
            assertTrue(preview1.getString("buyerDisplayName").contains("**"));
            assertFalse(preview1.encode().contains("I2买家甲"));
            assertEquals(1, preview1.getJsonArray("items").size());
            assertEquals(3000L, preview1.getLong("payableAmountCents"));
            assertEquals(5, preview1.getInteger("attemptsRemaining"));
            JsonObject previewShort = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/lookup", merchantA,
                    new JsonObject().put("code", code1))).body());
            assertEquals(order1No, previewShort.getString("orderNo"));

            long settlementBalanceBefore = merchantSettlementBalance(env, merchantAId);
            List<HttpResponse<String>> confirmRace = parallel(
                    () -> send(env, "POST", "/api/v1/mall/merchant/pickup/verification/confirm",
                            merchantA, confirmation(previewShort, code1)),
                    () -> send(env, "POST", "/api/v1/mall/merchant/pickup/verification/confirm",
                            merchantA, confirmation(preview1, token1)));
            long successCount = confirmRace.stream().filter(r -> r.statusCode() == 200).count();
            long conflictCount = confirmRace.stream().filter(r -> r.statusCode() == 409).count();
            assertEquals(1L, successCount, "Exactly one concurrent confirmation must succeed");
            assertEquals(1L, conflictCount, "Second concurrent confirmation must be rejected");
            HttpResponse<String> successResp = confirmRace.stream()
                    .filter(r -> r.statusCode() == 200).findFirst().orElseThrow();
            JsonObject completedOrder = new JsonObject(successResp.body());
            CONTRACT.validateResponse(OPS.get("mallMerchantConfirmPickupVerification"), completedOrder);
            assertEquals("COMPLETED", completedOrder.getJsonObject("order").getString("status"));
            assertNotNull(completedOrder.getJsonObject("order").getString("completedAt"));
            assertEquals("PICKUP", completedOrder.getJsonObject("order").getString("fulfillmentType"));
            JsonObject usedCred = queryRow(env, """
                    SELECT status, used_at, used_by_staff_id, used_by_operator_id
                    FROM mall_pickup_credential WHERE tenant_id = 'default' AND order_no = ?
                    ORDER BY id DESC LIMIT 1
                    """, order1No);
            assertEquals("USED", usedCred.getString("status"));
            assertNotNull(usedCred.getString("used_at"));
            assertEquals(ownerStaffId, usedCred.getString("used_by_staff_id"));
            assertEquals(ownerOperatorId, usedCred.getString("used_by_operator_id"));
            assertEquals(1L, countRows(env, """
                    SELECT COUNT(*) AS c FROM sys_outbox_event
                    WHERE topic = 'mall.order.completed' AND biz_key = ?
                    """, "ORDER_COMPLETED:" + order1No));
            assertEquals(1L, countRows(env, """
                    SELECT COUNT(*) AS c FROM sys_outbox_event
                    WHERE topic = 'mall.order.auto_review' AND biz_key = ?
                    """, "ORDER_AUTO_REVIEW:" + order1No));
            long settlementBalanceAfter = merchantSettlementBalance(env, merchantAId);
            assertTrue(settlementBalanceAfter > settlementBalanceBefore,
                    "Pickup completion must post merchant settlement once");
            waitUntil(() -> notificationCount(env, m1, "PICKUP_VERIFIED", order1No) == 1L, 12_000L);
            JsonObject replayConfirm = new JsonObject(assertStatus(409, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/confirm", merchantA,
                    new JsonObject().put("code", token1))).body());
            assertTrue(List.of("MALL_PICKUP_CREDENTIAL_USED", "MALL_PICKUP_CREDENTIAL_INVALID")
                    .contains(replayConfirm.getString("errorCode")));
            assertEquals(1L, countRows(env, """
                    SELECT COUNT(*) AS c FROM sys_outbox_event
                    WHERE topic = 'mall.order.completed' AND biz_key = ?
                    """, "ORDER_COMPLETED:" + order1No));
            assertEquals(settlementBalanceAfter, merchantSettlementBalance(env, merchantAId),
                    "Repeated confirm must not post settlement again");
            assertEquals(1L, notificationCount(env, m1, "PICKUP_VERIFIED", order1No));

            // Expired code & credential attempt limit.
            JsonObject order3 = placePickupOrder(env, m2, "i2-order-3", skuA, storeAId);
            String order3No = order3.getString("orderNo");
            JsonObject cred3 = issueCredential(env, m2, order3No);
            String token3 = cred3.getString("credentialToken");
            JsonObject preview3 = lookup(env, merchantA, MERCHANT_VERIFY, token3);
            await(env.setup.preparedQuery("""
                    UPDATE mall_pickup_credential
                    SET created_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 10 SECOND),
                        expires_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 5 SECOND)
                    WHERE tenant_id = 'default' AND order_no = ?
                    """).execute(Tuple.of(order3No)));
            HttpResponse<String> expired = send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/confirm", merchantA,
                    confirmation(preview3, token3));
            assertEquals(409, expired.statusCode(), expired.body());
            assertEquals("MALL_PICKUP_CREDENTIAL_EXPIRED",
                    new JsonObject(expired.body()).getString("errorCode"));
            assertEquals("PICKUP_PENDING_VERIFY", orderStatus(env, m2, order3No));
            assertEquals("EXPIRED", queryString(env,
                    "SELECT status FROM mall_pickup_credential WHERE tenant_id = 'default' AND order_no = ? ORDER BY id DESC LIMIT 1",
                    order3No));
            JsonObject cred3b = issueCredential(env, m2, order3No);
            String token3b = cred3b.getString("credentialToken");
            await(env.setup.preparedQuery("""
                    UPDATE mall_pickup_credential
                    SET attempts = max_attempts
                    WHERE tenant_id = 'default' AND order_no = ? AND status = 'ACTIVE'
                    """).execute(Tuple.of(order3No)));
            HttpResponse<String> attemptsExceeded = send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/lookup", merchantA,
                    new JsonObject().put("code", token3b));
            assertEquals(409, attemptsExceeded.statusCode(), attemptsExceeded.body());
            assertEquals("MALL_PICKUP_CREDENTIAL_ATTEMPTS_EXCEEDED",
                    new JsonObject(attemptsExceeded.body()).getString("errorCode"));

            // Refund race: open after-sale blocks verification, cancel restores verifiability.
            JsonObject order4 = placePickupOrder(env, m1, "i2-order-4", skuA, storeAId);
            String order4No = order4.getString("orderNo");
            String order4ItemId = order4.getString("orderItemId");
            JsonObject cred4 = issueCredential(env, m1, order4No);
            String token4 = cred4.getString("credentialToken");
            JsonObject preview4 = lookup(env, merchantA, MERCHANT_VERIFY, token4);
            String asNo4 = applyAfterSale(env, m1, order4No, order4ItemId, "i2-as-4");
            HttpResponse<String> blocked = send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/confirm", merchantA,
                    confirmation(preview4, token4));
            assertEquals(409, blocked.statusCode(), blocked.body());
            assertEquals("MALL_PICKUP_ORDER_HAS_OPEN_AFTER_SALE",
                    new JsonObject(blocked.body()).getString("errorCode"));
            assertEquals("ACTIVE", queryString(env,
                    "SELECT status FROM mall_pickup_credential WHERE tenant_id = 'default' AND order_no = ? ORDER BY id DESC LIMIT 1",
                    order4No));
            assertStatus(200, send(env, "POST", "/api/v1/mall/after-sales/" + asNo4 + "/cancel", m1, null));
            // A pre-J2 client can still confirm its latest successful lookup by code alone.
            lookup(env, merchantA, MERCHANT_VERIFY, token4);
            JsonObject completed4 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/confirm", merchantA,
                    new JsonObject().put("code", token4))).body());
            assertEquals("COMPLETED", completed4.getJsonObject("order").getString("status"));

            // Fully refunded pickup order cannot be verified.
            JsonObject order5 = placePickupOrder(env, m2, "i2-order-5", skuA, storeAId);
            String order5No = order5.getString("orderNo");
            String order5ItemId = order5.getString("orderItemId");
            JsonObject cred5 = issueCredential(env, m2, order5No);
            JsonObject preview5 = lookup(env, merchantA, MERCHANT_VERIFY, cred5.getString("credentialToken"));
            String asNo5 = applyAfterSale(env, m2, order5No, order5ItemId, "i2-as-5");
            JsonObject refunded5 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/after-sales/" + asNo5 + "/review", merchantA,
                    new JsonObject().put("decision", "APPROVE").put("remark", "全额退款"))).body());
            assertEquals("REFUNDED", refunded5.getJsonObject("afterSale").getString("status"));
            HttpResponse<String> refundedVerify = send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/confirm", merchantA,
                    confirmation(preview5, cred5.getString("credentialToken")));
            assertEquals(409, refundedVerify.statusCode(), refundedVerify.body());
            assertEquals("MALL_PICKUP_ORDER_NOT_VERIFIABLE",
                    new JsonObject(refundedVerify.body()).getString("errorCode"));
            assertEquals("PICKUP_PENDING_VERIFY", orderStatus(env, m2, order5No));

            // Revoked staff permission blocks verification; restoring permission allows it.
            JsonObject order6 = placePickupOrder(env, m1, "i2-order-6", skuA, storeAId);
            String order6No = order6.getString("orderNo");
            JsonObject cred6 = issueCredential(env, m1, order6No);
            String token6 = cred6.getString("credentialToken");
            JsonObject preview6 = lookup(env, operatorToken, MERCHANT_VERIFY, token6);
            assertStatus(200, send(env, "DELETE",
                    "/api/v1/mall/merchant/pickup/staff/" + opStaffId, merchantA));
            HttpResponse<String> revoked = send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/confirm", operatorToken,
                    confirmation(preview6, token6));
            assertEquals(403, revoked.statusCode(), revoked.body());
            assertEquals("MALL_PICKUP_STAFF_NOT_AUTHORIZED",
                    new JsonObject(revoked.body()).getString("errorCode"));
            assertEquals("PICKUP_PENDING_VERIFY", orderStatus(env, m1, order6No));
            assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/merchant/pickup/staff/" + opStaffId, merchantA,
                    new JsonObject().put("version", opStaff.getInteger("version") + 1)
                            .put("name", "核销操作员").put("mobile", "13900669013")
                            .put("roleCode", "VERIFIER").put("operatorId", operatorId)
                            .put("status", "ACTIVE")));
            assertStatus(409, send(env, "POST", MERCHANT_VERIFY + "confirm", operatorToken, confirmation(preview6, token6)));
            JsonObject fresh6 = lookup(env, operatorToken, MERCHANT_VERIFY, token6);
            JsonObject confirmed6 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/confirm", operatorToken,
                    confirmation(fresh6, token6))).body());
            assertEquals("COMPLETED", confirmed6.getJsonObject("order").getString("status"));

            // Anti-guessing: repeated bad codes hit staff failure rate limit.
            JsonObject order7 = placePickupOrder(env, m2, "i2-order-7", skuA, storeAId);
            String order7No = order7.getString("orderNo");
            JsonObject cred7 = issueCredential(env, m2, order7No);
            String token7 = cred7.getString("credentialToken");
            boolean hitRateLimit = false;
            for (int i = 0; i < 12; i++) {
                HttpResponse<String> bad = send(env, "POST",
                        "/api/v1/mall/merchant/pickup/verification/lookup", operatorToken,
                        new JsonObject().put("code", "invalid-token-" + i + "-" + UUID.randomUUID()));
                if (bad.statusCode() == 429) {
                    hitRateLimit = true;
                    break;
                }
                assertEquals(409, bad.statusCode(), bad.body());
            }
            assertTrue(hitRateLimit || send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/lookup", operatorToken,
                    new JsonObject().put("code", "another-invalid-" + UUID.randomUUID())).statusCode() == 429);
            HttpResponse<String> rateLimited = send(env, "POST",
                    "/api/v1/mall/merchant/pickup/verification/confirm", operatorToken,
                    new JsonObject().put("code", token7));
            assertEquals(429, rateLimited.statusCode(), rateLimited.body());
            assertEquals("MALL_PICKUP_VERIFY_RATE_LIMITED",
                    new JsonObject(rateLimited.body()).getString("errorCode"));
            assertEquals("PICKUP_PENDING_VERIFY", orderStatus(env, m2, order7No));

            // Concurrent refund-apply vs verification leaves one consistent outcome and no duplicate settlement.
            JsonObject order8 = placePickupOrder(env, m1, "i2-order-8", skuA, storeAId);
            String order8No = order8.getString("orderNo");
            String order8ItemId = order8.getString("orderItemId");
            JsonObject cred8 = issueCredential(env, m1, order8No);
            String token8 = cred8.getString("credentialToken");
            JsonObject preview8 = lookup(env, merchantA, MERCHANT_VERIFY, token8);
            long merchantBalanceBeforeRace = merchantSettlementBalance(env, merchantAId);
            List<HttpResponse<String>> race8 = parallel(
                    () -> send(env, "POST", "/api/v1/mall/merchant/pickup/verification/confirm",
                            merchantA, confirmation(preview8, token8)),
                    () -> send(env, "POST", "/api/v1/mall/after-sales", m1,
                            new JsonObject().put("idempotencyKey", "i2-as-8")
                                    .put("orderNo", order8No).put("afterSaleType", "REFUND_ONLY")
                                    .put("reasonCode", "QUALITY_ISSUE").put("description", "竞态售后")
                                    .put("refundShippingCents", 0)
                                    .put("items", new JsonArray().add(new JsonObject()
                                            .put("orderItemId", order8ItemId).put("quantity", 1)))));
            HttpResponse<String> confirm8 = race8.get(0);
            HttpResponse<String> apply8 = race8.get(1);
            if (confirm8.statusCode() == 200) {
                assertEquals(201, apply8.statusCode(), "After verify wins, post-completion refund is allowed");
                assertEquals("COMPLETED", orderStatus(env, m1, order8No));
                assertEquals(1L, countRows(env, """
                        SELECT COUNT(*) AS c FROM sys_outbox_event
                        WHERE topic = 'mall.order.completed' AND biz_key = ?
                        """, "ORDER_COMPLETED:" + order8No));
                assertTrue(merchantSettlementBalance(env, merchantAId) > merchantBalanceBeforeRace);
            } else {
                assertEquals(409, confirm8.statusCode(), confirm8.body());
                assertEquals(201, apply8.statusCode(), apply8.body());
                assertEquals("PICKUP_PENDING_VERIFY", orderStatus(env, m1, order8No));
                assertEquals(0L, countRows(env, """
                        SELECT COUNT(*) AS c FROM sys_outbox_event
                        WHERE topic = 'mall.order.completed' AND biz_key = ?
                        """, "ORDER_COMPLETED:" + order8No));
                assertEquals(merchantBalanceBeforeRace, merchantSettlementBalance(env, merchantAId));
            }

            // Audit log query: scoped, includes operator/time, and never exposes plaintext code/token.
            JsonObject logs = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/pickup/verification/logs?storeId=" + storeAId
                            + "&page=1&pageSize=100", merchantA, null)).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantListPickupVerificationLogs"), logs);
            assertTrue(logs.getLong("total") > 0L);
            String logsRaw = logs.encode();
            for (String secret : List.of(token1, code1, token2, token4, token6, token7, token8)) {
                assertFalse(logsRaw.contains(secret), "Audit log response must not expose plaintext credential");
            }
            assertTrue(logs.getJsonArray("items").stream().map(JsonObject.class::cast)
                    .anyMatch(item -> "CONFIRM".equals(item.getString("action"))
                            && "SUCCESS".equals(item.getString("result"))));
            assertTrue(logs.getJsonArray("items").stream().map(JsonObject.class::cast)
                    .anyMatch(item -> "FAILED".equals(item.getString("result"))
                            && item.getString("reasonCode") != null
                            && item.containsKey("operatorId")
                            && item.containsKey("createdAt")));
            assertTrue(countRows(env, """
                    SELECT COUNT(*) AS c FROM mall_pickup_verify_log
                    WHERE tenant_id = 'default' AND result = 'FAILED' AND reason_code = 'PICKUP_STAFF_NOT_AUTHORIZED'
                    """) >= 1L);
            assertTrue(countRows(env, """
                    SELECT COUNT(*) AS c FROM mall_pickup_verify_log
                    WHERE tenant_id = 'default' AND operator_id = ?
                      AND result = 'FAILED' AND reason_code = 'PICKUP_VERIFY_RATE_LIMITED'
                    """, Long.parseLong(operatorId)) >= 1L);

            ReconcileReport ledgerReport = await(new LedgerFacade(env.setup)
                    .reconciliation().reconcile("mall-default"));
            assertTrue(ledgerReport.balanced(), "Expected balanced ledger: " + ledgerReport);
        }
    }

    private static JsonObject storeBody(String storeNo, String name, String merchantId) {
        var hours = new JsonArray();
        for (int day = 1; day <= 7; day++) {
            hours.add(new JsonObject().put("dayOfWeek", day).put("openTime", "09:00")
                    .put("closeTime", "18:00").put("closed", false));
        }
        var body = new JsonObject()
                .put("storeNo", storeNo).put("name", name)
                .put("contactName", "A店店长").put("contactMobile", "13900669010")
                .put("provinceName", "浙江省").put("cityName", "杭州市").put("districtName", "西湖区")
                .put("detailAddress", "文三路 99 号").put("regionCode", "330106")
                .put("businessHours", hours).put("status", "ACTIVE");
        if (merchantId != null) {
            body.put("merchantId", merchantId);
        }
        return body;
    }

    private JsonObject placePickupOrder(TestEnvironment env, String memberToken, String idemKey,
                                        String skuId, String storeId) throws Exception {
        JsonObject placed = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/orders", memberToken, new JsonObject()
                        .put("idempotencyKey", idemKey)
                        .put("items", new JsonArray().add(new JsonObject()
                                .put("skuId", skuId).put("quantity", 1)))
                        .put("payChannel", "LEDGER_BALANCE")
                        .put("fulfillmentType", "PICKUP")
                        .put("pickupStoreId", storeId))).body());
        String payOrderNo = placed.getJsonObject("payOrder").getString("payOrderNo");
        assertStatus(200, send(env, "POST",
                "/api/v1/mall/pay-orders/" + payOrderNo + "/pay-balance", memberToken, null));
        JsonObject orderNode = placed.getJsonArray("orders").getJsonObject(0).getJsonObject("order");
        String itemId = placed.getJsonArray("orders").getJsonObject(0)
                .getJsonArray("items").getJsonObject(0).getString("id");
        return new JsonObject()
                .put("orderNo", orderNode.getString("orderNo"))
                .put("payOrderNo", payOrderNo)
                .put("orderItemId", itemId);
    }

    private JsonObject issueCredential(TestEnvironment env, String memberToken, String orderNo)
            throws Exception {
        JsonObject credential = new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/orders/" + orderNo + "/pickup-credential", memberToken, null)).body());
        CONTRACT.validateResponse(OPS.get("mallIssuePickupCredential"), credential);
        return credential;
    }

    private String applyAfterSale(TestEnvironment env, String memberToken, String orderNo,
                                  String orderItemId, String idemKey) throws Exception {
        JsonObject applied = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/after-sales", memberToken, refundBody(orderNo, orderItemId, idemKey))).body());
        return applied.getJsonObject("afterSale").getString("afterSaleNo");
    }

    private static JsonObject refundBody(String orderNo, String orderItemId, String idemKey) {
        return new JsonObject().put("idempotencyKey", idemKey).put("orderNo", orderNo)
                        .put("afterSaleType", "REFUND_ONLY").put("reasonCode", "QUALITY_ISSUE")
                        .put("description", "售后")
                        .put("refundShippingCents", 0)
                        .put("items", new JsonArray().add(new JsonObject()
                                .put("orderItemId", orderItemId).put("quantity", 1)));
    }

    private String orderStatus(TestEnvironment env, String memberToken, String orderNo) throws Exception {
        return new JsonObject(assertStatus(200, send(env, "GET",
                "/api/v1/mall/orders/" + orderNo, memberToken)).body())
                .getJsonObject("order").getString("status");
    }

    private long notificationCount(TestEnvironment env, String token, String eventType, String bizNo) {
        try {
            HttpResponse<String> resp = send(env, "GET",
                    "/api/v1/mall/notifications?page=1&pageSize=50&eventType=" + eventType, token);
            if (resp.statusCode() != 200) return -1L;
            return new JsonObject(resp.body()).getJsonArray("items").stream()
                    .map(JsonObject.class::cast)
                    .filter(it -> bizNo.equals(it.getString("bizNo")))
                    .count();
        } catch (Exception e) {
            return -1L;
        }
    }

    private long merchantSettlementBalance(TestEnvironment env, String merchantId) throws Exception {
        return accountBalance(env, "MERCHANT_SETTLEMENT_PAYABLE", Long.parseLong(merchantId));
    }

    private long accountBalance(TestEnvironment env, String role, long owner) throws Exception {
        String code = LedgerGateMallLedgerPort.accountCode(role, owner);
        var rows = await(env.setup.preparedQuery("""
                SELECT COALESCE(MAX(balance), 0) AS balance
                FROM ledger_account
                WHERE ledger_code = 'mall-default' AND account_code = ?
                """).execute(Tuple.of(code))).iterator();
        return rows.hasNext() ? rows.next().getLong("balance") : 0L;
    }

    private List<HttpResponse<String>> parallel(ThrowingCallable first, ThrowingCallable second)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<HttpResponse<String>> f1 = pool.submit(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return first.call();
            });
            Future<HttpResponse<String>> f2 = pool.submit(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return second.call();
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            List<HttpResponse<String>> out = new ArrayList<>();
            out.add(f1.get(30, TimeUnit.SECONDS));
            out.add(f2.get(30, TimeUnit.SECONDS));
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface ThrowingCallable {
        HttpResponse<String> call() throws Exception;
    }

    private static long countRows(TestEnvironment env, String sql, Object... args) throws Exception {
        if (args.length == 0) {
            var rows = await(env.setup.query(sql).execute()).iterator();
            return rows.hasNext() ? rows.next().getLong("c") : 0L;
        }
        var rows = await(env.setup.preparedQuery(sql).execute(Tuple.from(args))).iterator();
        return rows.hasNext() ? rows.next().getLong("c") : 0L;
    }

    private static JsonObject queryRow(TestEnvironment env, String sql, Object... args) throws Exception {
        var rows = await(args.length == 0
                ? env.setup.query(sql).execute()
                : env.setup.preparedQuery(sql).execute(Tuple.from(args))).iterator();
        if (!rows.hasNext()) return null;
        var row = rows.next();
        var json = new JsonObject();
        for (int i = 0; i < row.size(); i++) {
            String col = row.getColumnName(i);
            json.put(col, row.getValue(col));
        }
        return json;
    }

    private static String queryString(TestEnvironment env, String sql, Object... args) {
        try {
            var rows = await(env.setup.preparedQuery(sql).execute(Tuple.from(args))).iterator();
            return rows.hasNext() ? rows.next().getString(0) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static void waitUntil(ThrowingBooleanSupplier condition, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(100L);
        }
        fail("Condition not satisfied within " + timeoutMs + " ms");
    }

    @FunctionalInterface
    private interface ThrowingBooleanSupplier {
        boolean getAsBoolean() throws Exception;
    }

    private static JsonObject sku(String code, String name, long price, long stock) {
        return new JsonObject().put("skuCode", code).put("skuName", name)
                .put("spec", new JsonObject().put("color", "default"))
                .put("salePriceCents", price).put("initialStock", stock);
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
                        .put("title", "I2商品-" + spuCode).put("itemType", "PHYSICAL")
                        .put("shippingTemplateId", shippingTemplateId)
                        .put("skus", new JsonArray().add(sku(skuCode, "标准款", price, stock))));
        JsonObject spu = new JsonObject(assertStatus(201, createResp).body());
        String spuId = spu.getJsonObject("spu").getString("id");
        String skuId = spu.getJsonArray("skus").getJsonObject(0).getString("id");
        assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuId + "/publish",
                merchantToken, null));
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/audit", adminToken,
                new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));
        return new JsonObject().put("spuId", spuId).put("skuId", skuId);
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
                        .put("idempotencyKey", "i2-app-" + UUID.randomUUID())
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
        return loginMerchant(env, username, "Merchant123!");
    }

    private String loginMerchant(TestEnvironment env, String username, String password) throws Exception {
        JsonObject resp = new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/merchant/auth/login", null, new JsonObject()
                        .put("username", username).put("password", password))).body());
        return resp.getString("accessToken");
    }

    private String merchantId(TestEnvironment env, String token) throws Exception {
        return new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/merchant/me", token)).body())
                .getJsonObject("merchant").getString("merchantId");
    }

    private String myOperatorId(TestEnvironment env, String token) throws Exception {
        return new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/merchant/me", token)).body())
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
                ledgerCode, "fund-i2-" + memberIdStr + "-" + UUID.randomUUID(), TxType.GRANT,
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
}
