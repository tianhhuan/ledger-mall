package io.ledgermall.extension;

import io.ledgermall.core.command.ListStoreSpusQuery;
import io.ledgermall.core.internal.ProductSearchSupport;
import io.ledgermall.core.model.AuditStatus;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ProductSearchModels.FacetItem;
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
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.HttpRequest;
import io.vertx.ext.web.client.HttpResponse;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Vert.x WebClient-based Meilisearch implementation of {@link ProductSearchPort} with automatic
 * smooth fallback to {@link MysqlFallbackProductSearchPort} on query failure.
 */
public final class MeilisearchProductSearchPort implements ProductSearchPort {
    private static final Logger LOG = LoggerFactory.getLogger(MeilisearchProductSearchPort.class);

    public record MeilisearchConfig(
            String baseUrl,
            String apiKey,
            String indexName,
            int timeoutMs) {
        public MeilisearchConfig {
            baseUrl = baseUrl == null ? "" : baseUrl.strip().replaceAll("/+$", "");
            apiKey = (apiKey == null || apiKey.isBlank()) ? null : apiKey.strip();
            indexName = (indexName == null || indexName.isBlank()) ? "mall_spus" : indexName.strip();
            timeoutMs = timeoutMs <= 0 ? 3000 : timeoutMs;
        }

        public boolean isConfigured() {
            return !baseUrl.isBlank();
        }
    }

    private final WebClient webClient;
    private final MeilisearchConfig config;
    private final ProductSearchPort fallback;
    private final ProductSearchSupport searchSupport;

    public MeilisearchProductSearchPort(
            Vertx vertx,
            MeilisearchConfig config,
            ProductSearchPort fallback,
            ProductSearchSupport searchSupport) {
        this(WebClient.create(
                        Objects.requireNonNull(vertx, "vertx"),
                        new WebClientOptions().setConnectTimeout(config.timeoutMs())),
                config, fallback, searchSupport);
    }

    MeilisearchProductSearchPort(
            WebClient webClient,
            MeilisearchConfig config,
            ProductSearchPort fallback,
            ProductSearchSupport searchSupport) {
        this.webClient = Objects.requireNonNull(webClient, "webClient");
        this.config = Objects.requireNonNull(config, "config");
        this.fallback = Objects.requireNonNull(fallback, "fallback");
        this.searchSupport = searchSupport;
    }

    @Override
    public String engineName() {
        return ENGINE_MEILISEARCH;
    }

    @Override
    public Future<ProductSearchResult> search(MallScope scope, ListStoreSpusQuery query) {
        if (!config.isConfigured()) {
            return fallback.search(scope, query);
        }
        String tenantId = scope.tenantId();
        JsonObject body = new JsonObject()
                .put("q", query.keyword() == null ? "" : query.keyword().strip())
                .put("filter", buildFilter(tenantId, query))
                .put("facets", new JsonArray().add("categoryIds").add("merchantId").add("guaranteeIds"))
                .put("page", query.page())
                .put("hitsPerPage", query.pageSize());
        JsonArray sort = buildSort(query.sortOrder());
        if (sort != null) {
            body.put("sort", sort);
        }

        return postJson("/indexes/" + config.indexName() + "/search", body)
                .compose(res -> parseSearchResponse(tenantId, query, res))
                .recover(cause -> {
                    LOG.warn("Meilisearch search failed (falling back to MySQL): {}", cause.getMessage());
                    return fallback.search(scope, query);
                });
    }

    @Override
    public Future<List<ProductSuggestion>> suggest(MallScope scope, String keyword, int limit) {
        if (keyword == null || keyword.isBlank()) {
            return Future.succeededFuture(List.of());
        }
        if (!config.isConfigured()) {
            return fallback.suggest(scope, keyword, limit);
        }
        int safeLimit = Math.max(1, Math.min(20, limit));
        String filter = baseSellableFilter(scope.tenantId());
        JsonObject body = new JsonObject()
                .put("q", keyword.strip())
                .put("filter", filter)
                .put("limit", safeLimit)
                .put("attributesToRetrieve", new JsonArray()
                        .add("id").add("title").add("minPriceCents").add("mainImageUrl"));

        return postJson("/indexes/" + config.indexName() + "/search", body)
                .map(res -> {
                    JsonArray hits = res.getJsonArray("hits", new JsonArray());
                    var items = new ArrayList<ProductSuggestion>(hits.size());
                    for (int i = 0; i < hits.size(); i++) {
                        JsonObject hit = hits.getJsonObject(i);
                        items.add(new ProductSuggestion(
                                hit.getLong("id", 0L),
                                hit.getString("title", ""),
                                hit.getLong("minPriceCents", 0L),
                                hit.getString("mainImageUrl")));
                    }
                    return (List<ProductSuggestion>) items;
                })
                .recover(cause -> {
                    LOG.warn("Meilisearch suggest failed (falling back to MySQL): {}", cause.getMessage());
                    return fallback.suggest(scope, keyword, safeLimit);
                });
    }

    @Override
    public Future<Void> upsert(SearchProductDocument document) {
        if (document == null) {
            return Future.succeededFuture();
        }
        return upsertBatch(List.of(document));
    }

    @Override
    public Future<Void> upsertBatch(List<SearchProductDocument> documents) {
        if (!config.isConfigured() || documents == null || documents.isEmpty()) {
            return Future.succeededFuture();
        }
        JsonArray payload = new JsonArray();
        for (SearchProductDocument doc : documents) {
            payload.add(toJson(doc));
        }
        return postJsonArray("/indexes/" + config.indexName() + "/documents?primaryKey=id", payload).mapEmpty();
    }

    @Override
    public Future<Void> delete(String tenantId, long spuId) {
        if (!config.isConfigured() || spuId <= 0L) {
            return Future.succeededFuture();
        }
        HttpRequest<Buffer> req = webClient.deleteAbs(
                config.baseUrl() + "/indexes/" + config.indexName() + "/documents/" + spuId)
                .timeout(config.timeoutMs());
        applyAuth(req);
        return req.send().compose(resp -> {
            if (resp.statusCode() >= 200 && resp.statusCode() < 300 || resp.statusCode() == 404) {
                return Future.succeededFuture();
            }
            return Future.failedFuture(new IllegalStateException(
                    "Meilisearch delete failed with status " + resp.statusCode() + ": " + resp.bodyAsString()));
        });
    }

    @Override
    public Future<Void> ensureIndex() {
        if (!config.isConfigured()) {
            return Future.succeededFuture();
        }
        JsonObject createBody = new JsonObject()
                .put("uid", config.indexName())
                .put("primaryKey", "id");
        return postJsonAllowConflict("/indexes", createBody)
                .compose(ignored -> {
                    JsonObject settings = new JsonObject()
                            .put("searchableAttributes", new JsonArray()
                                    .add("title").add("subtitle").add("categoryName")
                                    .add("merchantName").add("spuCode").add("guaranteeNames"))
                            .put("filterableAttributes", new JsonArray()
                                    .add("tenantId").add("merchantId").add("categoryIds")
                                    .add("saleStatus").add("auditStatus")
                                    .add("minPriceCents").add("maxPriceCents").add("guaranteeIds"))
                            .put("sortableAttributes", new JsonArray()
                                    .add("minPriceCents").add("salesCount").add("ratingAvgX100")
                                    .add("reviewCount").add("createdAtEpochMs").add("id"))
                            .put("faceting", new JsonObject().put("maxValuesPerFacet", 100));
                    return patchJson("/indexes/" + config.indexName() + "/settings", settings);
                })
                .mapEmpty();
    }

    static String buildFilter(String tenantId, ListStoreSpusQuery query) {
        var sb = new StringBuilder(baseSellableFilter(tenantId));
        if (query.categoryId() != null) {
            sb.append(" AND categoryIds = ").append(query.categoryId());
        }
        if (query.merchantId() != null) {
            sb.append(" AND merchantId = ").append(query.merchantId());
        }
        if (query.minPriceCents() != null) {
            sb.append(" AND minPriceCents >= ").append(query.minPriceCents());
        }
        if (query.maxPriceCents() != null) {
            sb.append(" AND minPriceCents <= ").append(query.maxPriceCents());
        }
        if (query.guaranteeIds() != null && !query.guaranteeIds().isEmpty()) {
            sb.append(" AND guaranteeIds IN [");
            for (int i = 0; i < query.guaranteeIds().size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(query.guaranteeIds().get(i));
            }
            sb.append(']');
        }
        return sb.toString();
    }

    private static String baseSellableFilter(String tenantId) {
        String safeTenant = tenantId.replace("\\", "\\\\").replace("\"", "\\\"");
        return "tenantId = \"" + safeTenant + "\" AND saleStatus = \"ON_SALE\" AND auditStatus = \"APPROVED\"";
    }

    static JsonArray buildSort(SpuSortOrder sortOrder) {
        if (sortOrder == null || sortOrder == SpuSortOrder.COMPREHENSIVE) {
            return null;
        }
        return switch (sortOrder) {
            case COMPREHENSIVE -> null;
            case NEWEST -> new JsonArray().add("id:desc");
            case PRICE_ASC -> new JsonArray().add("minPriceCents:asc").add("id:desc");
            case PRICE_DESC -> new JsonArray().add("minPriceCents:desc").add("id:desc");
            case SALES_DESC -> new JsonArray().add("salesCount:desc").add("id:desc");
            case RATING_DESC -> new JsonArray().add("ratingAvgX100:desc").add("reviewCount:desc").add("id:desc");
        };
    }

    static JsonObject toJson(SearchProductDocument doc) {
        return new JsonObject()
                .put("id", doc.id())
                .put("tenantId", doc.tenantId())
                .put("merchantId", doc.merchantId())
                .put("merchantName", doc.merchantName())
                .put("spuCode", doc.spuCode())
                .put("categoryId", doc.categoryId())
                .put("categoryIds", new JsonArray(doc.categoryIds()))
                .put("categoryName", doc.categoryName())
                .put("title", doc.title())
                .put("subtitle", doc.subtitle())
                .put("mainImageUrl", doc.mainImageUrl())
                .put("itemType", doc.itemType().name())
                .put("saleStatus", doc.saleStatus().name())
                .put("auditStatus", doc.auditStatus().name())
                .put("minPriceCents", doc.minPriceCents())
                .put("maxPriceCents", doc.maxPriceCents())
                .put("salesCount", doc.salesCount())
                .put("reviewCount", doc.reviewCount())
                .put("ratingAvgX100", doc.ratingAvgX100())
                .put("guaranteeIds", new JsonArray(doc.guaranteeIds()))
                .put("guaranteeNames", new JsonArray(doc.guaranteeNames()))
                .put("version", doc.version())
                .put("createdAtEpochMs", doc.createdAtEpochMs())
                .put("updatedAtEpochMs", doc.updatedAtEpochMs());
    }

    private Future<ProductSearchResult> parseSearchResponse(String tenantId, ListStoreSpusQuery query, JsonObject res) {
        JsonArray hits = res.getJsonArray("hits", new JsonArray());
        long totalHits = res.containsKey("totalHits")
                ? res.getLong("totalHits", 0L)
                : res.getLong("estimatedTotalHits", (long) hits.size());

        var spus = new ArrayList<Spu>(hits.size());
        for (int i = 0; i < hits.size(); i++) {
            spus.add(mapHitToSpu(hits.getJsonObject(i)));
        }
        var page = new PageResult<>(spus, totalHits, query.page(), query.pageSize());

        JsonObject facetDist = res.getJsonObject("facetDistribution", new JsonObject());
        Map<Long, Long> catCounts = parseFacetMap(facetDist.getJsonObject("categoryIds"));
        Map<Long, Long> mchCounts = parseFacetMap(facetDist.getJsonObject("merchantId"));
        Map<Long, Long> gCounts = parseFacetMap(facetDist.getJsonObject("guaranteeIds"));

        if (searchSupport == null) {
            return Future.succeededFuture(new ProductSearchResult(
                    page, ENGINE_MEILISEARCH, fallbackFacetNames(catCounts, mchCounts, gCounts)));
        }
        return searchSupport.resolveFacetNames(tenantId, catCounts, mchCounts, gCounts)
                .map(facets -> new ProductSearchResult(page, ENGINE_MEILISEARCH, facets));
    }

    private static SearchFacets fallbackFacetNames(
            Map<Long, Long> catCounts, Map<Long, Long> mchCounts, Map<Long, Long> gCounts) {
        return new SearchFacets(
                toFacetItems(catCounts, "类目 #"),
                toFacetItems(mchCounts, "店铺 #"),
                toFacetItems(gCounts, "保障 #"));
    }

    private static List<FacetItem> toFacetItems(Map<Long, Long> counts, String prefix) {
        var list = new ArrayList<FacetItem>(counts.size());
        for (Map.Entry<Long, Long> e : counts.entrySet()) {
            list.add(new FacetItem(e.getKey(), prefix + e.getKey(), e.getValue()));
        }
        return list;
    }

    private static Map<Long, Long> parseFacetMap(JsonObject obj) {
        if (obj == null || obj.isEmpty()) {
            return Map.of();
        }
        var result = new LinkedHashMap<Long, Long>();
        for (String key : obj.fieldNames()) {
            try {
                long id = Long.parseLong(key);
                long count = ((Number) obj.getValue(key)).longValue();
                if (id > 0 && count > 0) {
                    result.put(id, count);
                }
            } catch (Exception ignored) {
                // ignore non-numeric facet keys
            }
        }
        return result;
    }

    private static Spu mapHitToSpu(JsonObject hit) {
        long createdMs = hit.getLong("createdAtEpochMs", 0L);
        long updatedMs = hit.getLong("updatedAtEpochMs", createdMs);
        return new Spu(
                hit.getLong("id"),
                hit.getString("tenantId", MallScope.DEFAULT_TENANT),
                hit.getLong("merchantId"),
                hit.getString("spuCode"),
                hit.getLong("categoryId"),
                hit.getString("title"),
                hit.getString("subtitle"),
                hit.getString("mainImageUrl"),
                ItemType.valueOf(hit.getString("itemType", "PHYSICAL")),
                SaleStatus.valueOf(hit.getString("saleStatus", "ON_SALE")),
                AuditStatus.valueOf(hit.getString("auditStatus", "APPROVED")),
                null,
                null,
                null,
                hit.getLong("minPriceCents", 0L),
                hit.getLong("maxPriceCents", 0L),
                null,
                null,
                Math.max(1L, hit.getLong("version", 1L)),
                createdMs > 0 ? Instant.ofEpochMilli(createdMs) : Instant.EPOCH,
                updatedMs > 0 ? Instant.ofEpochMilli(updatedMs) : Instant.EPOCH);
    }

    private Future<JsonObject> postJson(String path, JsonObject body) {
        HttpRequest<Buffer> req = webClient.postAbs(config.baseUrl() + path)
                .timeout(config.timeoutMs())
                .putHeader("Content-Type", "application/json");
        applyAuth(req);
        return req.sendJsonObject(body).compose(MeilisearchProductSearchPort::requireSuccessJson);
    }

    private Future<JsonObject> postJsonAllowConflict(String path, JsonObject body) {
        HttpRequest<Buffer> req = webClient.postAbs(config.baseUrl() + path)
                .timeout(config.timeoutMs())
                .putHeader("Content-Type", "application/json");
        applyAuth(req);
        return req.sendJsonObject(body).compose(resp -> {
            if ((resp.statusCode() >= 200 && resp.statusCode() < 300) || resp.statusCode() == 400 || resp.statusCode() == 409) {
                return Future.succeededFuture(safeJson(resp));
            }
            return Future.failedFuture(new IllegalStateException(
                    "Meilisearch request failed with status " + resp.statusCode() + ": " + resp.bodyAsString()));
        });
    }

    private Future<JsonObject> patchJson(String path, JsonObject body) {
        HttpRequest<Buffer> req = webClient.patchAbs(config.baseUrl() + path)
                .timeout(config.timeoutMs())
                .putHeader("Content-Type", "application/json");
        applyAuth(req);
        return req.sendJsonObject(body).compose(MeilisearchProductSearchPort::requireSuccessJson);
    }

    private Future<JsonObject> postJsonArray(String path, JsonArray body) {
        HttpRequest<Buffer> req = webClient.postAbs(config.baseUrl() + path)
                .timeout(config.timeoutMs())
                .putHeader("Content-Type", "application/json");
        applyAuth(req);
        return req.sendBuffer(body.toBuffer()).compose(MeilisearchProductSearchPort::requireSuccessJson);
    }

    private void applyAuth(HttpRequest<Buffer> req) {
        if (config.apiKey() != null) {
            req.putHeader("Authorization", "Bearer " + config.apiKey());
        }
    }

    private static Future<JsonObject> requireSuccessJson(HttpResponse<Buffer> resp) {
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            return Future.succeededFuture(safeJson(resp));
        }
        return Future.failedFuture(new IllegalStateException(
                "Meilisearch HTTP " + resp.statusCode() + ": " + resp.bodyAsString()));
    }

    private static JsonObject safeJson(HttpResponse<Buffer> resp) {
        String raw = resp.bodyAsString();
        if (raw == null || raw.isBlank()) {
            return new JsonObject();
        }
        return new JsonObject(raw);
    }
}
