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
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase I1:
 * pickup switch default-off, admin/merchant store + hours + eligible products + verification staff,
 * storefront options, preview/submit validation (disabled store, unsupported product, cross-store rejection),
 * zero shipping fee for pickup, order store snapshot, PICKUP_PENDING_VERIFY after payment (not completion/shipment),
 * unpaid pickup cancellation, store disable, and delivery order regression.
 */
final class MallPhaseI1RealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-i1-payment-hmac-secret-32b";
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
    void pickupStoresDefaultOffValidationSnapshotPendingVerifyAndDeliveryRegression(@TempDir Path tempDir)
            throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        try (var env = new TestEnvironment(tempDir.resolve("i1"))) {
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
            String catId = createCategory(env, admin, "I1_CAT", "I1门店自提");
            String merchantA = onboardMerchant(env, admin, "I1_MA", "I1店铺A", "i1_owner_a");
            String merchantB = onboardMerchant(env, admin, "I1_MB", "I1店铺B", "i1_owner_b");
            String merchantAId = merchantId(env, merchantA);
            String merchantBId = merchantId(env, merchantB);
            String tplA = createShippingTemplate(env, merchantA, "I1_MA_SHIP", "A店运费", 800L);
            String tplB = createShippingTemplate(env, merchantB, "I1_MB_SHIP", "B店运费", 600L);
            JsonObject spuA = createMerchantSpu(env, admin, merchantA, catId, tplA,
                    "I1_SPU_A", "I1_SKU_A", 3000L, 20L);
            JsonObject spuA2 = createMerchantSpu(env, admin, merchantA, catId, tplA,
                    "I1_SPU_A2", "I1_SKU_A2", 2500L, 20L);
            JsonObject spuB = createMerchantSpu(env, admin, merchantB, catId, tplB,
                    "I1_SPU_B", "I1_SKU_B", 2000L, 20L);
            String spuAId = spuA.getString("spuId");
            String skuA = spuA.getString("skuId");
            String spuA2Id = spuA2.getString("spuId");
            String skuA2 = spuA2.getString("skuId");
            String spuBId = spuB.getString("spuId");
            String skuB = spuB.getString("skuId");

            String m1 = registerAndLoginMember(env, "13900559001", "I1会员甲");
            String m2 = registerAndLoginMember(env, "13900559002", "I1会员乙");
            fundMemberBalance(env, getMyMemberId(env, m1), 100_000L);
            fundMemberBalance(env, getMyMemberId(env, m2), 100_000L);

            // Pickup switch is disabled by default.
            JsonObject setting0 = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/pickup/settings", admin)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminGetPickupSetting"), setting0);
            assertFalse(setting0.getBoolean("enabled"));
            assertEquals(1L, setting0.getLong("version"));
            JsonObject optionsOff = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/pickup/options?spuIds=" + spuAId, null)).body());
            CONTRACT.validateResponse(OPS.get("mallGetPickupOptions"), optionsOff);
            assertFalse(optionsOff.getBoolean("pickupEnabled"));
            assertEquals(0, optionsOff.getJsonArray("stores").size());

            // Merchant A maintains store, hours, eligible products and staff while global switch is off.
            JsonObject storeA = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/stores", merchantA, storeBody("I1_STORE_A", "A店自提点", null))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantCreatePickupStore"), storeA);
            String storeAId = storeA.getString("id");
            assertEquals(merchantAId, storeA.getString("merchantId"));
            assertEquals(7, storeA.getJsonArray("businessHours").size());
            assertEquals("ACTIVE", storeA.getString("status"));

            JsonObject productsA = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId + "/products", merchantA,
                    new JsonObject().put("spuIds", new JsonArray().add(spuAId)))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantReplacePickupStoreProducts"), productsA);
            assertEquals(1, productsA.getJsonArray("productSpuIds").size());
            assertEquals(spuAId, productsA.getJsonArray("productSpuIds").getString(0));

            // Cross-merchant or unsupported SPU binding is rejected.
            HttpResponse<String> badProduct = send(env, "PUT",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId + "/products", merchantA,
                    new JsonObject().put("spuIds", new JsonArray().add(spuBId)));
            assertEquals(409, badProduct.statusCode(), badProduct.body());
            assertEquals("MALL_PICKUP_ITEM_NOT_SUPPORTED",
                    new JsonObject(badProduct.body()).getString("errorCode"));

            JsonObject staff1 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId + "/staff", merchantA,
                    new JsonObject().put("staffNo", "I1_STAFF_1").put("name", "核销员甲")
                            .put("mobile", "13900559011").put("roleCode", "VERIFIER"))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantCreatePickupStaff"), staff1);
            String staff1Id = staff1.getString("id");
            JsonObject staff1Updated = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/merchant/pickup/staff/" + staff1Id, merchantA,
                    new JsonObject().put("version", staff1.getInteger("version"))
                            .put("name", "核销员甲班长").put("mobile", "13900559011")
                            .put("roleCode", "MANAGER").put("status", "ACTIVE"))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantUpdatePickupStaff"), staff1Updated);
            assertEquals("MANAGER", staff1Updated.getString("roleCode"));
            JsonObject staff1Disabled = new JsonObject(assertStatus(200, send(env, "DELETE",
                    "/api/v1/mall/merchant/pickup/staff/" + staff1Id, merchantA)).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantDisablePickupStaff"), staff1Disabled);
            assertEquals("DISABLED", staff1Disabled.getString("status"));
            JsonObject staff2 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId + "/staff", merchantA,
                    new JsonObject().put("staffNo", "I1_STAFF_2").put("name", "核销员乙")
                            .put("mobile", "13900559012").put("roleCode", "VERIFIER"))).body());
            assertEquals("ACTIVE", staff2.getString("status"));

            // Merchant B cannot access or mutate merchant A store/staff.
            assertStatus(403, send(env, "GET",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId, merchantB));
            assertStatus(403, send(env, "PUT",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId, merchantB,
                    updateStoreBody("I1_STORE_A", "盗改门店", null, storeA.getInteger("version"))));
            assertStatus(403, send(env, "PUT",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId + "/products", merchantB,
                    new JsonObject().put("spuIds", new JsonArray().add(spuBId))));
            assertStatus(403, send(env, "PUT",
                    "/api/v1/mall/merchant/pickup/staff/" + staff2.getString("id"), merchantB,
                    new JsonObject().put("version", staff2.getInteger("version"))
                            .put("name", "盗改").put("mobile", "13900559099")
                            .put("roleCode", "VERIFIER").put("status", "ACTIVE")));

            // Platform admin maintains a store for merchant B (and sees admin staff management).
            JsonObject adminStoreB = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/pickup/stores", admin,
                    storeBody("I1_STORE_B", "B店自提点", merchantBId))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminCreatePickupStore"), adminStoreB);
            String storeBId = adminStoreB.getString("id");
            assertEquals(merchantBId, adminStoreB.getString("merchantId"));
            JsonObject adminStoreBProducts = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/admin/pickup/stores/" + storeBId + "/products", admin,
                    new JsonObject().put("spuIds", new JsonArray().add(spuBId)))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminReplacePickupStoreProducts"), adminStoreBProducts);
            JsonObject adminStaffB = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/pickup/stores/" + storeBId + "/staff", admin,
                    new JsonObject().put("staffNo", "I1_B_STAFF_1").put("name", "B店核销员")
                            .put("mobile", "13900559013").put("roleCode", "VERIFIER"))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminCreatePickupStaff"), adminStaffB);
            JsonObject adminStoreBDetail = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/pickup/stores/" + storeBId, admin)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminGetPickupStore"), adminStoreBDetail);
            assertEquals(1, adminStoreBDetail.getJsonArray("staff").size());
            assertEquals(spuBId, adminStoreBDetail.getJsonArray("productSpuIds").getString(0));
            JsonObject adminList = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/pickup/stores?merchantId=" + merchantAId + "&page=1&pageSize=20",
                    admin)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminListPickupStores"), adminList);
            assertEquals(1L, adminList.getLong("total"));

            // Pickup remains rejected while global switch is off (preview & submit).
            JsonObject pickupPreviewBody = new JsonObject().put("items", orderItems(skuA, 1))
                    .put("fromCart", false).put("fulfillmentType", "PICKUP").put("pickupStoreId", storeAId);
            HttpResponse<String> disabledPreview = send(env, "POST",
                    "/api/v1/mall/orders/preview", m1, pickupPreviewBody);
            assertEquals(409, disabledPreview.statusCode(), disabledPreview.body());
            assertEquals("MALL_PICKUP_DISABLED", new JsonObject(disabledPreview.body()).getString("errorCode"));
            HttpResponse<String> disabledPlace = send(env, "POST",
                    "/api/v1/mall/orders", m1, new JsonObject().put("idempotencyKey", "i1-disabled")
                            .put("items", orderItems(skuA, 1)).put("payChannel", "LEDGER_BALANCE")
                            .put("fulfillmentType", "PICKUP").put("pickupStoreId", storeAId));
            assertEquals(409, disabledPlace.statusCode(), disabledPlace.body());
            assertEquals("MALL_PICKUP_DISABLED", new JsonObject(disabledPlace.body()).getString("errorCode"));

            // Enable pickup with optimistic version check.
            JsonObject setting1 = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/admin/pickup/settings", admin,
                    new JsonObject().put("enabled", true).put("version", 1))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminUpdatePickupSetting"), setting1);
            assertTrue(setting1.getBoolean("enabled"));
            assertEquals(2L, setting1.getLong("version"));
            assertStatus(409, send(env, "PUT", "/api/v1/mall/admin/pickup/settings", admin,
                    new JsonObject().put("enabled", false).put("version", 1)));

            // Storefront options now list eligible active stores and include hours.
            JsonObject optionsA = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/pickup/options?spuIds=" + spuAId, null)).body());
            CONTRACT.validateResponse(OPS.get("mallGetPickupOptions"), optionsA);
            assertTrue(optionsA.getBoolean("pickupEnabled"));
            assertEquals(1, optionsA.getJsonArray("stores").size());
            JsonObject storeOptionA = optionsA.getJsonArray("stores").getJsonObject(0);
            assertEquals(storeAId, storeOptionA.getString("id"));
            assertEquals(7, storeOptionA.getJsonArray("businessHours").size());
            assertEquals("09:00", storeOptionA.getJsonArray("businessHours").getJsonObject(0).getString("openTime"));
            JsonObject optionsB = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/pickup/options?spuIds=" + spuBId, null)).body());
            assertEquals(1, optionsB.getJsonArray("stores").size());
            assertEquals(storeBId, optionsB.getJsonArray("stores").getJsonObject(0).getString("id"));
            JsonObject crossOptions = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/pickup/options?spuIds=" + spuAId + "," + spuBId, null)).body());
            assertEquals(0, crossOptions.getJsonArray("stores").size());

            // Preview/submit validation: supported single merchant succeeds; cross-store, wrong store and unbound SPU rejected.
            JsonObject previewA = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/orders/preview", m1, pickupPreviewBody)).body());
            CONTRACT.validateResponse(OPS.get("mallPreviewOrder"), previewA);
            assertEquals("PICKUP", previewA.getString("fulfillmentType"));
            assertEquals(0L, previewA.getLong("shippingAmountCents"));
            assertEquals(3_000L, previewA.getLong("payAmountCents"));
            assertEquals(storeAId, previewA.getJsonObject("pickupStore").getString("storeId"));
            assertEquals("A店自提点", previewA.getJsonObject("pickupStore").getString("name"));
            assertEquals(7, previewA.getJsonObject("pickupStore").getJsonArray("businessHours").size());

            HttpResponse<String> crossPreview = send(env, "POST", "/api/v1/mall/orders/preview", m1,
                    new JsonObject().put("items", orderItems(skuA, 1, skuB, 1))
                            .put("fromCart", false).put("fulfillmentType", "PICKUP")
                            .put("pickupStoreId", storeAId));
            assertEquals(409, crossPreview.statusCode(), crossPreview.body());
            assertEquals("MALL_PICKUP_CROSS_STORE_NOT_SUPPORTED",
                    new JsonObject(crossPreview.body()).getString("errorCode"));
            HttpResponse<String> crossSubmit = send(env, "POST", "/api/v1/mall/orders", m1,
                    new JsonObject().put("idempotencyKey", "i1-cross").put("items", orderItems(skuA, 1, skuB, 1))
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("fulfillmentType", "PICKUP").put("pickupStoreId", storeAId));
            assertEquals(409, crossSubmit.statusCode(), crossSubmit.body());
            assertEquals("MALL_PICKUP_CROSS_STORE_NOT_SUPPORTED",
                    new JsonObject(crossSubmit.body()).getString("errorCode"));

            HttpResponse<String> unsupportedProduct = send(env, "POST", "/api/v1/mall/orders/preview", m1,
                    new JsonObject().put("items", orderItems(skuA2, 1))
                            .put("fromCart", false).put("fulfillmentType", "PICKUP")
                            .put("pickupStoreId", storeAId));
            assertEquals(409, unsupportedProduct.statusCode(), unsupportedProduct.body());
            assertEquals("MALL_PICKUP_ITEM_NOT_SUPPORTED",
                    new JsonObject(unsupportedProduct.body()).getString("errorCode"));
            HttpResponse<String> wrongStore = send(env, "POST", "/api/v1/mall/orders/preview", m1,
                    new JsonObject().put("items", orderItems(skuA, 1))
                            .put("fromCart", false).put("fulfillmentType", "PICKUP")
                            .put("pickupStoreId", storeBId));
            assertEquals(409, wrongStore.statusCode(), wrongStore.body());
            assertEquals("MALL_PICKUP_STORE_UNAVAILABLE",
                    new JsonObject(wrongStore.body()).getString("errorCode"));

            // Submit valid pickup order: zero shipping, store snapshot stored, unpaid then cancel path.
            JsonObject placedPickup = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/orders", m1, new JsonObject().put("idempotencyKey", "i1-pickup-1")
                            .put("items", orderItems(skuA, 1)).put("payChannel", "LEDGER_BALANCE")
                            .put("fulfillmentType", "PICKUP").put("pickupStoreId", storeAId))).body());
            CONTRACT.validateResponse(OPS.get("mallPlaceOrder"), placedPickup);
            String pickupPayNo = placedPickup.getJsonObject("payOrder").getString("payOrderNo");
            assertEquals(0L, placedPickup.getJsonObject("payOrder").getLong("shippingAmountCents"));
            assertEquals(3_000L, placedPickup.getJsonObject("payOrder").getLong("payAmountCents"));
            JsonObject pickupOrder = placedPickup.getJsonArray("orders").getJsonObject(0).getJsonObject("order");
            String pickupOrderNo = pickupOrder.getString("orderNo");
            assertEquals("PICKUP", pickupOrder.getString("fulfillmentType"));
            assertEquals("PENDING_PAYMENT", pickupOrder.getString("status"));
            JsonObject pickupSnapshot = pickupOrder.getJsonObject("pickupStore");
            assertEquals(storeAId, pickupSnapshot.getString("storeId"));
            assertEquals("I1_STORE_A", pickupSnapshot.getString("storeNo"));
            assertEquals("A店自提点", pickupSnapshot.getString("name"));
            assertEquals("A店店长", pickupSnapshot.getString("contactName"));
            assertEquals("13900559010", pickupSnapshot.getString("contactMobile"));
            assertEquals(7, pickupSnapshot.getJsonArray("businessHours").size());

            // Unpaid pickup order cancel closes order and releases placeholder normally.
            JsonObject placedCancel = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/orders", m2, new JsonObject().put("idempotencyKey", "i1-pickup-cancel")
                            .put("items", orderItems(skuA, 1)).put("payChannel", "LEDGER_BALANCE")
                            .put("fulfillmentType", "PICKUP").put("pickupStoreId", storeAId))).body());
            String cancelPayNo = placedCancel.getJsonObject("payOrder").getString("payOrderNo");
            String cancelOrderNo = placedCancel.getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + cancelPayNo + "/cancel", m2, null));
            JsonObject cancelledOrder = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/orders/" + cancelOrderNo, m2)).body());
            CONTRACT.validateResponse(OPS.get("mallGetMyOrder"), cancelledOrder);
            assertEquals("CLOSED", cancelledOrder.getJsonObject("order").getString("status"));
            assertEquals("CLOSED", new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/pay-orders/" + cancelPayNo, m2)).body())
                    .getJsonObject("payOrder").getString("status"));

            // Pay valid pickup order -> PICKUP_PENDING_VERIFY (not PAID/COMPLETED), no shipment, no WeChat upload outbox.
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/pay-orders/" + pickupPayNo + "/pay-balance", m1, null));
            JsonObject paidPickup = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/orders/" + pickupOrderNo, m1)).body());
            CONTRACT.validateResponse(OPS.get("mallGetMyOrder"), paidPickup);
            assertEquals("PICKUP_PENDING_VERIFY", paidPickup.getJsonObject("order").getString("status"));
            assertNotNull(paidPickup.getJsonObject("order").getString("paidAt"));
            assertEquals(0L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_shipment WHERE tenant_id = 'default' AND order_no = '"
                            + pickupOrderNo + "'"));
            assertEquals(0L, countRows(env, """
                    SELECT COUNT(*) AS c FROM sys_outbox_event
                    WHERE topic = 'mall.wechat.shipping.upload' AND payload LIKE ?
                    """, "%" + pickupOrderNo + "%"));
            // Shipping a pickup order is explicitly rejected (prevents courier/WeChat upload branch).
            HttpResponse<String> pickupShip = send(env, "POST",
                    "/api/v1/mall/merchant/orders/" + pickupOrderNo + "/shipments", merchantA,
                    new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰")
                            .put("trackingNo", "I1-SHIP-1")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", paidPickup.getJsonArray("items").getJsonObject(0)
                                            .getString("id")).put("quantity", 1))));
            assertEquals(409, pickupShip.statusCode(), pickupShip.body());
            assertEquals("MALL_PICKUP_ORDER_NOT_SHIPPABLE",
                    new JsonObject(pickupShip.body()).getString("errorCode"));
            // Buyer cannot complete a pickup order before store verification.
            HttpResponse<String> pickupComplete = send(env, "POST",
                    "/api/v1/mall/orders/" + pickupOrderNo + "/complete", m1, null);
            assertEquals(409, pickupComplete.statusCode(), pickupComplete.body());
            assertEquals("MALL_ORDER_STATE_CONFLICT",
                    new JsonObject(pickupComplete.body()).getString("errorCode"));

            // Disable store -> preview/submit/options reject it.
            JsonObject disabledStore = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/merchant/pickup/stores/" + storeAId, merchantA,
                    updateStoreBody("I1_STORE_A", "A店自提点（暂停）", "DISABLED",
                            storeA.getInteger("version")))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantUpdatePickupStore"), disabledStore);
            assertEquals("DISABLED", disabledStore.getString("status"));
            JsonObject optionsDisabled = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/pickup/options?spuIds=" + spuAId, null)).body());
            assertEquals(0, optionsDisabled.getJsonArray("stores").size());
            HttpResponse<String> previewDisabledStore = send(env, "POST",
                    "/api/v1/mall/orders/preview", m1, pickupPreviewBody);
            assertEquals(409, previewDisabledStore.statusCode(), previewDisabledStore.body());
            assertEquals("MALL_PICKUP_STORE_UNAVAILABLE",
                    new JsonObject(previewDisabledStore.body()).getString("errorCode"));
            HttpResponse<String> submitDisabledStore = send(env, "POST",
                    "/api/v1/mall/orders", m1, new JsonObject().put("idempotencyKey", "i1-store-disabled")
                            .put("items", orderItems(skuA, 1)).put("payChannel", "LEDGER_BALANCE")
                            .put("fulfillmentType", "PICKUP").put("pickupStoreId", storeAId));
            assertEquals(409, submitDisabledStore.statusCode(), submitDisabledStore.body());
            assertEquals("MALL_PICKUP_STORE_UNAVAILABLE",
                    new JsonObject(submitDisabledStore.body()).getString("errorCode"));
            // Existing paid pickup order stays pending verification (not silently cancelled/completed).
            JsonObject stillPaidPickup = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/orders/" + pickupOrderNo, m1)).body());
            assertEquals("PICKUP_PENDING_VERIFY", stillPaidPickup.getJsonObject("order").getString("status"));

            // Re-enable store for nobody? not needed; delivery regression uses delivery + fee.
            JsonObject deliveryPreview = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/orders/preview", m1, deliveryPreviewBody(skuA))).body());
            CONTRACT.validateResponse(OPS.get("mallPreviewOrder"), deliveryPreview);
            assertEquals("DELIVERY", deliveryPreview.getString("fulfillmentType"));
            assertEquals(800L, deliveryPreview.getLong("shippingAmountCents"));
            assertEquals(3_800L, deliveryPreview.getLong("payAmountCents"));
            assertTrue(deliveryPreview.getJsonObject("pickupStore") == null
                    || !deliveryPreview.containsKey("pickupStore"));
            JsonObject deliveryPlace = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/orders", m1, new JsonObject().put("idempotencyKey", "i1-delivery-1")
                            .put("items", orderItems(skuA, 1)).put("payChannel", "LEDGER_BALANCE")
                            .put("receiverName", "快递买家").put("receiverMobile", "13900559000")
                            .put("receiverAddress", "杭州市西湖区文三路 1 号"))).body());
            CONTRACT.validateResponse(OPS.get("mallPlaceOrder"), deliveryPlace);
            String deliveryPayNo = deliveryPlace.getJsonObject("payOrder").getString("payOrderNo");
            assertEquals(800L, deliveryPlace.getJsonObject("payOrder").getLong("shippingAmountCents"));
            JsonObject deliveryOrderNode = deliveryPlace.getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order");
            String deliveryOrderNo = deliveryOrderNode.getString("orderNo");
            String deliveryItemId = deliveryPlace.getJsonArray("orders").getJsonObject(0)
                    .getJsonArray("items").getJsonObject(0).getString("id");
            assertEquals("DELIVERY", deliveryOrderNode.getString("fulfillmentType"));
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/pay-orders/" + deliveryPayNo + "/pay-balance", m1, null));
            JsonObject paidDelivery = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/orders/" + deliveryOrderNo, m1)).body());
            assertEquals("PAID", paidDelivery.getJsonObject("order").getString("status"));
            assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/orders/" + deliveryOrderNo + "/shipments", merchantA,
                    new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰")
                            .put("trackingNo", "I1-DELIVERY-1")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", deliveryItemId).put("quantity", 1)))));
            JsonObject completedDelivery = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/orders/" + deliveryOrderNo + "/complete", m1, null)).body());
            assertEquals("COMPLETED", completedDelivery.getJsonObject("order").getString("status"));
            assertEquals("DELIVERY", completedDelivery.getJsonObject("order").getString("fulfillmentType"));

            ReconcileReport ledgerReport = await(new LedgerFacade(env.setup)
                    .reconciliation().reconcile("mall-default"));
            assertTrue(ledgerReport.balanced(), "Expected balanced ledger: " + ledgerReport);
        }
    }

    private static JsonArray orderItems(String skuId, int qty) {
        return new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", qty));
    }

    private static JsonArray orderItems(String skuId1, int qty1, String skuId2, int qty2) {
        return new JsonArray()
                .add(new JsonObject().put("skuId", skuId1).put("quantity", qty1))
                .add(new JsonObject().put("skuId", skuId2).put("quantity", qty2));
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
                .put("contactName", "A店店长").put("contactMobile", "13900559010")
                .put("provinceName", "浙江省").put("cityName", "杭州市").put("districtName", "西湖区")
                .put("detailAddress", "文三路 99 号").put("regionCode", "330106")
                .put("businessHours", fullWeekHours()).put("status", "ACTIVE");
        if (merchantId != null) {
            body.put("merchantId", merchantId);
        }
        return body;
    }

    private static JsonObject updateStoreBody(String storeNo, String name, String status, long version) {
        var body = new JsonObject()
                .put("version", version).put("name", name)
                .put("contactName", "A店店长").put("contactMobile", "13900559010")
                .put("provinceName", "浙江省").put("cityName", "杭州市").put("districtName", "西湖区")
                .put("detailAddress", "文三路 99 号").put("regionCode", "330106")
                .put("businessHours", fullWeekHours());
        if (status != null) body.put("status", status);
        return body;
    }

    private static JsonObject deliveryPreviewBody(String skuId) {
        return new JsonObject().put("items", orderItems(skuId, 1)).put("fromCart", false)
                .put("receiverRegionCode", "DEFAULT").put("fulfillmentType", "DELIVERY");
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
                        .put("title", "I1商品-" + spuCode).put("itemType", "PHYSICAL")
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
                        .put("idempotencyKey", "i1-app-" + UUID.randomUUID())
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
                ledgerCode, "fund-i1-" + memberIdStr + "-" + UUID.randomUUID(), TxType.GRANT,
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
