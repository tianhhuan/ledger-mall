package io.ledgermall.core.internal;

import io.ledgermall.core.command.ListStoreSpusQuery;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ProductSearchModels.FacetItem;
import io.ledgermall.core.model.ProductSearchModels.ProductSearchResult;
import io.ledgermall.core.model.ProductSearchModels.ProductSuggestion;
import io.ledgermall.core.model.ProductSearchModels.SearchFacets;
import io.ledgermall.core.model.SearchProductDocument;
import io.ledgermall.core.model.Spu;
import io.ledgermall.core.spi.ProductSearchPort;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.query;

/**
 * Shared MySQL query, document hydration, and facet-name resolution helper for {@link ProductSearchPort}.
 */
public final class ProductSearchSupport {
    private final Pool pool;
    private final ProductRepository productRepository = new ProductRepository();
    private final GuaranteeRepository guaranteeRepository = new GuaranteeRepository();

    public ProductSearchSupport(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    public Future<ProductSearchResult> mysqlSearch(MallScope scope, ListStoreSpusQuery spec) {
        String tenantId = scope.tenantId();
        Future<PageResult<Spu>> pageFuture = productRepository.listStorefront(pool, tenantId, spec)
                .compose(page -> guaranteeRepository.attachGuarantees(pool, tenantId, page));
        Future<SearchFacets> facetsFuture = productRepository.computeStoreFacets(pool, tenantId, spec);
        return Future.all(pageFuture, facetsFuture).map(all -> new ProductSearchResult(
                all.resultAt(0),
                ProductSearchPort.ENGINE_MYSQL,
                all.resultAt(1)));
    }

    public Future<List<ProductSuggestion>> mysqlSuggest(MallScope scope, String keyword, int limit) {
        return productRepository.suggestStorefront(pool, scope.tenantId(), keyword, limit);
    }

    public Future<Long> countAllSpus(String tenantId) {
        return productRepository.countAllSpus(pool, tenantId);
    }

    public Future<List<SearchProductDocument>> loadSearchDocumentsBySpuIds(String tenantId, List<Long> spuIds) {
        return productRepository.loadSearchDocumentsBySpuIds(pool, tenantId, spuIds);
    }

    public Future<List<SearchProductDocument>> loadSearchDocumentBatch(String tenantId, long afterSpuId, int limit) {
        return productRepository.loadSearchDocumentBatch(pool, tenantId, afterSpuId, limit);
    }

    public Future<SearchFacets> resolveFacetNames(
            String tenantId,
            Map<Long, Long> categoryCounts,
            Map<Long, Long> merchantCounts,
            Map<Long, Long> guaranteeCounts) {
        Future<List<FacetItem>> catFuture = resolveNames(
                "SELECT id, name FROM mall_category WHERE tenant_id = ? AND status = 'ACTIVE' AND id IN (%s)",
                tenantId, categoryCounts);
        Future<List<FacetItem>> mchFuture = resolveNames(
                "SELECT id, merchant_name AS name FROM mall_merchant WHERE tenant_id = ? AND id IN (%s)",
                tenantId, merchantCounts);
        Future<List<FacetItem>> gFuture = resolveNames(
                "SELECT id, name FROM mall_guarantee_service WHERE tenant_id = ? AND status = 'ACTIVE' AND id IN (%s)",
                tenantId, guaranteeCounts);
        return Future.all(catFuture, mchFuture, gFuture)
                .map(all -> new SearchFacets(all.resultAt(0), all.resultAt(1), all.resultAt(2)));
    }

    private Future<List<FacetItem>> resolveNames(String sqlTemplate, String tenantId, Map<Long, Long> counts) {
        if (counts == null || counts.isEmpty()) {
            return Future.succeededFuture(List.of());
        }
        var ids = new ArrayList<>(counts.keySet());
        String marks = String.join(",", Collections.nCopies(ids.size(), "?"));
        var args = new ArrayList<Object>(ids.size() + 1);
        args.add(tenantId);
        args.addAll(ids);
        return query(pool, sqlTemplate.formatted(marks), args.toArray()).map(rs -> {
            Map<Long, String> names = new LinkedHashMap<>();
            for (Row row : rs) {
                names.put(row.getLong("id"), row.getString("name"));
            }
            var result = new ArrayList<FacetItem>();
            for (Map.Entry<Long, Long> entry : counts.entrySet()) {
                String name = names.get(entry.getKey());
                if (name != null) {
                    result.add(new FacetItem(entry.getKey(), name, entry.getValue()));
                }
            }
            return result;
        });
    }
}
