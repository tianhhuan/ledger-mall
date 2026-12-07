package io.ledgermall.core.spi;

import io.ledgermall.core.command.ListStoreSpusQuery;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.ProductSearchModels.ProductSearchResult;
import io.ledgermall.core.model.ProductSearchModels.ProductSuggestion;
import io.ledgermall.core.model.SearchProductDocument;
import io.vertx.core.Future;
import java.util.List;

/**
 * SPI for product full-text search, faceted filtering, autocomplete suggestions, and index synchronization.
 */
public interface ProductSearchPort {
    String ENGINE_MEILISEARCH = "MEILISEARCH";
    String ENGINE_MYSQL = "MYSQL";

    String engineName();

    Future<ProductSearchResult> search(MallScope scope, ListStoreSpusQuery query);

    Future<List<ProductSuggestion>> suggest(MallScope scope, String keyword, int limit);

    Future<Void> upsert(SearchProductDocument document);

    Future<Void> upsertBatch(List<SearchProductDocument> documents);

    Future<Void> delete(String tenantId, long spuId);

    Future<Void> ensureIndex();
}
