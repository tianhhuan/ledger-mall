package io.ledgermall.extension;

import io.ledgermall.core.command.ListStoreSpusQuery;
import io.ledgermall.core.model.AuditStatus;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ProductSearchModels.ProductSearchResult;
import io.ledgermall.core.model.ProductSearchModels.ProductSuggestion;
import io.ledgermall.core.model.ProductSearchModels.SearchFacets;
import io.ledgermall.core.model.SaleStatus;
import io.ledgermall.core.model.SearchProductDocument;
import io.ledgermall.core.model.Spu;
import io.ledgermall.core.model.SpuSortOrder;
import io.ledgermall.core.spi.ProductSearchPort;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class MeilisearchProductSearchPortTest {
    private Vertx vertx;
    private HttpServer server;
    private int port;
    private final Map<Long, JsonObject> docs = new LinkedHashMap<>();
    private final List<String> recordedRequests = new ArrayList<>();
    private final AtomicReference<JsonObject> lastSearchBody = new AtomicReference<>();
    private final AtomicBoolean failRequests = new AtomicBoolean(false);

    @BeforeEach
    void setUp() throws Exception {
        vertx = Vertx.vertx();
        CompletableFuture<Integer> portFuture = new CompletableFuture<>();
        server = vertx.createHttpServer().requestHandler(req -> req.bodyHandler(buf -> {
            String path = req.path();
            recordedRequests.add(req.method().name() + " " + path);
            if (failRequests.get()) {
                req.response().setStatusCode(500).end("{\"message\":\"simulated error\"}");
                return;
            }
            if ("POST".equals(req.method().name()) && "/indexes".equals(path)) {
                req.response().setStatusCode(202).end("{\"taskUid\":1}");
                return;
            }
            if ("PATCH".equals(req.method().name()) && path.endsWith("/settings")) {
                req.response().setStatusCode(202).end("{\"taskUid\":2}");
                return;
            }
            if ("POST".equals(req.method().name()) && path.endsWith("/documents")) {
                JsonArray arr = new JsonArray(buf);
                for (int i = 0; i < arr.size(); i++) {
                    JsonObject doc = arr.getJsonObject(i);
                    docs.put(doc.getLong("id"), doc);
                }
                req.response().setStatusCode(202).end("{\"taskUid\":3}");
                return;
            }
            if ("DELETE".equals(req.method().name()) && path.contains("/documents/")) {
                long id = Long.parseLong(path.substring(path.lastIndexOf('/') + 1));
                docs.remove(id);
                req.response().setStatusCode(202).end("{\"taskUid\":4}");
                return;
            }
            if ("POST".equals(req.method().name()) && path.endsWith("/search")) {
                JsonObject body = new JsonObject(buf);
                lastSearchBody.set(body);
                String q = body.getString("q", "").toLowerCase();
                String filter = body.getString("filter", "");
                JsonArray hits = new JsonArray();
                for (JsonObject doc : docs.values()) {
                    if (!matchesFilter(doc, filter)) {
                        continue;
                    }
                    if (!q.isEmpty() && !doc.getString("title", "").toLowerCase().contains(q)) {
                        continue;
                    }
                    hits.add(doc);
                }
                JsonObject resp = new JsonObject()
                        .put("hits", hits)
                        .put("totalHits", hits.size())
                        .put("facetDistribution", new JsonObject()
                                .put("categoryIds", new JsonObject().put("10", hits.size()))
                                .put("merchantId", new JsonObject().put("1", hits.size()))
                                .put("guaranteeIds", new JsonObject().put("2", hits.size())));
                req.response().setStatusCode(200)
                        .putHeader("Content-Type", "application/json")
                        .end(resp.encode());
                return;
            }
            req.response().setStatusCode(404).end();
        }));
        server.listen(0, "127.0.0.1").onComplete(ar -> {
            if (ar.succeeded()) {
                portFuture.complete(ar.result().actualPort());
            } else {
                portFuture.completeExceptionally(ar.cause());
            }
        });
        port = portFuture.get(10, TimeUnit.SECONDS);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (vertx != null) {
            vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        }
    }

    private static boolean matchesFilter(JsonObject doc, String filter) {
        if (filter.contains("tenantId = \"default\"") && !"default".equals(doc.getString("tenantId"))) {
            return false;
        }
        if (filter.contains("saleStatus = \"ON_SALE\"") && !"ON_SALE".equals(doc.getString("saleStatus"))) {
            return false;
        }
        if (filter.contains("auditStatus = \"APPROVED\"") && !"APPROVED".equals(doc.getString("auditStatus"))) {
            return false;
        }
        return true;
    }

    @Test
    void indexesQueriesSuggestsAndFallsBackToMysqlOnFailure() throws Exception {
        var fallbackStub = new ProductSearchPort() {
            @Override
            public String engineName() { return ENGINE_MYSQL; }

            @Override
            public Future<ProductSearchResult> search(MallScope scope, ListStoreSpusQuery query) {
                Spu fallbackSpu = new Spu(
                        99L, scope.tenantId(), 1L, "FALLBACK-99", 10L, "Fallback Phone",
                        null, null, ItemType.PHYSICAL, SaleStatus.ON_SALE, AuditStatus.APPROVED,
                        null, null, null, 19900L, 19900L, null, null, 1L, Instant.EPOCH, Instant.EPOCH);
                return Future.succeededFuture(new ProductSearchResult(
                        new PageResult<>(List.of(fallbackSpu), 1L, 1, 20),
                        ENGINE_MYSQL,
                        SearchFacets.empty()));
            }

            @Override
            public Future<List<ProductSuggestion>> suggest(MallScope scope, String keyword, int limit) {
                return Future.succeededFuture(List.of(
                        new ProductSuggestion(99L, "Fallback Phone", 19900L, null)));
            }

            @Override public Future<Void> upsert(SearchProductDocument document) { return Future.succeededFuture(); }
            @Override public Future<Void> upsertBatch(List<SearchProductDocument> documents) { return Future.succeededFuture(); }
            @Override public Future<Void> delete(String tenantId, long spuId) { return Future.succeededFuture(); }
            @Override public Future<Void> ensureIndex() { return Future.succeededFuture(); }
        };

        var config = new MeilisearchProductSearchPort.MeilisearchConfig(
                "http://127.0.0.1:" + port, "test-master-key", "mall_spus_test", 2000);
        var portImpl = new MeilisearchProductSearchPort(vertx, config, fallbackStub, null);

        await(portImpl.ensureIndex());
        assertTrue(recordedRequests.contains("POST /indexes"));
        assertTrue(recordedRequests.contains("PATCH /indexes/mall_spus_test/settings"));

        var sellableDoc = new SearchProductDocument(
                101L, "default", 1L, "Flagship Store", "SPU-101", 10L, List.of(1L, 10L), "Phones",
                "Quantum Smart Phone", "5G Flagship", "https://img/1.png", ItemType.PHYSICAL,
                SaleStatus.ON_SALE, AuditStatus.APPROVED, 299900L, 349900L,
                50L, 12L, 490, List.of(2L), List.of("7天无理由退换"), 1L, 1000L, 2000L);
        var hiddenDoc = new SearchProductDocument(
                102L, "default", 1L, "Flagship Store", "SPU-102", 10L, List.of(1L, 10L), "Phones",
                "Quantum Draft Phone", "Hidden", null, ItemType.PHYSICAL,
                SaleStatus.OFF_SALE, AuditStatus.APPROVED, 199900L, 199900L,
                0L, 0L, 0, List.of(), List.of(), 1L, 1000L, 2000L);
        await(portImpl.upsertBatch(List.of(sellableDoc, hiddenDoc)));

        var query = new ListStoreSpusQuery(
                10L, 1L, "Quantum", 100000L, 400000L, List.of(2L), SpuSortOrder.RATING_DESC, 1, 10);
        ProductSearchResult res = await(portImpl.search(MallScope.defaultCustomer(), query));
        assertEquals(ProductSearchPort.ENGINE_MEILISEARCH, res.engine());
        assertEquals(1, res.page().items().size());
        assertEquals(101L, res.page().items().getFirst().id());
        assertEquals(1, res.facets().categories().size());

        String filterSent = lastSearchBody.get().getString("filter");
        assertTrue(filterSent.contains("tenantId = \"default\""));
        assertTrue(filterSent.contains("saleStatus = \"ON_SALE\""));
        assertTrue(filterSent.contains("auditStatus = \"APPROVED\""));
        assertTrue(filterSent.contains("categoryIds = 10"));
        assertTrue(filterSent.contains("merchantId = 1"));
        assertTrue(filterSent.contains("minPriceCents >= 100000"));
        assertTrue(filterSent.contains("minPriceCents <= 400000"));
        assertTrue(filterSent.contains("guaranteeIds IN [2]"));
        assertEquals(List.of("ratingAvgX100:desc", "reviewCount:desc", "id:desc"),
                lastSearchBody.get().getJsonArray("sort").getList());

        List<ProductSuggestion> suggestions = await(
                portImpl.suggest(MallScope.defaultCustomer(), "Quantum", 5));
        assertEquals(1, suggestions.size());
        assertEquals("Quantum Smart Phone", suggestions.getFirst().title());

        await(portImpl.delete("default", 101L));
        assertFalse(docs.containsKey(101L));

        // Simulate Meilisearch outage -> smooth fallback to MySQL
        failRequests.set(true);
        ProductSearchResult fallbackRes = await(portImpl.search(MallScope.defaultCustomer(), query));
        assertEquals(ProductSearchPort.ENGINE_MYSQL, fallbackRes.engine());
        assertEquals(99L, fallbackRes.page().items().getFirst().id());

        List<ProductSuggestion> fallbackSuggest = await(
                portImpl.suggest(MallScope.defaultCustomer(), "Fallback", 5));
        assertEquals(1, fallbackSuggest.size());
        assertEquals(99L, fallbackSuggest.getFirst().spuId());
    }

    private static <T> T await(Future<T> fut) throws Exception {
        return fut.toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }
}
