package io.ledgermall.itests;

import io.adminplatform.api.OutboxEvent;
import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.core.internal.DefaultInAppNotificationChannelSender;
import io.ledgermall.core.internal.DefaultShipmentService;
import io.ledgermall.extension.MallExtension;
import io.ledgermall.extension.MallNotificationOutboxHandler;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Tuple;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 integration tests for Phase C1 Notification Center:
 * 1) Order paid, shipment, after-sale decision/refund, merchant onboarding approval, withdrawal paid/failed,
 *    and ledger reconcile alert all deliver via sys_outbox_event + MallNotificationOutboxHandler.
 * 2) Outbox redelivery/retry is strictly idempotent (no duplicate rows in mall_notification_message).
 * 3) Strict realm + recipientId isolation across mall (buyer1 vs buyer2), merchant, and admin.
 * 4) Unread count, unreadOnly/eventType filters, markRead (idempotent), and markAllRead contract compliance.
 */
final class MallNotificationRealDbTest {

    private static final String PAYMENT_SECRET = "it-mall-c1-payment-hmac-secret-32b";
    private static final String CRYPTO_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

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
    void outboxNotificationDeliveryIdempotencyAndThreeRealmIsolation(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        try (var env = new TestEnvironment(tempDir.resolve("c1-notif"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2b2c", b2b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            String redisPrefix = "it_c1_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + ":";
            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("OUTBOX_POLL_INTERVAL_MS", "100");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET);
            settings.put("APP_MODULE_MALL_JWT_SECRET", "it-mall-c1-member-jwt-secret-32b");
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");
            settings.put("APP_MODULE_MALL_MERCHANT_JWT_SECRET", "it-mall-c1-merchant-jwt-secret-32");
            settings.put("APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", CRYPTO_KEY);
            settings.put("REDIS_KEY_PREFIX", redisPrefix);

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallExtension(), new MallB2b2cExtension())));

            String adminToken = loginAdmin(env);
            String buyer1Token = registerAndLoginMember(env, "13900139901", "C1买家A");
            String buyer2Token = registerAndLoginMember(env, "13900139902", "C1买家B");

            // 1. Onboard and approve merchant -> triggers mall.merchant.approved
            MerchantSession merchant = onboardAndLoginMerchant(env, adminToken, "C1M001", "c1owner1");

            // 2. Merchant creates category/SPU/SKU, buyer1 places order, pays, merchant ships, buyer1 after-sale
            long categoryId = createCategory(env, adminToken, "C1数码");
            long skuId = createPublishedProductAndSku(env, merchant.token, adminToken, categoryId, 2000L, 10);

            String payOrderNo = placeOrder(env, buyer1Token, skuId, 1);
            payOrderViaMockWebhook(env, payOrderNo, 2000L);

            JsonObject buyerOrders = getJson(env, "/api/v1/mall/orders?page=1&pageSize=10", buyer1Token);
            String orderNo = buyerOrders.getJsonArray("items").getJsonObject(0).getString("orderNo");
            JsonObject orderDetail = getJson(env, "/api/v1/mall/orders/" + orderNo, buyer1Token);
            String orderItemId = orderDetail.getJsonArray("items").getJsonObject(0).getString("id");

            // Ship order -> triggers mall.order.shipped
            shipOrder(env, merchant.token, orderNo, orderItemId, 1);

            // Apply after-sale (refund-only) & merchant approve -> triggers mall.after_sale.decided & refunded
            String afterSaleNo = applyRefundOnlyAfterSale(env, buyer1Token, orderNo, orderItemId, 1);
            approveAfterSale(env, merchant.token, afterSaleNo);

            // 3. Publish withdrawal paid/failed and reconcile alert outbox events to cover remaining channels
            insertOutboxEvent(env, MallNotificationOutboxHandler.TOPIC_WITHDRAWAL_PAID,
                    "WITHDRAWAL_PAID:WD_C1_1",
                    new JsonObject()
                            .put("tenantId", "default")
                            .put("withdrawalNo", "WD_C1_1")
                            .put("merchantId", merchant.merchantId)
                            .put("amountCents", 1500L)
                            .put("gatewayPayoutNo", "GW_WD_1")
                            .put("payoutLedgerTxId", 1L));
            insertOutboxEvent(env, MallNotificationOutboxHandler.TOPIC_WITHDRAWAL_FAILED,
                    "WITHDRAWAL_PAYOUT_FAILED:WD_C1_2:1",
                    new JsonObject()
                            .put("tenantId", "default")
                            .put("withdrawalNo", "WD_C1_2")
                            .put("merchantId", merchant.merchantId)
                            .put("amountCents", 800L)
                            .put("status", "PAYOUT_FAILED")
                            .put("reason", "Bank account mismatch"));
            insertOutboxEvent(env, MallNotificationOutboxHandler.TOPIC_OPS_RECONCILE_ALERT,
                    "RECONCILE_ALERT:REC_C1_1",
                    new JsonObject()
                            .put("tenantId", "default")
                            .put("runNo", "REC_C1_1")
                            .put("ledgerCode", "mall-default")
                            .put("discrepancyCount", 2L)
                            .put("triggerType", "SCHEDULED"));

            // Wait for OutboxDispatcher to deliver all notifications
            waitUntil(() -> {
                long buyerUnread = getJson(env, "/api/v1/mall/notifications/unread-count", buyer1Token)
                        .getLong("unreadCount");
                long merchantUnread = getJson(env, "/api/v1/mall/merchant/notifications/unread-count", merchant.token)
                        .getLong("unreadCount");
                long adminUnread = getJson(env, "/api/v1/mall/admin/notifications/unread-count", adminToken)
                        .getLong("unreadCount");
                return buyerUnread >= 4L && merchantUnread >= 5L && adminUnread >= 1L;
            }, Duration.ofSeconds(10));

            // 4. Validate buyer1 inbox + contract schemas
            JsonObject buyerUnreadObj = getJson(env, "/api/v1/mall/notifications/unread-count", buyer1Token);
            CONTRACT_B.validateResponse(OPS_B.get("mallGetNotificationUnreadCount"), buyerUnreadObj);
            assertTrue(buyerUnreadObj.getLong("unreadCount") >= 4L);

            JsonObject buyerPage = getJson(env, "/api/v1/mall/notifications?page=1&pageSize=20&unreadOnly=true",
                    buyer1Token);
            CONTRACT_B.validateResponse(OPS_B.get("mallListNotifications"), buyerPage);
            List<String> buyerTypes = extractEventTypes(buyerPage);
            assertTrue(buyerTypes.contains("ORDER_PAID"));
            assertTrue(buyerTypes.contains("ORDER_SHIPPED"));
            assertTrue(buyerTypes.contains("AFTER_SALE_DECIDED"));
            assertTrue(buyerTypes.contains("AFTER_SALE_REFUNDED"));

            // Filter by eventType=ORDER_SHIPPED
            JsonObject shippedOnly = getJson(env,
                    "/api/v1/mall/notifications?page=1&pageSize=10&eventType=ORDER_SHIPPED", buyer1Token);
            assertEquals(1L, shippedOnly.getLong("total"));
            String buyer1NotifId = shippedOnly.getJsonArray("items").getJsonObject(0).getString("id");

            // 5. Validate merchant inbox + contract schemas
            JsonObject merchantPage = getJson(env, "/api/v1/mall/merchant/notifications?page=1&pageSize=20",
                    merchant.token);
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantListNotifications"), merchantPage);
            List<String> merchantTypes = extractEventTypes(merchantPage);
            assertTrue(merchantTypes.contains("MERCHANT_ONBOARDING_APPROVED"));
            assertTrue(merchantTypes.contains("ORDER_PAID"));
            assertTrue(merchantTypes.contains("AFTER_SALE_REFUNDED"));
            assertTrue(merchantTypes.contains("WITHDRAWAL_PAID"));
            assertTrue(merchantTypes.contains("WITHDRAWAL_FAILED"));
            String merchantNotifId = merchantPage.getJsonArray("items").getJsonObject(0).getString("id");

            // 6. Validate admin inbox + contract schemas
            JsonObject adminPage = getJson(env, "/api/v1/mall/admin/notifications?page=1&pageSize=20", adminToken);
            CONTRACT_B.validateResponse(OPS_B.get("mallAdminListNotifications"), adminPage);
            assertTrue(extractEventTypes(adminPage).contains("LEDGER_RECONCILE_ALERT"));
            String adminNotifId = adminPage.getJsonArray("items").getJsonObject(0).getString("id");

            // 7. Outbox retry idempotency: redelivering the same event must NOT create duplicate rows
            long countBeforeRetry = countShippedMessages(env, orderNo);
            assertEquals(1L, countBeforeRetry);
            var handler = new MallNotificationOutboxHandler(
                    env.setup, List.of(new DefaultInAppNotificationChannelSender(env.setup)));
            await(handler.handle(new OutboxEvent(
                    9999L,
                    DefaultShipmentService.TOPIC_ORDER_SHIPPED,
                    "ORDER_SHIPPED:RETRY",
                    new JsonObject()
                            .put("tenantId", "default")
                            .put("orderNo", orderNo)
                            .put("shipmentNo", shippedOnly.getJsonArray("items").getJsonObject(0)
                                    .getJsonObject("payload").getString("shipmentNo"))
                            .put("orderStatus", "SHIPPED"),
                    1, 8, Instant.now(), null, Instant.now())));
            assertEquals(1L, countShippedMessages(env, orderNo));

            // 8. Cross-Realm & Cross-User isolation
            // Buyer 2 has 0 unread and cannot mark-read Buyer 1's notification
            assertEquals(0L, getJson(env, "/api/v1/mall/notifications/unread-count", buyer2Token)
                    .getLong("unreadCount"));
            assertEquals(404, send(env, "POST",
                    "/api/v1/mall/notifications/" + buyer1NotifId + "/read", buyer2Token, new JsonObject())
                    .statusCode());
            // Merchant cannot mark-read Buyer 1's or Admin's notification
            assertEquals(404, send(env, "POST",
                    "/api/v1/mall/merchant/notifications/" + buyer1NotifId + "/read", merchant.token, new JsonObject())
                    .statusCode());
            assertEquals(404, send(env, "POST",
                    "/api/v1/mall/merchant/notifications/" + adminNotifId + "/read", merchant.token, new JsonObject())
                    .statusCode());
            // Admin cannot mark-read Buyer 1's or Merchant's notification
            assertEquals(404, send(env, "POST",
                    "/api/v1/mall/admin/notifications/" + buyer1NotifId + "/read", adminToken, new JsonObject())
                    .statusCode());
            assertEquals(404, send(env, "POST",
                    "/api/v1/mall/admin/notifications/" + merchantNotifId + "/read", adminToken, new JsonObject())
                    .statusCode());
            // Cross-realm endpoint access rejected
            assertEquals(401, send(env, "GET", "/api/v1/mall/merchant/notifications", buyer1Token, null).statusCode());
            int buyerToAdmin = send(env, "GET", "/api/v1/mall/admin/notifications", buyer1Token, null).statusCode();
            assertTrue(buyerToAdmin == 401 || buyerToAdmin == 403);
            assertEquals(401, send(env, "GET", "/api/v1/mall/notifications", merchant.token, null).statusCode());

            // 9. Mark single read (idempotent) & mark all read across all 3 portals
            HttpResponse<String> buyerMarkReadRes = send(env, "POST",
                    "/api/v1/mall/notifications/" + buyer1NotifId + "/read", buyer1Token, new JsonObject());
            assertEquals(200, buyerMarkReadRes.statusCode());
            JsonObject buyerMarked = new JsonObject(buyerMarkReadRes.body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMarkNotificationRead"), buyerMarked);
            assertTrue(buyerMarked.getBoolean("read"));
            assertNotNull(buyerMarked.getString("readAt"));

            // Idempotent second call
            assertEquals(200, send(env, "POST",
                    "/api/v1/mall/notifications/" + buyer1NotifId + "/read", buyer1Token, new JsonObject())
                    .statusCode());

            // Mark all read on buyer, merchant, admin
            JsonObject buyerReadAll = postJson(env, "/api/v1/mall/notifications/read-all", buyer1Token,
                    new JsonObject());
            CONTRACT_B.validateResponse(OPS_B.get("mallMarkAllNotificationsRead"), buyerReadAll);
            assertTrue(buyerReadAll.getLong("updatedCount") >= 3L);
            assertEquals(0L, getJson(env, "/api/v1/mall/notifications/unread-count", buyer1Token)
                    .getLong("unreadCount"));

            JsonObject merchantReadAll = postJson(env, "/api/v1/mall/merchant/notifications/read-all",
                    merchant.token, new JsonObject());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantMarkAllNotificationsRead"), merchantReadAll);
            assertTrue(merchantReadAll.getLong("updatedCount") >= 5L);
            assertEquals(0L, getJson(env, "/api/v1/mall/merchant/notifications/unread-count", merchant.token)
                    .getLong("unreadCount"));

            JsonObject adminReadAll = postJson(env, "/api/v1/mall/admin/notifications/read-all",
                    adminToken, new JsonObject());
            CONTRACT_B.validateResponse(OPS_B.get("mallAdminMarkAllNotificationsRead"), adminReadAll);
            assertTrue(adminReadAll.getLong("updatedCount") >= 1L);
            assertEquals(0L, getJson(env, "/api/v1/mall/admin/notifications/unread-count", adminToken)
                    .getLong("unreadCount"));
        }
    }

    private long countShippedMessages(TestEnvironment env, String orderNo) throws Exception {
        return await(env.setup.preparedQuery(
                        "SELECT COUNT(*) AS cnt FROM mall_notification_message "
                                + "WHERE event_type = 'ORDER_SHIPPED' AND biz_no = ?")
                .execute(Tuple.of(orderNo)))
                .iterator().next().getLong("cnt");
    }

    private static List<String> extractEventTypes(JsonObject page) {
        JsonArray items = page.getJsonArray("items");
        return items.stream()
                .map(o -> ((JsonObject) o).getString("eventType"))
                .toList();
    }

    private void insertOutboxEvent(TestEnvironment env, String topic, String bizKey, JsonObject payload)
            throws Exception {
        await(env.setup.preparedQuery("""
                        INSERT INTO sys_outbox_event
                            (topic, biz_key, payload, status, retry_count, max_retries, available_at, created_at, updated_at)
                        VALUES (?, ?, ?, 'PENDING', 0, 8, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                        """)
                .execute(Tuple.of(topic, bizKey, payload.encode())));
    }

    @FunctionalInterface
    private interface ThrowingBooleanSupplier {
        boolean getAsBoolean() throws Exception;
    }

    private static void waitUntil(ThrowingBooleanSupplier condition, Duration timeout)
            throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100L);
        }
        fail("Timed out waiting for condition after " + timeout);
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        JsonObject res = postJson(env, "/api/v1/auth/login", null, new JsonObject()
                .put("username", "admin")
                .put("password", env.seedPassword));
        return res.getString("accessToken");
    }

    private String registerAndLoginMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        postJson(env, "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile)
                .put("password", "Member@123456")
                .put("nickname", nickname));
        JsonObject login = postJson(env, "/api/v1/mall/auth/login", null, new JsonObject()
                .put("mobile", mobile)
                .put("password", "Member@123456"));
        return login.getString("accessToken");
    }

    private MerchantSession onboardAndLoginMerchant(
            TestEnvironment env, String adminToken, String code, String ownerUsername) throws Exception {
        JsonObject app = postJson(env, "/api/v1/mall/b2b2c/onboarding/applications", null, new JsonObject()
                .put("idempotencyKey", "APP-" + code)
                .put("merchantCode", code)
                .put("merchantName", "通知测试店铺" + code)
                .put("businessLicenseNo", "LIC-" + code)
                .put("contactName", "张三")
                .put("contactMobile", "13800138001")
                .put("settlementBankName", "招商银行")
                .put("settlementBankAccountHolder", "通知测试有限公司")
                .put("settlementBankAccountNo", "6225880100001234")
                .put("ownerUsername", ownerUsername)
                .put("ownerPassword", "Merchant@123456"));
        String appNo = app.getJsonObject("application").getString("applicationNo");

        JsonObject reviewed = postJson(env,
                "/api/v1/mall/admin/merchants/applications/" + appNo + "/review", adminToken,
                new JsonObject().put("decision", "APPROVE").put("reviewRemark", "Approved for C1"));
        long merchantId = Long.parseLong(reviewed.getString("approvedMerchantId"));

        JsonObject login = postJson(env, "/api/v1/mall/merchant/auth/login", null, new JsonObject()
                .put("username", ownerUsername)
                .put("password", "Merchant@123456"));
        return new MerchantSession(merchantId, login.getString("accessToken"));
    }

    private long createCategory(TestEnvironment env, String adminToken, String name) throws Exception {
        JsonObject cat = postJson(env, "/api/v1/mall/admin/categories", adminToken, new JsonObject()
                .put("categoryCode", "CAT-C1-" + UUID.randomUUID().toString().substring(0, 6))
                .put("name", name)
                .put("sortOrder", 1));
        return Long.parseLong(cat.getString("id"));
    }

    private long createPublishedProductAndSku(
            TestEnvironment env, String merchantToken, String adminToken,
            long categoryId, long priceCents, int stock) throws Exception {
        String spuCode = "SPU-C1-" + UUID.randomUUID().toString().substring(0, 6);
        JsonObject spu = postJson(env, "/api/v1/mall/merchant/spus", merchantToken, new JsonObject()
                .put("spuCode", spuCode)
                .put("categoryId", Long.toString(categoryId))
                .put("title", "C1通知测试商品")
                .put("itemType", "PHYSICAL")
                .put("skus", new JsonArray().add(new JsonObject()
                        .put("skuCode", spuCode + "-SKU")
                        .put("skuName", "标准")
                        .put("spec", new JsonObject().put("color", "黑"))
                        .put("salePriceCents", priceCents)
                        .put("initialStock", (long) stock))));
        String spuId = spu.getJsonObject("spu").getString("id");
        long skuId = Long.parseLong(spu.getJsonArray("skus").getJsonObject(0).getString("id"));

        postJson(env, "/api/v1/mall/merchant/spus/" + spuId + "/publish", merchantToken, new JsonObject());
        postJson(env, "/api/v1/mall/admin/spus/" + spuId + "/audit", adminToken,
                new JsonObject().put("decision", "APPROVED").put("autoOnSale", true));
        return skuId;
    }

    private String placeOrder(TestEnvironment env, String buyerToken, long skuId, int quantity) throws Exception {
        JsonObject order = postJson(env, "/api/v1/mall/orders", buyerToken, new JsonObject()
                .put("idempotencyKey", "CO-" + UUID.randomUUID().toString().substring(0, 8))
                .put("payChannel", "MOCK_GATEWAY")
                .put("receiverName", "买家A")
                .put("receiverMobile", "13900139901")
                .put("receiverAddress", "北京市朝阳区1号")
                .put("items", new JsonArray().add(new JsonObject()
                        .put("skuId", Long.toString(skuId))
                        .put("quantity", quantity))));
        return order.getJsonObject("payOrder").getString("payOrderNo");
    }

    private void payOrderViaMockWebhook(TestEnvironment env, String payOrderNo, long amountCents) throws Exception {
        String gwTradeNo = "GW-" + payOrderNo;
        String rawBody = new JsonObject()
                .put("payOrderNo", payOrderNo)
                .put("gatewayTradeNo", gwTradeNo)
                .put("paidAmountCents", amountCents)
                .put("currency", "CNY")
                .put("status", "SUCCEEDED")
                .put("paidAt", Instant.now().toString())
                .encode();
        String sig = hmacSha256(PAYMENT_SECRET, rawBody);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + env.port + "/api/v1/mall/payments/callback/MOCK_GATEWAY"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("X-Mall-Signature", sig)
                .POST(HttpRequest.BodyPublishers.ofString(rawBody))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertTrue(res.statusCode() >= 200 && res.statusCode() < 300,
                "Mock payment callback failed (" + res.statusCode() + "): " + res.body());
    }

    private void shipOrder(TestEnvironment env, String merchantToken, String orderNo, String orderItemId, int qty)
            throws Exception {
        postJson(env, "/api/v1/mall/merchant/orders/" + orderNo + "/shipments", merchantToken, new JsonObject()
                .put("carrierCode", "SF")
                .put("carrierName", "顺丰")
                .put("trackingNo", "SF" + System.currentTimeMillis())
                .put("items", new JsonArray().add(new JsonObject()
                        .put("orderItemId", orderItemId)
                        .put("quantity", qty))));
    }

    private String applyRefundOnlyAfterSale(
            TestEnvironment env, String buyerToken, String orderNo, String orderItemId, int qty) throws Exception {
        JsonObject detail = postJson(env, "/api/v1/mall/after-sales", buyerToken, new JsonObject()
                .put("idempotencyKey", "AS-" + UUID.randomUUID().toString().substring(0, 8))
                .put("orderNo", orderNo)
                .put("afterSaleType", "REFUND_ONLY")
                .put("reasonCode", "BUYER_CHANGE")
                .put("description", "不需要了")
                .put("refundShippingCents", 0)
                .put("items", new JsonArray().add(new JsonObject()
                        .put("orderItemId", orderItemId)
                        .put("quantity", qty))));
        return detail.getJsonObject("afterSale").getString("afterSaleNo");
    }

    private void approveAfterSale(TestEnvironment env, String merchantToken, String afterSaleNo) throws Exception {
        postJson(env, "/api/v1/mall/merchant/after-sales/" + afterSaleNo + "/review", merchantToken,
                new JsonObject().put("decision", "APPROVE").put("remark", "同意退款"));
    }

    private static String hmacSha256(String secret, String message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private JsonObject getJson(TestEnvironment env, String path, String token) throws Exception {
        HttpResponse<String> res = send(env, "GET", path, token, null);
        assertEquals(200, res.statusCode(), "GET " + path + " failed: " + res.body());
        return new JsonObject(res.body());
    }

    private JsonObject postJson(TestEnvironment env, String path, String token, JsonObject body) throws Exception {
        HttpResponse<String> res = send(env, "POST", path, token, body);
        assertTrue(res.statusCode() >= 200 && res.statusCode() < 300,
                "POST " + path + " failed (" + res.statusCode() + "): " + res.body());
        return new JsonObject(res.body());
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token, JsonObject body)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + env.port + path))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if ("POST".equals(method)) {
            builder.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body == null ? "{}" : body.encode()));
        } else {
            builder.GET();
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private record MerchantSession(long merchantId, String token) {}
}
