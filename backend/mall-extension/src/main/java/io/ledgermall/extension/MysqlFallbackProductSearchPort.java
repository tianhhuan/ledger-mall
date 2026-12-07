package io.ledgermall.extension;

import io.ledgermall.core.command.ListStoreSpusQuery;
import io.ledgermall.core.internal.ProductSearchSupport;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.ProductSearchModels.ProductSearchResult;
import io.ledgermall.core.model.ProductSearchModels.ProductSuggestion;
import io.ledgermall.core.model.SearchProductDocument;
import io.ledgermall.core.spi.ProductSearchPort;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;
import java.util.Objects;

/**
 * MySQL-backed fallback implementation of {@link ProductSearchPort} when {@code SEARCH_ENGINE=MYSQL}
 * or when Meilisearch is unavailable.
 */
public final class MysqlFallbackProductSearchPort implements ProductSearchPort {
    private final ProductSearchSupport support;

    public MysqlFallbackProductSearchPort(Pool pool) {
        this(new ProductSearchSupport(Objects.requireNonNull(pool, "pool")));
    }

    public MysqlFallbackProductSearchPort(ProductSearchSupport support) {
        this.support = Objects.requireNonNull(support, "support");
    }

    @Override
    public String engineName() {
        return ENGINE_MYSQL;
    }

    @Override
    public Future<ProductSearchResult> search(MallScope scope, ListStoreSpusQuery query) {
        return support.mysqlSearch(scope, query);
    }

    @Override
    public Future<List<ProductSuggestion>> suggest(MallScope scope, String keyword, int limit) {
        return support.mysqlSuggest(scope, keyword, limit);
    }

    @Override
    public Future<Void> upsert(SearchProductDocument document) {
        return Future.succeededFuture();
    }

    @Override
    public Future<Void> upsertBatch(List<SearchProductDocument> documents) {
        return Future.succeededFuture();
    }

    @Override
    public Future<Void> delete(String tenantId, long spuId) {
        return Future.succeededFuture();
    }

    @Override
    public Future<Void> ensureIndex() {
        return Future.succeededFuture();
    }
}
