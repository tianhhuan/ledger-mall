package io.ledgermall.itests;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Real MySQL 8.4 + Redis 7.4 integration tests for Phase C4 Meilisearch full-text search,
 * Outbox incremental sync, Admin idempotent full-index rebuild, HOT_SEARCH ops slots,
 * and automatic smooth fallback to MySQL.
 */
final class MallSearchRealDbTest {
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Test
    void meilisearchSyncFacetedQueryRebuildAndMysqlFallback(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");

        Vertx meiliVertx = Vertx.vertx();
        Map<Long, JsonObject> meiliDocs = new ConcurrentHashMap<>();
        AtomicBoolean meiliDown = new AtomicBoolean(false);
        HttpServer meiliServer = startFakeMeilisearch(meiliVertx, meiliDocs, meiliDown);
        int meiliPort = meiliServer.actualPort();

        try (var env = new TestEnvironment(tempDir.resolve("c4-search"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2c", b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            String redisPrefix = "it_c4_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + ":";
            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_JWT_SECRET", "c4-search-member-jwt-secret-32-bytes!");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", "c4-search-payment-secret-32-bytes!");
            settings.put("CRYPTO_MASTER_KEY", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
            settings.put("APP_MODULE_MALL_LEDGER_CODE", "mall-default");
            settings.put("REDIS_KEY_PREFIX", redisPrefix);
            settings.put("OUTBOX_POLL_INTERVAL_MS", "150");
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");
            settings.put("APP_MODULE_MALL_RATE_LIMIT_ENABLED", "false");
            settings.put("APP_MODULE_MALL_SEARCH_ENGINE", "MEILISEARCH");
            settings.put("APP_MODULE_MALL_MEILISEARCH_URL", "http://127.0.0.1:" + meiliPort);
            settings.put("APP_MODULE_MALL_MEILISEARCH_API_KEY", "c4-master-key");
            settings.put("APP_MODULE_MALL_MEILISEARCH_INDEX_NAME", "mall_spus_it");

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(
                    new LedgerAdminExtension(),
                    new MallExtension(),
                    new MallB2cExtension())));
            String baseUrl = "http://127.0.0.1:" + env.port;
            String adminToken = loginAdmin(baseUrl, "admin", env.seedPassword);

            // 1. Create Category + Guarantee + 2 SPUs (1 ON_SALE+APPROVED, 1 DRAFT)
            JsonObject cat = requireOk(postJson(baseUrl + "/api/v1/mall/admin/categories", adminToken,
                    new JsonObject().put("categoryCode", "ELEC").put("name", "数码电器").put("sortOrder", 1)));
            String categoryId = cat.getString("id");

            JsonArray guarantees = requireOk(getJson(baseUrl + "/api/v1/mall/guarantees", null))
                    .getJsonArray("items");
            String guaranteeId = guarantees.getJsonObject(0).getString("id");

            JsonObject spu1Detail = requireOk(postJson(baseUrl + "/api/v1/mall/admin/spus", adminToken,
                    new JsonObject()
                            .put("spuCode", "SPU-C4-001")
                            .put("categoryId", categoryId)
                            .put("title", "星辰无线降噪耳机 Pro")
                            .put("subtitle", "主动降噪 40小时续航")
                            .put("itemType", "PHYSICAL")
                            .put("guaranteeIds", new JsonArray().add(guaranteeId))
                            .put("skus", new JsonArray().add(new JsonObject()
                                    .put("skuCode", "SKU-C4-001-BLK")
                                    .put("skuName", "曜石黑")
                                    .put("spec", new JsonObject().put("color", "black"))
                                    .put("salePriceCents", 59900)
                                    .put("marketPriceCents", 79900)
                                    .put("costPriceCents", 30000)
                                    .put("initialStock", 25)))));
            long spu1Id = Long.parseLong(spu1Detail.getJsonObject("spu").getString("id"));

            JsonObject spu2Detail = requireOk(postJson(baseUrl + "/api/v1/mall/admin/spus", adminToken,
                    new JsonObject()
                            .put("spuCode", "SPU-C4-002")
                            .put("categoryId", categoryId)
                            .put("title", "星辰无线耳机草稿未上架")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(new JsonObject()
                                    .put("skuCode", "SKU-C4-002-WHT")
                                    .put("skuName", "珍珠白")
                                    .put("spec", new JsonObject().put("color", "white"))
                                    .put("salePriceCents", 49900)
                                    .put("marketPriceCents", 59900)
                                    .put("costPriceCents", 25000)
                                    .put("initialStock", 10)))));
            long spu2Id = Long.parseLong(spu2Detail.getJsonObject("spu").getString("id"));

            // Publish SPU 1 (auto-approved in Path A -> ON_SALE + APPROVED)
            requireOk(postJson(baseUrl + "/api/v1/mall/admin/spus/" + spu1Id + "/publish",
                    adminToken, new JsonObject()));

            // Dispatch Outbox -> Meilisearch should receive SPU 1 only
            awaitOutboxCondition(env, () -> meiliDocs.containsKey(spu1Id));
            assertFalse(meiliDocs.containsKey(spu2Id), "Draft SPU must never be indexed as sellable");
            JsonObject indexedDoc = meiliDocs.get(spu1Id);
            assertEquals("default", indexedDoc.getString("tenantId"));
            assertEquals("ON_SALE", indexedDoc.getString("saleStatus"));
            assertEquals("APPROVED", indexedDoc.getString("auditStatus"));

            // 2. Storefront faceted search & autocomplete suggest via Meilisearch
            JsonObject searchRes = requireOk(getJson(
                    baseUrl + "/api/v1/mall/spus/search?keyword=%E9%99%8D%E5%99%AA&categoryId="
                            + categoryId + "&guaranteeId=" + guaranteeId + "&minPriceCents=50000&sort=RATING_DESC",
                    null));
            assertEquals("MEILISEARCH", searchRes.getString("engine"));
            assertEquals(1L, searchRes.getLong("total"));
            assertEquals(Long.toString(spu1Id),
                    searchRes.getJsonArray("items").getJsonObject(0).getString("id"));
            assertFalse(searchRes.getJsonObject("facets").getJsonArray("categories").isEmpty());
            assertFalse(searchRes.getJsonObject("facets").getJsonArray("guarantees").isEmpty());

            JsonObject suggestRes = requireOk(getJson(
                    baseUrl + "/api/v1/mall/spus/suggest?keyword=%E6%98%9F%E8%BE%B0&limit=5", null));
            assertEquals("MEILISEARCH", suggestRes.getString("engine"));
            assertEquals(1, suggestRes.getJsonArray("items").size());
            assertEquals("星辰无线降噪耳机 Pro",
                    suggestRes.getJsonArray("items").getJsonObject(0).getString("title"));

            // 3. OFF_SALE -> Outbox deletes document from Meilisearch
            requireOk(postJson(baseUrl + "/api/v1/mall/admin/spus/" + spu1Id + "/sale-status",
                    adminToken, new JsonObject().put("saleStatus", "OFF_SALE")));
            awaitOutboxCondition(env, () -> !meiliDocs.containsKey(spu1Id));

            // Re-list ON_SALE -> Outbox re-indexes document
            requireOk(postJson(baseUrl + "/api/v1/mall/admin/spus/" + spu1Id + "/sale-status",
                    adminToken, new JsonObject().put("saleStatus", "ON_SALE")));
            awaitOutboxCondition(env, () -> meiliDocs.containsKey(spu1Id));

            // 4. Admin idempotent full-index rebuild
            meiliDocs.clear();
            String idemKey = "rebuild-idem-001";
            JsonObject job1 = requireOk(postJson(baseUrl + "/api/v1/mall/admin/search/rebuild", adminToken,
                    new JsonObject().put("idempotencyKey", idemKey)));
            JsonObject job2 = requireOk(postJson(baseUrl + "/api/v1/mall/admin/search/rebuild", adminToken,
                    new JsonObject().put("idempotencyKey", idemKey)));
            assertEquals(job1.getString("jobNo"), job2.getString("jobNo"));

            String jobNo = job1.getString("jobNo");
            JsonObject completedJob = awaitRebuildCompleted(baseUrl, adminToken, jobNo);
            assertEquals("COMPLETED", completedJob.getString("status"));
            assertEquals(2L, completedJob.getLong("processedCount"));
            assertEquals(1L, completedJob.getLong("syncedCount"));
            assertEquals(1L, completedJob.getLong("deletedCount"));
            assertTrue(meiliDocs.containsKey(spu1Id));
            assertFalse(meiliDocs.containsKey(spu2Id));

            JsonObject jobList = requireOk(getJson(
                    baseUrl + "/api/v1/mall/admin/search/rebuild?page=1&pageSize=10", adminToken));
            assertEquals("MEILISEARCH", jobList.getString("engine"));
            assertTrue(jobList.getLong("total") >= 1L);

            // 5. Meilisearch outage -> smooth automatic fallback to MySQL
            meiliDown.set(true);
            JsonObject fallbackRes = requireOk(getJson(
                    baseUrl + "/api/v1/mall/spus/search?keyword=%E9%99%8D%E5%99%AA&sort=COMPREHENSIVE",
                    null));
            assertEquals("MYSQL", fallbackRes.getString("engine"));
            assertEquals(1L, fallbackRes.getLong("total"));
            assertEquals(Long.toString(spu1Id),
                    fallbackRes.getJsonArray("items").getJsonObject(0).getString("id"));

            // 6. HOT_SEARCH ops slot creation & Storefront query
            requireOk(postJson(baseUrl + "/api/v1/mall/admin/ops/slots", adminToken,
                    new JsonObject()
                            .put("slotType", "HOT_SEARCH")
                            .put("title", "降噪耳机")
                            .put("sortOrder", 1)
                            .put("status", "ACTIVE")));
            JsonObject hotSearchRes = requireOk(getJson(
                    baseUrl + "/api/v1/mall/ops/slots?slotType=HOT_SEARCH", null));
            assertEquals("降噪耳机",
                    hotSearchRes.getJsonArray("items").getJsonObject(0).getString("title"));
        } finally {
            meiliVertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        }
    }

    private JsonObject awaitRebuildCompleted(String baseUrl, String adminToken, String jobNo) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            JsonObject job = requireOk(getJson(baseUrl + "/api/v1/mall/admin/search/rebuild/" + jobNo, adminToken));
            if ("COMPLETED".equals(job.getString("status")) || "FAILED".equals(job.getString("status"))) {
                return job;
            }
            Thread.sleep(100);
        }
        fail("Timed out waiting for rebuild job " + jobNo + " to complete");
        return null;
    }

    private static void awaitOutboxCondition(TestEnvironment env, java.util.function.BooleanSupplier condition)
            throws Exception {
        long deadline = System.currentTimeMillis() + 12_000L;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(150);
        }
        var rows = await(env.setup.query(
                "SELECT id, topic, biz_key, status, retry_count, last_error FROM sys_outbox_event ORDER BY id DESC LIMIT 5")
                .execute());
        var sb = new StringBuilder("Timed out waiting for Outbox search sync condition; outbox rows=");
        for (var r : rows) {
            sb.append("[id=").append(r.getValue("id"))
                    .append(", topic=").append(r.getValue("topic"))
                    .append(", status=").append(r.getValue("status"))
                    .append(", retry=").append(r.getValue("retry_count"))
                    .append(", err=").append(r.getValue("last_error")).append("] ");
        }
        fail(sb.toString());
    }

    private static HttpServer startFakeMeilisearch(
            Vertx vertx, Map<Long, JsonObject> docs, AtomicBoolean down) throws Exception {
        CompletableFuture<HttpServer> future = new CompletableFuture<>();
        HttpServer server = vertx.createHttpServer().requestHandler(req -> req.bodyHandler(buf -> {
            if (down.get()) {
                req.response().setStatusCode(503).end("{\"message\":\"service unavailable\"}");
                return;
            }
            String path = req.path();
            String method = req.method().name();
            if ("POST".equals(method) && "/indexes".equals(path)) {
                req.response().setStatusCode(202).end("{\"taskUid\":1}");
                return;
            }
            if ("PATCH".equals(method) && path.endsWith("/settings")) {
                req.response().setStatusCode(202).end("{\"taskUid\":2}");
                return;
            }
            if ("POST".equals(method) && path.endsWith("/documents")) {
                JsonArray arr = new JsonArray(buf);
                for (int i = 0; i < arr.size(); i++) {
                    JsonObject doc = arr.getJsonObject(i);
                    docs.put(doc.getLong("id"), doc);
                }
                req.response().setStatusCode(202).end("{\"taskUid\":3}");
                return;
            }
            if ("DELETE".equals(method) && path.contains("/documents/")) {
                long id = Long.parseLong(path.substring(path.lastIndexOf('/') + 1));
                docs.remove(id);
                req.response().setStatusCode(202).end("{\"taskUid\":4}");
                return;
            }
            if ("POST".equals(method) && path.endsWith("/search")) {
                JsonObject body = new JsonObject(buf);
                String q = body.getString("q", "").toLowerCase();
                String filter = body.getString("filter", "");
                JsonArray hits = new JsonArray();
                Map<String, Integer> catFacet = new LinkedHashMap<>();
                Map<String, Integer> mchFacet = new LinkedHashMap<>();
                Map<String, Integer> gFacet = new LinkedHashMap<>();
                for (JsonObject doc : docs.values()) {
                    if (filter.contains("saleStatus = \"ON_SALE\"")
                            && !"ON_SALE".equals(doc.getString("saleStatus"))) {
                        continue;
                    }
                    if (filter.contains("auditStatus = \"APPROVED\"")
                            && !"APPROVED".equals(doc.getString("auditStatus"))) {
                        continue;
                    }
                    if (!q.isEmpty() && !doc.getString("title", "").toLowerCase().contains(q)
                            && !doc.getString("subtitle", "").toLowerCase().contains(q)) {
                        continue;
                    }
                    hits.add(doc);
                    catFacet.merge(String.valueOf(doc.getLong("categoryId")), 1, Integer::sum);
                    mchFacet.merge(String.valueOf(doc.getLong("merchantId")), 1, Integer::sum);
                    for (Object gid : doc.getJsonArray("guaranteeIds", new JsonArray())) {
                        gFacet.merge(String.valueOf(gid), 1, Integer::sum);
                    }
                }
                req.response().setStatusCode(200)
                        .putHeader("Content-Type", "application/json")
                        .end(new JsonObject()
                                .put("hits", hits)
                                .put("totalHits", hits.size())
                                .put("facetDistribution", new JsonObject()
                                        .put("categoryIds", new JsonObject(Map.copyOf(catFacet)))
                                        .put("merchantId", new JsonObject(Map.copyOf(mchFacet)))
                                        .put("guaranteeIds", new JsonObject(Map.copyOf(gFacet))))
                                .encode());
                return;
            }
            req.response().setStatusCode(404).end();
        }));
        server.listen(0, "127.0.0.1").onComplete(ar -> {
            if (ar.succeeded()) {
                future.complete(ar.result());
            } else {
                future.completeExceptionally(ar.cause());
            }
        });
        return future.get(10, TimeUnit.SECONDS);
    }

    private String loginAdmin(String baseUrl, String username, String password) throws Exception {
        JsonObject res = requireOk(postJson(baseUrl + "/api/v1/auth/login", null,
                new JsonObject().put("username", username).put("password", password)));
        return res.getString("accessToken");
    }

    private HttpResponse<String> getJson(String url, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).GET();
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> postJson(String url, String token, JsonObject body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.encode(), StandardCharsets.UTF_8));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static JsonObject requireOk(HttpResponse<String> resp) {
        assertTrue(resp.statusCode() >= 200 && resp.statusCode() < 300,
                "Expected 2xx but got " + resp.statusCode() + ": " + resp.body());
        return new JsonObject(resp.body());
    }
}
