package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.extension.MallExtension;
import io.ledgermall.extension.MockPaymentGateway;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase F5:
 * cross-product admin/merchant review filters (rating, replied, time range, status), hidden review
 * exclusion from public listing while old SPU detail still accessible, merchant store isolation,
 * platform-only status moderation, and concurrent reply locking.
 */
final class MallPhaseF5RealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-payment-hmac-secret-32-bytes";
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
    void reviewManagementFiltersIsolationModerationAndConcurrentReply(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        try (var env = new TestEnvironment(tempDir.resolve("f5"))) {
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
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String admin = loginAdmin(env);
            String catId = createCategory(env, admin, "F5_CAT", "F5分类");
            String merchantA = onboardMerchant(env, admin, "F5_MA", "F5店铺A", "f5_owner_a");
            String merchantB = onboardMerchant(env, admin, "F5_MB", "F5店铺B", "f5_owner_b");

            JsonObject spuBody = new JsonObject()
                    .put("spuCode", "F5_SPU").put("categoryId", catId)
                    .put("title", "F5评价商品").put("itemType", "PHYSICAL")
                    .put("skus", new JsonArray()
                            .add(new JsonObject().put("skuCode", "F5_S1").put("skuName", "版本一")
                                    .put("spec", new JsonObject().put("v", "1"))
                                    .put("salePriceCents", 1000).put("initialStock", 10))
                            .add(new JsonObject().put("skuCode", "F5_S2").put("skuName", "版本二")
                                    .put("spec", new JsonObject().put("v", "2"))
                                    .put("salePriceCents", 2000).put("initialStock", 10))
                            .add(new JsonObject().put("skuCode", "F5_S3").put("skuName", "版本三")
                                    .put("spec", new JsonObject().put("v", "3"))
                                    .put("salePriceCents", 3000).put("initialStock", 10)));
            HttpResponse<String> spuRespRaw = send(env, "POST", "/api/v1/mall/merchant/spus",
                    merchantA, spuBody);
            assertStatus(201, spuRespRaw);
            JsonObject spuResp = new JsonObject(spuRespRaw.body());
            String spuId = spuResp.getJsonObject("spu").getString("id");
            String sku1 = spuResp.getJsonArray("skus").getJsonObject(0).getString("id");
            String sku2 = spuResp.getJsonArray("skus").getJsonObject(1).getString("id");
            String sku3 = spuResp.getJsonArray("skus").getJsonObject(2).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuId + "/publish", merchantA, null));
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/audit", admin,
                    new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));

            String member = registerMember(env, "13900132001", "F5买家");
            JsonObject orderBody = new JsonObject()
                    .put("idempotencyKey", "f5-order-1").put("payChannel", "MOCK_GATEWAY")
                    .put("receiverName", "买家").put("receiverMobile", "13900132001")
                    .put("receiverAddress", "杭州市")
                    .put("items", new JsonArray()
                            .add(new JsonObject().put("skuId", sku1).put("quantity", 1))
                            .add(new JsonObject().put("skuId", sku2).put("quantity", 1))
                            .add(new JsonObject().put("skuId", sku3).put("quantity", 1)));
            HttpResponse<String> placedRaw = send(env, "POST", "/api/v1/mall/orders", member, orderBody);
            assertStatus(201, placedRaw);
            JsonObject placed = new JsonObject(placedRaw.body());
            String payNo = placed.getJsonObject("payOrder").getString("payOrderNo");
            JsonObject orderDetail = placed.getJsonArray("orders").getJsonObject(0);
            String orderNo = orderDetail.getJsonObject("order").getString("orderNo");
            JsonArray items = orderDetail.getJsonArray("items");
            assertStatus(200, sendSignedCallback(env, new JsonObject()
                    .put("payOrderNo", payNo).put("gatewayTradeNo", "GW-F5-1")
                    .put("paidAmountCents", 6000L).put("currency", "CNY").put("status", "SUCCEEDED")));
            JsonArray shipItems = new JsonArray();
            for (int i = 0; i < items.size(); i++) {
                shipItems.add(new JsonObject().put("orderItemId", items.getJsonObject(i).getString("id")).put("quantity", 1));
            }
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + orderNo + "/shipments", merchantA,
                    new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰")
                            .put("trackingNo", "SF-F5-1").put("items", shipItems), null));
            assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + orderNo + "/complete", member, null, null));

            String[] reviewNos = new String[3];
            int[] ratings = {5, 4, 2};
            for (int i = 0; i < 3; i++) {
                JsonObject created = new JsonObject(assertStatus(201, send(env, "POST",
                        "/api/v1/mall/orders/" + orderNo + "/reviews", member,
                        new JsonObject().put("orderItemId", items.getJsonObject(i).getString("id"))
                                .put("rating", ratings[i])
                                .put("content", "评价" + (i + 1))
                                .put("images", new JsonArray().add("https://cdn.example/" + i + ".jpg")), null)).body());
                reviewNos[i] = created.getString("reviewNo");
            }

            // Merchant A replies to rating 5 review; concurrent replies to another review lock safely
            JsonObject reply1 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/reviews/" + reviewNos[0] + "/reply", merchantA,
                    new JsonObject().put("reply", "感谢购买A"), null)).body());
            assertEquals("感谢购买A", reply1.getString("merchantReply"));
            CompletableFuture<HttpResponse<String>> c1 = CompletableFuture.supplyAsync(() -> {
                try { return send(env, "POST", "/api/v1/mall/merchant/reviews/" + reviewNos[1] + "/reply",
                        merchantA, new JsonObject().put("reply", "并发回复一"), null); }
                catch (Exception e) { throw new RuntimeException(e); }
            });
            CompletableFuture<HttpResponse<String>> c2 = CompletableFuture.supplyAsync(() -> {
                try { return send(env, "POST", "/api/v1/mall/merchant/reviews/" + reviewNos[1] + "/reply",
                        merchantA, new JsonObject().put("reply", "并发回复二"), null); }
                catch (Exception e) { throw new RuntimeException(e); }
            });
            assertEquals(200, c1.get().statusCode());
            assertEquals(200, c2.get().statusCode());

            // Filters: rating, replied, time range on admin and merchant
            Instant now = Instant.now();
            String from = now.minusSeconds(3600).toString();
            String to = now.plusSeconds(3600).toString();
            JsonObject adminAll = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/reviews?spuId=" + spuId + "&from=" + from + "&to=" + to,
                    admin, null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminListReviews"), adminAll);
            assertEquals(3L, adminAll.getLong("total"));
            JsonObject byRating = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/reviews?spuId=" + spuId + "&rating=5", admin, null, null)).body());
            assertEquals(1L, byRating.getLong("total"));
            assertEquals(5, byRating.getJsonArray("items").getJsonObject(0).getInteger("rating"));
            JsonObject replied = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/reviews?spuId=" + spuId + "&replied=true", admin, null, null)).body());
            assertEquals(2L, replied.getLong("total"));
            JsonObject unreplied = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/reviews?spuId=" + spuId + "&replied=false", admin, null, null)).body());
            assertEquals(1L, unreplied.getLong("total"));
            JsonObject futureRange = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/reviews?spuId=" + spuId + "&from=" + now.plusSeconds(7200),
                    admin, null, null)).body());
            assertEquals(0L, futureRange.getLong("total"));
            JsonObject merchantFiltered = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/reviews?spuId=" + spuId + "&rating=4&replied=true", merchantA, null, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantListReviews"), merchantFiltered);
            assertEquals(1L, merchantFiltered.getLong("total"));

            // Merchant B isolation: cannot list A's reviews (merchantId forced from principal) and cannot reply
            JsonObject merchantBList = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/reviews?spuId=" + spuId, merchantB, null, null)).body());
            assertEquals(0L, merchantBList.getLong("total"));
            HttpResponse<String> crossReply = send(env, "POST",
                    "/api/v1/mall/merchant/reviews/" + reviewNos[0] + "/reply", merchantB,
                    new JsonObject().put("reply", "越权回复"), null);
            assertEquals(403, crossReply.statusCode(), crossReply.body());
            // Merchant token cannot access admin moderation endpoint / status update
            assertEquals(401, send(env, "POST", "/api/v1/mall/admin/reviews/" + reviewNos[2] + "/status",
                    merchantA, new JsonObject().put("status", "HIDDEN"), null).statusCode());

            // Admin hides review 3; public storefront excludes it, old detail endpoint still lists all 3
            JsonObject hidden = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/reviews/" + reviewNos[2] + "/status", admin,
                    new JsonObject().put("status", "HIDDEN"), null)).body());
            assertEquals("HIDDEN", hidden.getString("status"));
            JsonObject publicReviews = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/spus/" + spuId + "/reviews", null, null, null)).body());
            assertEquals(2L, publicReviews.getLong("total"));
            for (int i = 0; i < publicReviews.getJsonArray("items").size(); i++) {
                assertNotEquals(reviewNos[2], publicReviews.getJsonArray("items").getJsonObject(i).getString("reviewNo"));
            }
            JsonObject detailReviews = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/reviews?spuId=" + spuId, admin, null, null)).body());
            assertEquals(3L, detailReviews.getLong("total"));
            JsonObject hiddenOnly = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/reviews?spuId=" + spuId + "&status=HIDDEN", admin, null, null)).body());
            assertEquals(1L, hiddenOnly.getLong("total"));
            assertEquals(reviewNos[2], hiddenOnly.getJsonArray("items").getJsonObject(0).getString("reviewNo"));
        }
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token,
                                      JsonObject body) throws Exception {
        return send(env, method, path, token, body, null);
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token,
                                      JsonObject body, String tenantHeader) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + env.port + path)).timeout(Duration.ofSeconds(15));
        if (token != null && !token.isBlank()) builder.header("Authorization", "Bearer " + token);
        if (tenantHeader != null && !tenantHeader.isBlank()) builder.header("X-Tenant-Id", tenantHeader);
        if (body != null) {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body.encode()));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }



    private HttpResponse<String> sendSignedCallback(TestEnvironment env, JsonObject payload) throws Exception {
        String rawBody = payload.encode();
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port
                        + "/api/v1/mall/payments/callback/MOCK_GATEWAY"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header(MockPaymentGateway.SIGNATURE_HEADER, MockPaymentGateway.sign(PAYMENT_SECRET, rawBody))
                .POST(HttpRequest.BodyPublishers.ofString(rawBody)).build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> assertStatus(int expected, HttpResponse<String> response) {
        assertEquals(expected, response.statusCode(), response.body());
        return response;
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword))).body())
                .getString("accessToken");
    }

    private String createCategory(TestEnvironment env, String adminToken, String code, String name) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", "0").put("categoryCode", code).put("name", name))).body())
                .getString("id");
    }

    private String onboardMerchant(TestEnvironment env, String adminToken, String code,
                                   String name, String username) throws Exception {
        JsonObject app = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/b2b2c/onboarding/applications", null, new JsonObject()
                        .put("idempotencyKey", UUID.randomUUID().toString())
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

    private String registerMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile).put("password", "Pass123456!").put("nickname", nickname)
                .put("channel", "H5")));
        return new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/auth/login", null,
                new JsonObject().put("mobile", mobile).put("password", "Pass123456!")
                        .put("channel", "H5"))).body()).getString("accessToken");
    }
}
