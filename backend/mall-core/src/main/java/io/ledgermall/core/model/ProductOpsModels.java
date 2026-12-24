package io.ledgermall.core.model;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Admin/merchant product operations models: spec templates, SKU matrix preview, copy draft and batch sale status.
 */
public final class ProductOpsModels {
    private ProductOpsModels() {}

    public record SpecDimension(String name, List<String> values) {
        public SpecDimension {
            Objects.requireNonNull(name, "name");
            values = values == null ? List.of() : List.copyOf(values);
        }
    }

    public record SpecTemplate(long id, String tenantId, long merchantId, String name,
                               List<SpecDimension> dimensions, Long createdBy, long version,
                               Instant createdAt, Instant updatedAt) {
        public SpecTemplate {
            dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
        }
    }

    public record SpecMatrixItem(Map<String, Object> spec, String specKey) {}

    public record SpecMatrixPreview(List<SpecDimension> dimensions, List<SpecMatrixItem> items) {
        public SpecMatrixPreview {
            dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    public record BatchSaleItemInput(long spuId, Long expectedVersion) {}

    public record BatchSaleItemResult(long spuId, boolean success, String errorCode,
                                      String errorMessage, Long currentVersion) {}

    public record BatchSaleResult(List<BatchSaleItemResult> items, int successCount, int failedCount) {
        public BatchSaleResult {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }
}
