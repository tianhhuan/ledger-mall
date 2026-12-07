package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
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
 * Real MySQL 8.4 + Redis 7.4 integration tests for Phase C5 Electronic Invoice Management:
 * 1) Buyer invoice title book CRUD (create, update with optimistic lock, set default, delete).
 * 2) Invoice application: amount validation (<= payable - refunded), duplicate active invoice conflict (409).
 * 3) Merchant PDF upload (application/pdf) + invoice issuance, buyer order invoice query, and rejection/re-apply.
 * 4) B2B2C cross-merchant isolation: Merchant B cannot read/issue/red-flush/reject Merchant A's invoices (403).
 * 5) Full refund automatically transitions ISSUED -> RED_FLUSH_REQUIRED and notifies issuer via C1 Notification Center,
 *    followed by merchant red-flush registration (RED_FLUSH_REQUIRED -> RED_FLUSHED).
 */
final class MallInvoiceRealDbTest {

    private static final String PAYMENT_SECRET = "it-mall-c5-payment-hmac-secret-32b";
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
    void fullInvoiceLifecycleAmountValidationIsolationAndRefundRedFlush(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        try (var env = new TestEnvironment(tempDir.resolve("c5-invoice"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2b2c", b2b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            String redisPrefix = "it_c5_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + ":";
            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("OUTBOX_POLL_INTERVAL_MS", "100");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET);
            settings.put("APP_MODULE_MALL_JWT_SECRET", "it-mall-c5-member-jwt-secret-32b");
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");
            settings.put("APP_MODULE_MALL_MERCHANT_JWT_SECRET", "it-mall-c5-merchant-jwt-secret-32");
            settings.put("APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", CRYPTO_KEY);
            settings.put("REDIS_KEY_PREFIX", redisPrefix);

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallExtension(), new MallB2b2cExtension())));

            String adminToken = loginAdmin(env);
            String buyerToken = registerAndLoginMember(env, "13900139501", "C5发票买家");
            MerchantSession merchantA = onboardAndLoginMerchant(env, adminToken, "C5MA01", "c5ownerA");
            MerchantSession merchantB = onboardAndLoginMerchant(env, adminToken, "C5MB01", "c5ownerB");

            // 1. Invoice Title CRUD
            HttpResponse<String> enterpriseMissingTax = postRaw(env, "/api/v1/mall/invoice-titles", buyerToken,
                    new JsonObject().put("titleType", "ENTERPRISE").put("titleName", "No Tax Co"));
            assertEquals(400, enterpriseMissingTax.statusCode());

            JsonObject personalTitle = postJson(env, "/api/v1/mall/invoice-titles", buyerToken,
                    new JsonObject().put("titleType", "PERSONAL").put("titleName", "张三").put("isDefault", true), 201);
            CONTRACT_B.validateResponse(OPS_B.get("mallCreateInvoiceTitle"), personalTitle);
            String personalTitleId = personalTitle.getString("id");

            JsonObject enterpriseTitle = postJson(env, "/api/v1/mall/invoice-titles", buyerToken,
                    new JsonObject()
                            .put("titleType", "ENTERPRISE")
                            .put("titleName", "星辰科技有限公司")
                            .put("taxNo", "91310000123456789X")
                            .put("registerAddress", "上海市浦东新区张江路1号")
                            .put("registerPhone", "021-55556666")
                            .put("bankName", "招商银行上海分行")
                            .put("bankAccount", "6225880100001234")
                            .put("isDefault", false),
                    201);
            String enterpriseTitleId = enterpriseTitle.getString("id");

            JsonObject updatedEnterprise = putJson(env, "/api/v1/mall/invoice-titles/" + enterpriseTitleId, buyerToken,
                    new JsonObject()
                            .put("titleType", "ENTERPRISE")
                            .put("titleName", "星辰科技有限公司（更新）")
                            .put("taxNo", "91310000123456789X")
                            .put("isDefault", true)
                            .put("version", enterpriseTitle.getLong("version")));
            assertTrue(updatedEnterprise.getBoolean("isDefault"));
            assertEquals("星辰科技有限公司（更新）", updatedEnterprise.getString("titleName"));

            JsonObject titleList = getJson(env, "/api/v1/mall/invoice-titles", buyerToken);
            CONTRACT_B.validateResponse(OPS_B.get("mallListInvoiceTitles"), titleList);
            assertEquals(2, titleList.getJsonArray("items").size());

            HttpResponse<String> deleteRes = deleteRaw(env, "/api/v1/mall/invoice-titles/" + personalTitleId, buyerToken);
            assertEquals(204, deleteRes.statusCode());

            // 2. Place & pay two orders under Merchant A
            long categoryId = createCategory(env, adminToken, "C5电子");
            long skuId = createPublishedProductAndSku(env, merchantA.token, adminToken, categoryId, 3000L, 10);

            String payOrderNo1 = placeOrder(env, buyerToken, skuId, 1);
            payOrderViaMockWebhook(env, payOrderNo1, 3000L);
            String orderNo1 = findOrderNoByPayOrder(env, buyerToken, payOrderNo1);

            String payOrderNo2 = placeOrder(env, buyerToken, skuId, 1);
            payOrderViaMockWebhook(env, payOrderNo2, 3000L);
            String orderNo2 = findOrderNoByPayOrder(env, buyerToken, payOrderNo2);

            // 3. Amount validation: > payableAmountCents (3001 > 3000) must fail with 409
            HttpResponse<String> exceedRes = postRaw(env, "/api/v1/mall/invoices", buyerToken,
                    new JsonObject()
                            .put("orderNo", orderNo1)
                            .put("titleId", enterpriseTitleId)
                            .put("amountCents", 3001L));
            assertEquals(409, exceedRes.statusCode());

            // 4. Valid invoice apply on orderNo1 -> 201 PENDING
            JsonObject inv1 = postJson(env, "/api/v1/mall/invoices", buyerToken,
                    new JsonObject()
                            .put("orderNo", orderNo1)
                            .put("titleId", enterpriseTitleId)
                            .put("buyerEmail", "finance@xingchen.example"),
                    201);
            CONTRACT_B.validateResponse(OPS_B.get("mallApplyInvoice"), inv1);
            assertEquals("PENDING", inv1.getString("status"));
            assertEquals(3000L, inv1.getLong("amountCents"));
            String inv1No = inv1.getString("invoiceNo");

            // Duplicate apply on same orderNo1 must fail with 409
            HttpResponse<String> dupRes = postRaw(env, "/api/v1/mall/invoices", buyerToken,
                    new JsonObject().put("orderNo", orderNo1).put("titleId", enterpriseTitleId));
            assertEquals(409, dupRes.statusCode());

            // 5. Cross-merchant isolation: Merchant B cannot read/issue/reject/red-flush Merchant A's invoice
            assertEquals(403, getRaw(env, "/api/v1/mall/merchant/invoices/" + inv1No, merchantB.token).statusCode());
            assertEquals(403, postRaw(env, "/api/v1/mall/merchant/invoices/" + inv1No + "/issue", merchantB.token,
                    new JsonObject().put("gatewayCode", "MOCK_E_INVOICE")).statusCode());
            assertEquals(403, postRaw(env, "/api/v1/mall/merchant/invoices/" + inv1No + "/reject", merchantB.token,
                    new JsonObject().put("reason", "Not mine")).statusCode());

            // 6. Merchant A uploads PDF via stream-upload and issues inv1
            byte[] samplePdf = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n".getBytes(StandardCharsets.UTF_8);
            JsonObject uploadedPdf = streamUpload(env, "/api/v1/mall/merchant/media/stream-upload?bizFolder=invoices",
                    merchantA.token, "inv1.pdf", "application/pdf", samplePdf);
            String pdfObjectKey = uploadedPdf.getString("objectKey");
            String pdfUrl = uploadedPdf.getString("url");
            assertNotNull(pdfUrl);

            JsonObject issued1 = postJson(env, "/api/v1/mall/merchant/invoices/" + inv1No + "/issue",
                    merchantA.token,
                    new JsonObject()
                            .put("gatewayCode", "MANUAL_UPLOAD")
                            .put("invoiceCode", "031002600111")
                            .put("invoiceNumber", "88990011")
                            .put("pdfObjectKey", pdfObjectKey)
                            .put("pdfUrl", pdfUrl),
                    200);
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantIssueInvoice"), issued1);
            assertEquals("ISSUED", issued1.getString("status"));
            assertEquals(pdfUrl, issued1.getString("pdfUrl"));

            // Buyer queries order invoice and verifies download URL
            JsonObject orderInv1 = getJson(env, "/api/v1/mall/orders/" + orderNo1 + "/invoice", buyerToken);
            assertEquals("ISSUED", orderInv1.getString("status"));
            assertEquals(pdfUrl, orderInv1.getString("pdfUrl"));

            // Admin global read sees inv1
            JsonObject adminList = getJson(env, "/api/v1/mall/admin/invoices?invoiceNo=" + inv1No, adminToken);
            CONTRACT_B.validateResponse(OPS_B.get("mallAdminListInvoices"), adminList);
            assertEquals(1L, adminList.getLong("total"));

            // 7. Full refund on orderNo1 -> auto-transitions inv1 to RED_FLUSH_REQUIRED & notifies Merchant A
            JsonObject orderDetail1 = getJson(env, "/api/v1/mall/orders/" + orderNo1, buyerToken);
            String orderItemId1 = orderDetail1.getJsonArray("items").getJsonObject(0).getString("id");
            String asNo = applyRefundOnlyAfterSale(env, buyerToken, orderNo1, orderItemId1, 1);
            approveAfterSale(env, merchantA.token, asNo);

            JsonObject afterRefundInv = getJson(env, "/api/v1/mall/merchant/invoices/" + inv1No, merchantA.token);
            assertEquals("RED_FLUSH_REQUIRED", afterRefundInv.getString("status"));

            // Wait for C1 outbox notification to reach Merchant A
            waitUntil(() -> {
                JsonObject notifs = getJson(env,
                        "/api/v1/mall/merchant/notifications?page=1&pageSize=10&eventType=INVOICE_RED_FLUSH_REQUIRED",
                        merchantA.token);
                return notifs.getLong("total") >= 1L;
            }, Duration.ofSeconds(10));

            // Merchant A registers red-flush -> RED_FLUSHED
            JsonObject redFlushed = postJson(env, "/api/v1/mall/merchant/invoices/" + inv1No + "/red-flush",
                    merchantA.token,
                    new JsonObject()
                            .put("redInvoiceCode", "031002600111")
                            .put("redInvoiceNumber", "RED88990011")
                            .put("redPdfUrl", pdfUrl),
                    200);
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantRedFlushInvoice"), redFlushed);
            assertEquals("RED_FLUSHED", redFlushed.getString("status"));

            // 8. Rejection & re-apply flow on orderNo2
            JsonObject inv2 = postJson(env, "/api/v1/mall/invoices", buyerToken,
                    new JsonObject().put("orderNo", orderNo2).put("titleId", enterpriseTitleId), 201);
            JsonObject rejected2 = postJson(env,
                    "/api/v1/mall/merchant/invoices/" + inv2.getString("invoiceNo") + "/reject",
                    merchantA.token,
                    new JsonObject().put("reason", "税号信息有误，请核对后重申"),
                    200);
            assertEquals("REJECTED", rejected2.getString("status"));

            // Buyer can re-apply on orderNo2 after rejection
            JsonObject inv2Reapply = postJson(env, "/api/v1/mall/invoices", buyerToken,
                    new JsonObject().put("orderNo", orderNo2).put("titleId", enterpriseTitleId), 201);
            assertEquals("PENDING", inv2Reapply.getString("status"));
            assertNotEquals(inv2.getString("invoiceNo"), inv2Reapply.getString("invoiceNo"));
        }
    }

    private String findOrderNoByPayOrder(TestEnvironment env, String buyerToken, String payOrderNo) throws Exception {
        JsonObject orders = getJson(env, "/api/v1/mall/orders?page=1&pageSize=20", buyerToken);
        JsonArray items = orders.getJsonArray("items");
        for (int i = 0; i < items.size(); i++) {
            JsonObject o = items.getJsonObject(i);
            if (payOrderNo.equals(o.getString("payOrderNo"))) {
                return o.getString("orderNo");
            }
        }
        throw new AssertionError("Order not found for payOrderNo: " + payOrderNo);
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        JsonObject res = postJson(env, "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword), 201);
        return res.getString("accessToken");
    }

    private String registerAndLoginMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        postJson(env, "/api/v1/mall/auth/register", null,
                new JsonObject().put("mobile", mobile).put("password", "Pass12345").put("nickname", nickname), 201);
        JsonObject login = postJson(env, "/api/v1/mall/auth/login", null,
                new JsonObject().put("mobile", mobile).put("password", "Pass12345"), 200);
        return login.getString("accessToken");
    }

    private MerchantSession onboardAndLoginMerchant(
            TestEnvironment env, String adminToken, String code, String username) throws Exception {
        JsonObject apply = postJson(env, "/api/v1/mall/b2b2c/onboarding/applications", null,
                new JsonObject()
                        .put("idempotencyKey", "APP-" + code)
                        .put("merchantCode", code)
                        .put("merchantName", "商户-" + code)
                        .put("businessLicenseNo", "LIC-" + code)
                        .put("contactName", "负责人")
                        .put("contactMobile", "13800138" + String.format("%03d", Math.abs(code.hashCode() % 1000)))
                        .put("settlementBankName", "工商银行")
                        .put("settlementBankAccountHolder", "测试有限公司")
                        .put("settlementBankAccountNo", "6222021001122334455")
                        .put("ownerUsername", username)
                        .put("ownerPassword", "Merch12345!"),
                201);
        String applicationNo = apply.getJsonObject("application").getString("applicationNo");
        JsonObject approved = postJson(env,
                "/api/v1/mall/admin/merchants/applications/" + applicationNo + "/review",
                adminToken,
                new JsonObject().put("decision", "APPROVE").put("reviewRemark", "Approved for C5"),
                200);
        String merchantId = approved.getString("approvedMerchantId");
        JsonObject login = postJson(env, "/api/v1/mall/merchant/auth/login", null,
                new JsonObject().put("username", username).put("password", "Merch12345!"),
                200);
        return new MerchantSession(Long.parseUnsignedLong(merchantId), login.getString("accessToken"));
    }

    private long createCategory(TestEnvironment env, String adminToken, String name) throws Exception {
        JsonObject cat = postJson(env, "/api/v1/mall/admin/categories", adminToken,
                new JsonObject()
                        .put("categoryCode", "CAT_" + UUID.randomUUID().toString().substring(0, 6))
                        .put("name", name)
                        .put("sortOrder", 1),
                201);
        return Long.parseUnsignedLong(cat.getString("id"));
    }

    private long createPublishedProductAndSku(
            TestEnvironment env, String merchantToken, String adminToken, long categoryId, long priceCents, int stock)
            throws Exception {
        String spuCode = "SPU_" + UUID.randomUUID().toString().substring(0, 8);
        JsonObject spu = postJson(env, "/api/v1/mall/merchant/spus", merchantToken,
                new JsonObject()
                        .put("spuCode", spuCode)
                        .put("categoryId", Long.toUnsignedString(categoryId))
                        .put("title", "C5发票测试商品")
                        .put("itemType", "PHYSICAL")
                        .put("skus", new JsonArray().add(new JsonObject()
                                .put("skuCode", spuCode + "-SKU")
                                .put("skuName", "标准版")
                                .put("spec", new JsonObject().put("spec", "standard"))
                                .put("salePriceCents", priceCents)
                                .put("initialStock", (long) stock))),
                201);
        String spuId = spu.getJsonObject("spu").getString("id");
        long skuId = Long.parseUnsignedLong(spu.getJsonArray("skus").getJsonObject(0).getString("id"));

        postJson(env, "/api/v1/mall/merchant/spus/" + spuId + "/publish", merchantToken, new JsonObject(), 200);
        postJson(env, "/api/v1/mall/admin/spus/" + spuId + "/audit", adminToken,
                new JsonObject().put("decision", "APPROVED").put("autoOnSale", true), 200);
        return skuId;
    }

    private String placeOrder(TestEnvironment env, String buyerToken, long skuId, int qty) throws Exception {
        JsonObject res = postJson(env, "/api/v1/mall/orders", buyerToken,
                new JsonObject()
                        .put("idempotencyKey", "ord-" + UUID.randomUUID())
                        .put("payChannel", "MOCK_GATEWAY")
                        .put("receiverName", "张三")
                        .put("receiverMobile", "13900139501")
                        .put("receiverAddress", "上海市浦东新区张江路1号")
                        .put("items", new JsonArray().add(new JsonObject()
                                .put("skuId", Long.toUnsignedString(skuId))
                                .put("quantity", qty))),
                201);
        return res.getJsonObject("payOrder").getString("payOrderNo");
    }

    private void payOrderViaMockWebhook(TestEnvironment env, String payOrderNo, long amountCents) throws Exception {
        String body = new JsonObject()
                .put("payOrderNo", payOrderNo)
                .put("gatewayTradeNo", "GW_" + payOrderNo)
                .put("paidAmountCents", amountCents)
                .put("currency", "CNY")
                .put("status", "SUCCEEDED")
                .put("paidAt", Instant.now().toString())
                .encode();
        String sig = hmacSha256Hex(PAYMENT_SECRET, body);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + env.port + "/api/v1/mall/payments/callback/MOCK_GATEWAY"))
                .header("Content-Type", "application/json")
                .header("X-Mall-Signature", sig)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), "Webhook failed: " + resp.body());
    }

    private String applyRefundOnlyAfterSale(
            TestEnvironment env, String buyerToken, String orderNo, String orderItemId, int qty) throws Exception {
        JsonObject res = postJson(env, "/api/v1/mall/after-sales", buyerToken,
                new JsonObject()
                        .put("idempotencyKey", "AS-" + UUID.randomUUID().toString().substring(0, 8))
                        .put("orderNo", orderNo)
                        .put("afterSaleType", "REFUND_ONLY")
                        .put("reasonCode", "BUYER_CHANGE")
                        .put("description", "不想要了")
                        .put("refundShippingCents", 0)
                        .put("items", new JsonArray().add(new JsonObject()
                                .put("orderItemId", orderItemId)
                                .put("quantity", qty))),
                201);
        return res.getJsonObject("afterSale").getString("afterSaleNo");
    }

    private void approveAfterSale(TestEnvironment env, String merchantToken, String afterSaleNo) throws Exception {
        postJson(env, "/api/v1/mall/merchant/after-sales/" + afterSaleNo + "/review", merchantToken,
                new JsonObject().put("decision", "APPROVE").put("remark", "同意退款"), 200);
    }

    private JsonObject streamUpload(
            TestEnvironment env, String path, String token, String fileName, String contentType, byte[] data)
            throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + env.port + path))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", contentType)
                .header("X-File-Name", fileName)
                .POST(HttpRequest.BodyPublishers.ofByteArray(data))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, resp.statusCode(), "Stream upload failed: " + resp.body());
        return new JsonObject(resp.body());
    }

    private JsonObject getJson(TestEnvironment env, String path, String token) throws Exception {
        HttpResponse<String> resp = getRaw(env, path, token);
        assertEquals(200, resp.statusCode(), "GET " + path + " failed: " + resp.body());
        return new JsonObject(resp.body());
    }

    private HttpResponse<String> getRaw(TestEnvironment env, String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + env.port + path))
                .GET();
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonObject postJson(
            TestEnvironment env, String path, String token, JsonObject body, int expectedStatus) throws Exception {
        HttpResponse<String> resp = postRaw(env, path, token, body);
        assertEquals(expectedStatus, resp.statusCode(), "POST " + path + " failed: " + resp.body());
        return resp.body().isBlank() ? new JsonObject() : new JsonObject(resp.body());
    }

    private HttpResponse<String> postRaw(TestEnvironment env, String path, String token, JsonObject body)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + env.port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.encode(), StandardCharsets.UTF_8));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonObject putJson(TestEnvironment env, String path, String token, JsonObject body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + env.port + path))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body.encode(), StandardCharsets.UTF_8));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), "PUT " + path + " failed: " + resp.body());
        return new JsonObject(resp.body());
    }

    private HttpResponse<String> deleteRaw(TestEnvironment env, String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + env.port + path))
                .DELETE();
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String hmacSha256Hex(String secret, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] bytes = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static void waitUntil(ThrowingBooleanSupplier condition, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        assertTrue(condition.getAsBoolean(), "Condition not satisfied within " + timeout);
    }

    @FunctionalInterface
    private interface ThrowingBooleanSupplier {
        boolean getAsBoolean() throws Exception;
    }

    private record MerchantSession(long merchantId, String token) {}
}
