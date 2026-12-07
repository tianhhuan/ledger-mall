package io.ledgermall.core.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Models for storefront product search, faceting, suggestions, and index rebuild jobs.
 */
public final class ProductSearchModels {
    private ProductSearchModels() {}

    public record FacetItem(long id, String name, long count) {}

    public record SearchFacets(
            List<FacetItem> categories,
            List<FacetItem> merchants,
            List<FacetItem> guarantees) {
        public SearchFacets {
            categories = categories == null ? List.of() : List.copyOf(categories);
            merchants = merchants == null ? List.of() : List.copyOf(merchants);
            guarantees = guarantees == null ? List.of() : List.copyOf(guarantees);
        }

        public static SearchFacets empty() {
            return new SearchFacets(List.of(), List.of(), List.of());
        }
    }

    public record ProductSearchResult(
            PageResult<Spu> page,
            String engine,
            SearchFacets facets) {
        public ProductSearchResult {
            Objects.requireNonNull(page, "page");
            Objects.requireNonNull(engine, "engine");
            facets = facets == null ? SearchFacets.empty() : facets;
        }
    }

    public record ProductSuggestion(
            long spuId,
            String title,
            long minPriceCents,
            String mainImageUrl) {}

    public record SearchRebuildJob(
            String jobNo,
            String tenantId,
            String idempotencyKey,
            String engine,
            String status,
            long totalCount,
            long processedCount,
            long syncedCount,
            long deletedCount,
            long failedCount,
            String lastError,
            Instant startedAt,
            Instant finishedAt,
            Instant createdAt,
            Instant updatedAt) {}
}
