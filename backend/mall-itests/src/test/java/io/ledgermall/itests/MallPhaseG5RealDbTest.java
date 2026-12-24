package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Request;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase G5:
 * two merchants publish and roll back shop layouts independently, the shop
 * live endpoint serves each decorated shop while the platform home and
 * undecorated shops keep their fallbacks, preview tickets are shop-scoped so
 * cross-shop or cross-scope reads fail, media and merchant scoping come from
 * the realm (never from the request body), and the live cache stays isolated
 * per tenant, shop and revision.
 */
final class MallPhaseG5RealDbTest {
    private static final Contract CONTRACT = Contract.load(List.of(
            "META-INF/contracts/mall-core.json",
            "META-INF/contracts/mall-b2b2c.json"));
    private static final Map<String, Contract.Operation> OPS = CONTRACT.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));
    private static final byte[] VALID_PNG = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01
    };
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Test
    void shopLayoutIsolationPublishRollbackAndGuards(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        try (var env = new TestEnvironment(tempDir.resolve("g5"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2b2c", b2b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());
            var cfg = env.config(env.port, false, Map.of(
                    "MYSQL_POOL_SIZE", "2",
                    "APP_LEDGER_EXTENSION_ENABLED", "true",
                    "APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_JWT_SECRET", "merchant-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
                    "APP_MODULE_MALL_BCRYPT_COST", "4"));
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String admin = loginAdmin(env);
            String merchantA = onboardMerchant(env, admin, "G5_MA", "G5店铺A", "g5_owner_a");
            String merchantB = onboardMerchant(env, admin, "G5_MB", "G5店铺B", "g5_owner_b");
            String merchantAId = merchantId(env, merchantA);
            String merchantBId = merchantId(env, merchantB);
            String layoutPrefix = env.prefix + "mall:layout:default:";

            // Undecorated shop keeps the original layout
            JsonObject emptyA = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/shops/" + merchantAId + "/home-layout", null)).body());
            CONTRACT.validateResponse(OPS.get("mallGetShopHomeLayout"), emptyA);
            assertEquals(0, emptyA.getInteger("version"));

            String assetA = uploadLibraryImage(env, merchantA, "merchant", "a-banner.png");
            String assetB = uploadLibraryImage(env, merchantB, "merchant", "b-banner.png");
            String urlA = libraryUrl(env, merchantA, assetA);

            // Merchant A: save draft with own library image and publish v1
            JsonObject docA = document(new JsonObject().put("type", "NAV").put("title", "A店导航")
                    .put("items", new JsonArray().add(new JsonObject()
                            .put("label", "A店入口").put("target", "PRODUCT").put("targetId", "1")
                            .put("assetId", assetA))));
            JsonObject savedA = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/merchant/home-layout", merchantA, draftBody(0, docA))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantSaveHomeLayout"), savedA);
            assertEquals(1, savedA.getInteger("version"));
            assertEquals(urlA, savedA.getJsonObject("images").getString(assetA));
            assertStatus(409, send(env, "PUT", "/api/v1/mall/merchant/home-layout", merchantA, draftBody(0, docA)));
            JsonObject liveA = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/home-layout/publish", merchantA, publishBody(1, 0, null))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantPublishHomeLayout"), liveA);
            assertEquals(1, liveA.getInteger("version"));

            // Merchant A cannot use merchant B's library image
            JsonObject foreignItem = new JsonObject()
                    .put("label", "越权").put("target", "PRODUCT").put("targetId", "1")
                    .put("assetId", assetB);
            assertStatus(404, send(env, "PUT", "/api/v1/mall/merchant/home-layout", merchantA,
                    draftBody(1, document(new JsonObject().put("type", "NAV").put("title", "偷图")
                            .put("items", new JsonArray().add(foreignItem))))));
            // ... nor an unknown asset
            assertStatus(404, send(env, "PUT", "/api/v1/mall/merchant/home-layout", merchantA,
                    draftBody(1, document(new JsonObject().put("type", "NAV").put("title", "偷图")
                            .put("items", new JsonArray().add(foreignItem.copy()
                                    .put("assetId", "999999")))))));

            // Merchant B: independent draft, publish and history
            JsonObject docB = document(new JsonObject().put("type", "SEARCH").put("title", "B店搜索")
                    .put("items", new JsonArray()));
            JsonObject savedB = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/merchant/home-layout", merchantB, draftBody(0, docB))).body());
            assertEquals(1, savedB.getInteger("version"));
            JsonObject liveB = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/home-layout/publish", merchantB, publishBody(1, 0, null))).body());
            assertEquals(1, liveB.getInteger("version"));
            assertEquals(docB, liveB.getJsonObject("document"));

            // Shop live endpoints serve each shop's own revision; replay conflicts
            JsonObject shopA = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/shops/" + merchantAId + "/home-layout", null)).body());
            assertEquals(1, shopA.getInteger("version"));
            assertEquals(docA, shopA.getJsonObject("document"));
            assertEquals(urlA, shopA.getJsonObject("images").getString(assetA));
            JsonObject shopB = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/shops/" + merchantBId + "/home-layout", null)).body());
            assertEquals(1, shopB.getInteger("version"));
            assertEquals(docB, shopB.getJsonObject("document"));
            // Cached entries are per tenant+shop+revision
            assertEquals(shopA.encode(), await(env.redis.send(Request.cmd(Command.GET)
                    .arg(layoutPrefix + merchantAId + ":live:1"))).toString());
            assertEquals(shopB.encode(), await(env.redis.send(Request.cmd(Command.GET)
                    .arg(layoutPrefix + merchantBId + ":live:1"))).toString());
            assertStatus(409, send(env, "POST", "/api/v1/mall/merchant/home-layout/publish",
                    merchantA, publishBody(1, 0, null)));

            // Platform home untouched by shop publishes
            JsonObject platform = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/home-layout", null)).body());
            assertEquals(0, platform.getInteger("version"));
            assertFalse(platform.containsKey("document"));

            // Preview tickets are shop-scoped: A's ticket reads A's draft only
            JsonObject ticketA = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/home-layout/preview-ticket", merchantA,
                    new JsonObject().put("version", 1))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantIssueLayoutTicket"), ticketA);
            JsonObject previewA = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/shops/" + merchantAId + "/home-layout/preview", null,
                    new JsonObject().put("ticket", ticketA.getString("ticket")))).body());
            CONTRACT.validateResponse(OPS.get("mallPreviewShopHomeLayout"), previewA);
            assertEquals(1, previewA.getInteger("version"));
            assertEquals(docA, previewA.getJsonObject("document"));
            // The same ticket cannot read shop B, the platform draft or a forged shop path
            assertStatus(404, send(env, "POST", "/api/v1/mall/shops/" + merchantBId + "/home-layout/preview",
                    null, new JsonObject().put("ticket", ticketA.getString("ticket"))));
            assertStatus(404, send(env, "POST", "/api/v1/mall/home-layout/preview", null,
                    new JsonObject().put("ticket", ticketA.getString("ticket"))));

            // Merchant A publishes a v2 draft, then rolls back to release 1
            JsonObject docA2 = docA.copy();
            docA2.getJsonArray("components").getJsonObject(0).put("title", "A店导航二");
            savedA = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/merchant/home-layout", merchantA, draftBody(1, docA2))).body());
            assertEquals(2, savedA.getInteger("version"));
            JsonObject liveA2 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/home-layout/publish", merchantA, publishBody(2, 1, null))).body());
            assertEquals(2, liveA2.getInteger("version"));
            assertStatus(409, send(env, "POST", "/api/v1/mall/merchant/home-layout/publish",
                    merchantA, publishBody(2, 2, 99)));
            JsonObject rolledA = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/home-layout/publish", merchantA, publishBody(2, 2, 1))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantPublishHomeLayout"), rolledA);
            assertEquals(3, rolledA.getInteger("version"));
            assertEquals(docA, rolledA.getJsonObject("document"));
            JsonObject shopA3 = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/shops/" + merchantAId + "/home-layout", null)).body());
            assertEquals(3, shopA3.getInteger("version"));
            assertEquals(docA, shopA3.getJsonObject("document"));

            // Independent histories: A has 3 entries, B still 1; tampered body ids cannot cross shops
            JsonObject stateA = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/home-layout", merchantA)).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantGetHomeLayout"), stateA);
            assertEquals(3, stateA.getJsonArray("history").size());
            assertEquals("ROLLBACK", stateA.getJsonArray("history").getJsonObject(0).getString("action"));
            JsonObject stateB = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/home-layout", merchantB)).body());
            assertEquals(1, stateB.getJsonArray("history").size());

            // Wrong realms cannot touch merchant layout management
            assertStatus(401, send(env, "GET", "/api/v1/mall/merchant/home-layout", admin));
            assertStatus(401, send(env, "PUT", "/api/v1/mall/merchant/home-layout", null, draftBody(0, docA)));
            // Even a forged merchantId in the body is rejected as an unknown field
            assertStatus(400, send(env, "POST", "/api/v1/mall/merchant/home-layout/publish", merchantA,
                    new JsonObject().put("version", 1).put("liveVersion", 0).put("merchantId", merchantBId)));
            // Platform layout management is not reachable from the merchant realm either
            assertStatus(401, send(env, "GET", "/api/v1/mall/admin/home-layout", merchantA));
        }
    }

    private static JsonObject draftBody(int version, JsonObject document) {
        return new JsonObject().put("version", version).put("document", document);
    }

    private static JsonObject publishBody(int version, int liveVersion, Integer restoreVersion) {
        JsonObject body = new JsonObject().put("version", version).put("liveVersion", liveVersion);
        if (restoreVersion != null) body.put("restoreVersion", restoreVersion);
        return body;
    }

    private static JsonObject document(JsonObject component) {
        return new JsonObject().put("schemaVersion", 1)
                .put("components", new JsonArray().add(component));
    }

    private String merchantId(TestEnvironment env, String token) throws Exception {
        JsonObject me = new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/merchant/me", token)).body());
        return me.getJsonObject("merchant").getString("merchantId");
    }

    private String libraryUrl(TestEnvironment env, String token, String assetId) throws Exception {
        JsonObject page = new JsonObject(assertStatus(200, send(env, "GET",
                "/api/v1/mall/merchant/media/library", token)).body());
        for (Object item : page.getJsonArray("items")) {
            JsonObject asset = (JsonObject) item;
            if (asset.getString("id").equals(assetId)) return asset.getString("url");
        }
        throw new AssertionError("Library asset " + assetId + " not found");
    }

    private String uploadLibraryImage(TestEnvironment env, String token, String scope, String fileName)
            throws Exception {
        String base = "/api/v1/mall/" + scope + "/media";
        JsonObject presign = new JsonObject(assertStatus(200, send(env, "POST", base + "/presign", token,
                new JsonObject().put("fileName", fileName).put("contentType", "image/png")
                        .put("sizeBytes", VALID_PNG.length).put("bizFolder", "library"))).body());
        String uploadUrl = presign.getString("uploadUrl");
        if (!uploadUrl.startsWith("http")) uploadUrl = "http://127.0.0.1:" + env.port + uploadUrl;
        HttpRequest s3Put = HttpRequest.newBuilder(URI.create(uploadUrl))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "image/png")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(VALID_PNG)).build();
        assertEquals(200, http.send(s3Put, HttpResponse.BodyHandlers.ofString()).statusCode());
        JsonObject confirmed = new JsonObject(assertStatus(201, send(env, "POST", base + "/confirm", token,
                new JsonObject().put("objectKey", presign.getString("objectKey"))
                        .put("fileName", fileName))).body());
        String assetId = confirmed.getString("id");
        assertStatus(200, send(env, "PUT", base + "/library/" + assetId, token,
                new JsonObject().put("category", "campaign")));
        return assetId;
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token)
            throws Exception {
        return send(env, method, path, token, null);
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token,
                                      JsonObject body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + env.port + path)).timeout(Duration.ofSeconds(15));
        if (token != null && !token.isBlank()) builder.header("Authorization", "Bearer " + token);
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
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword))).body())
                .getString("accessToken");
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
}
