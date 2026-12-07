package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

/**
 * Search index document for an SPU. Always carries tenantId, merchantId, saleStatus, and auditStatus
 * to enforce strict multi-tenant and sellable-state isolation.
 */
public record SearchProductDocument(
        long id,
        String tenantId,
        long merchantId,
        String merchantName,
        String spuCode,
        long categoryId,
        List<Long> categoryIds,
        String categoryName,
        String title,
        String subtitle,
        String mainImageUrl,
        ItemType itemType,
        SaleStatus saleStatus,
        AuditStatus auditStatus,
        long minPriceCents,
        long maxPriceCents,
        long salesCount,
        long reviewCount,
        int ratingAvgX100,
        List<Long> guaranteeIds,
        List<String> guaranteeNames,
        long version,
        long createdAtEpochMs,
        long updatedAtEpochMs) {
    public SearchProductDocument {
        if (id <= 0) throw new IllegalArgumentException("id must be positive");
        Objects.requireNonNull(tenantId, "tenantId");
        if (merchantId <= 0) throw new IllegalArgumentException("merchantId must be positive");
        Objects.requireNonNull(spuCode, "spuCode");
        if (categoryId <= 0) throw new IllegalArgumentException("categoryId must be positive");
        categoryIds = categoryIds == null ? List.of(categoryId) : List.copyOf(categoryIds);
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(itemType, "itemType");
        Objects.requireNonNull(saleStatus, "saleStatus");
        Objects.requireNonNull(auditStatus, "auditStatus");
        guaranteeIds = guaranteeIds == null ? List.of() : List.copyOf(guaranteeIds);
        guaranteeNames = guaranteeNames == null ? List.of() : List.copyOf(guaranteeNames);
    }

    public boolean isSellable() {
        return saleStatus == SaleStatus.ON_SALE && auditStatus == AuditStatus.APPROVED;
    }
}
