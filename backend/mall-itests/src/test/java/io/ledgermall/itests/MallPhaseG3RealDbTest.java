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
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase G3:
 * unpublished layouts leave the storefront empty, draft saves take an optimistic lock and reject
 * unknown components, script text, illegal targets and foreign media, tickets grant short-lived
 * draft previews and die on expiry or draft change, publishing atomically switches an immutable
 * version, rollback restores an old snapshot with audit history, and the live cache stays
 * per-tenant and per-revision.
 */
final class MallPhaseG3RealDbTest {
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
    void homeLayoutDraftPreviewPublishRollbackAndGuards(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        try (var env = new TestEnvironment(tempDir.resolve("g3"))) {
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
            String layoutState = "/api/v1/mall/admin/home-layout";
            String tenantPrefix = env.prefix + "mall:layout:default:0:";

            // Unpublished home stays empty so the storefront keeps falling back to ops/slots
            JsonObject empty = new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/home-layout", null)).body());
            CONTRACT.validateResponse(OPS.get("mallGetHomeLayout"), empty);
            assertEquals(0, empty.getInteger("version"));
            assertEquals(0, empty.getJsonObject("images").size());
            assertFalse(empty.containsKey("document"));
            assertStatus(404, send(env, "POST", "/api/v1/mall/home-layout/preview", null,
                    new JsonObject().put("ticket", "f".repeat(32))));

            JsonObject state = new JsonObject(assertStatus(200, send(env, "GET", layoutState, admin)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminGetHomeLayout"), state);
            assertEquals(0, state.getJsonObject("draft").getInteger("version"));
            assertEquals(0, state.getInteger("liveVersion"));
            assertEquals(0, state.getJsonArray("history").size());

            // Admin library image + foreign merchant-owned image
            String assetId = uploadLibraryImage(env, admin, "admin", "banner.png");
            String assetUrl = mediaAssetUrl(env, admin, assetId);
            String merchant = onboardMerchant(env, admin, "G3_M", "G3店铺", "g3_owner");
            String foreignAssetId = uploadLibraryImage(env, merchant, "merchant", "shop.png");

            // Draft validation: unknown component, script text, illegal target, missing image, foreign media
            JsonObject doc = document(new JsonObject().put("type", "IFRAME").put("title", "嵌入")
                    .put("items", new JsonArray()));
            assertStatus(400, send(env, "PUT", layoutState, admin, draftBody(0, doc)));
            doc = document(new JsonObject().put("type", "SEARCH").put("title", "<script>alert(1)</script>")
                    .put("items", new JsonArray()));
            assertStatus(400, send(env, "PUT", layoutState, admin, draftBody(0, doc)));
            doc = document(new JsonObject().put("type", "NOTICE").put("title", "javascript:alert(1)")
                    .put("items", new JsonArray().add(new JsonObject()
                            .put("label", "公告").put("target", "PRODUCT").put("targetId", "1"))));
            assertStatus(400, send(env, "PUT", layoutState, admin, draftBody(0, doc)));
            doc = document(new JsonObject().put("type", "NAV").put("title", "导航")
                    .put("items", new JsonArray().add(new JsonObject()
                            .put("label", "跳转").put("target", "IFRAME").put("targetId", "1"))));
            assertStatus(400, send(env, "PUT", layoutState, admin, draftBody(0, doc)));
            doc = document(new JsonObject().put("type", "CAROUSEL").put("title", "轮播")
                    .put("items", new JsonArray().add(new JsonObject()
                            .put("label", "图一").put("target", "PRODUCT").put("targetId", "1"))));
            assertStatus(400, send(env, "PUT", layoutState, admin, draftBody(0, doc)));
            doc = document(new JsonObject().put("type", "SEARCH").put("title", "搜索")
                    .put("items", new JsonArray().add(new JsonObject()
                            .put("label", "搜索").put("target", "SEARCH"))));
            assertStatus(400, send(env, "PUT", layoutState, admin, draftBody(0, doc)));
            doc = document(new JsonObject().put("type", "NAV").put("title", "导航")
                    .put("items", new JsonArray().add(new JsonObject()
                            .put("label", "越权").put("target", "PRODUCT").put("targetId", "1")
                            .put("assetId", foreignAssetId))));
            assertStatus(404, send(env, "PUT", layoutState, admin, draftBody(0, doc)));
            doc = document(new JsonObject().put("type", "NAV").put("title", "导航")
                    .put("items", new JsonArray().add(new JsonObject()
                            .put("label", "素材").put("target", "PRODUCT").put("targetId", "1")
                            .put("assetId", "999999"))));
            assertStatus(404, send(env, "PUT", layoutState, admin, draftBody(0, doc)));

            // Valid draft v0 -> version 1 with own library image only
            JsonObject bannerItem = new JsonObject().put("label", "主图").put("target", "PRODUCT")
                    .put("targetId", "1").put("assetId", assetId);
            doc = new JsonObject().put("schemaVersion", 1).put("components", new JsonArray()
                    .add(new JsonObject().put("type", "CAROUSEL").put("title", "轮播一")
                            .put("items", new JsonArray().add(bannerItem)))
                    .add(new JsonObject().put("type", "SEARCH").put("title", "搜索")
                            .put("items", new JsonArray()))
                    .add(new JsonObject().put("type", "NAV").put("title", "导航")
                            .put("items", new JsonArray()
                                    .add(new JsonObject().put("label", "分类").put("target", "CATEGORY")
                                            .put("targetId", "7"))
                                    .add(new JsonObject().put("label", "文章").put("target", "ARTICLE")
                                            .put("targetId", "3")))));
            JsonObject saved = new JsonObject(assertStatus(200, send(env, "PUT", layoutState, admin,
                    draftBody(0, doc))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminSaveHomeLayout"), saved);
            assertEquals(1, saved.getInteger("version"));
            assertEquals(assetUrl, saved.getJsonObject("images").getString(assetId));
            assertEquals(doc, saved.getJsonObject("document"));
            assertEquals(1, countLayoutRows(env, "mall_layout_image", "0"));

            // Stale version conflicts
            assertStatus(409, send(env, "PUT", layoutState, admin, draftBody(0, doc)));

            // Ticket grants a short-lived draft preview
            JsonObject ticket = new JsonObject(assertStatus(200, send(env, "POST",
                    layoutState + "/preview-ticket", admin, new JsonObject().put("version", 1))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminIssueLayoutTicket"), ticket);
            assertTrue(ticket.getString("ticket").matches("[0-9a-f]{32}"));
            JsonObject preview = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/home-layout/preview", null,
                    new JsonObject().put("ticket", ticket.getString("ticket")))).body());
            CONTRACT.validateResponse(OPS.get("mallPreviewHomeLayout"), preview);
            assertEquals(1, preview.getInteger("version"));
            assertEquals(doc, preview.getJsonObject("document"));
            assertStatus(404, send(env, "POST", "/api/v1/mall/home-layout/preview", null,
                    new JsonObject().put("ticket", "z".repeat(32))));

            // Publish draft v1 atomically; replay with stale liveVersion or stale draft conflicts
            JsonObject live1 = new JsonObject(assertStatus(200, send(env, "POST", layoutState + "/publish",
                    admin, publishBody(1, 0, null))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminPublishHomeLayout"), live1);
            assertEquals(1, live1.getInteger("version"));
            assertEquals(doc, live1.getJsonObject("document"));
            assertEquals(assetUrl, live1.getJsonObject("images").getString(assetId));
            assertStatus(409, send(env, "POST", layoutState + "/publish", admin, publishBody(1, 0, null)));
            assertStatus(409, send(env, "POST", layoutState + "/publish", admin,
                    publishBody(2, 0, null)));

            JsonObject public1 = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/home-layout", null)).body());
            assertEquals(1, public1.getInteger("version"));
            assertEquals(doc, public1.getJsonObject("document"));
            assertEquals(assetUrl, public1.getJsonObject("images").getString(assetId));
            String cached = await(env.redis.send(Request.cmd(Command.GET)
                    .arg(tenantPrefix + "live:1"))).toString();
            assertEquals(public1.encode(), cached);
            assertEquals(1, countLayoutRows(env, "mall_layout_release", "1"));
            assertEquals(1, countLayoutRows(env, "mall_layout_image", "1"));


            // Draft change invalidates the outstanding ticket
            JsonObject doc2 = doc.copy();
            doc2.getJsonArray("components").getJsonObject(0).put("title", "轮播二");
            saved = new JsonObject(assertStatus(200, send(env, "PUT", layoutState, admin,
                    draftBody(1, doc2))).body());
            assertEquals(2, saved.getInteger("version"));
            // The outstanding v1 ticket now points at a moved draft and can no longer read it
            assertStatus(409, send(env, "POST", "/api/v1/mall/home-layout/preview", null,
                    new JsonObject().put("ticket", ticket.getString("ticket"))));
            // Draft change invalidates the outstanding ticket: the stored version no longer matches
            ticket = new JsonObject(assertStatus(200, send(env, "POST", layoutState + "/preview-ticket",
                    admin, new JsonObject().put("version", 2))).body());
            preview = new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/home-layout/preview",
                    null, new JsonObject().put("ticket", ticket.getString("ticket")))).body());
            assertEquals(2, preview.getInteger("version"));

            // Expiry: deleting the redis ticket makes the preview unreadable again
            await(env.redis.send(Request.cmd(Command.DEL)
                    .arg(tenantPrefix + "preview:" + ticket.getString("ticket"))));
            assertStatus(404, send(env, "POST", "/api/v1/mall/home-layout/preview", null,
                    new JsonObject().put("ticket", ticket.getString("ticket"))));

            // Referenced media cannot be deleted while a release or the draft uses it
            assertStatus(409, send(env, "DELETE", "/api/v1/mall/admin/media/library/" + assetId, admin));

            // Publish v2, then roll back to release 1 -> new immutable version 3 with old content
            JsonObject live2 = new JsonObject(assertStatus(200, send(env, "POST", layoutState + "/publish",
                    admin, publishBody(2, 1, null))).body());
            assertEquals(2, live2.getInteger("version"));
            assertEquals("轮播二", live2.getJsonObject("document")
                    .getJsonArray("components").getJsonObject(0).getString("title"));
            JsonObject public2 = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/home-layout", null)).body());
            assertEquals(2, public2.getInteger("version"));
            assertEquals(live2, public2);
            String cached2 = await(env.redis.send(Request.cmd(Command.GET)
                    .arg(tenantPrefix + "live:2"))).toString();
            assertEquals(live2.encode(), cached2);

            assertStatus(409, send(env, "POST", layoutState + "/publish", admin,
                    publishBody(2, 2, 99)));
            JsonObject rolled = new JsonObject(assertStatus(200, send(env, "POST", layoutState + "/publish",
                    admin, publishBody(2, 2, 1))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminPublishHomeLayout"), rolled);
            assertEquals(3, rolled.getInteger("version"));
            assertEquals(doc, rolled.getJsonObject("document"));
            assertEquals(assetUrl, rolled.getJsonObject("images").getString(assetId));

            JsonObject public3 = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/home-layout", null)).body());
            assertEquals(3, public3.getInteger("version"));
            assertEquals(rolled, public3);
            assertEquals(rolled.encode(), await(env.redis.send(Request.cmd(Command.GET)
                    .arg(tenantPrefix + "live:3"))).toString());
            // Older revisions keep their own immutable cache entries
            assertEquals(public1.encode(), await(env.redis.send(Request.cmd(Command.GET)
                    .arg(tenantPrefix + "live:1"))).toString());
            assertEquals(live2.encode(), await(env.redis.send(Request.cmd(Command.GET)
                    .arg(tenantPrefix + "live:2"))).toString());

            // Audit history records both actions with operator and source version
            JsonObject state2 = new JsonObject(assertStatus(200, send(env, "GET", layoutState, admin)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminGetHomeLayout"), state2);
            assertEquals(3, state2.getInteger("liveVersion"));
            JsonArray history = state2.getJsonArray("history");
            assertEquals(3, history.size());
            JsonObject rollbackEntry = history.getJsonObject(0);
            assertEquals(3, rollbackEntry.getInteger("version"));
            assertEquals("ROLLBACK", rollbackEntry.getString("action"));
            assertEquals(1, rollbackEntry.getInteger("sourceVersion"));
            JsonObject second = history.getJsonObject(1);
            assertEquals(2, second.getInteger("version"));
            assertEquals("PUBLISH", second.getString("action"));
            assertEquals(2, second.getInteger("sourceVersion"));
            JsonObject first = history.getJsonObject(2);
            assertEquals(1, first.getInteger("version"));
            assertEquals("PUBLISH", first.getString("action"));
            assertEquals(1, first.getInteger("sourceVersion"));
            assertFalse(rollbackEntry.getString("operatorId").isBlank());

            // Merchant tokens cannot touch platform layout management (admin realm only)
            assertStatus(401, send(env, "GET", layoutState, merchant));
            assertStatus(401, send(env, "PUT", layoutState, merchant, draftBody(2, doc)));
            assertStatus(401, send(env, "POST", layoutState + "/publish", merchant, publishBody(2, 2, null)));
            assertStatus(401, send(env, "GET", layoutState, null));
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

    private String mediaAssetUrl(TestEnvironment env, String token, String assetId) throws Exception {
        JsonObject page = new JsonObject(assertStatus(200, send(env, "GET",
                "/api/v1/mall/admin/media/library?category=campaign", token)).body());
        for (Object item : page.getJsonArray("items")) {
            JsonObject asset = (JsonObject) item;
            if (asset.getString("id").equals(assetId)) return asset.getString("url");
        }
        throw new AssertionError("Library asset " + assetId + " not found");
    }

    private long countLayoutRows(TestEnvironment env, String table, String revision) throws Exception {
        return await(env.setup.query("SELECT COUNT(*) AS c FROM " + table
                + " WHERE revision = " + revision).execute()).iterator().next().getLong("c");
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
