package io.ledgermall.core.model;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Standard Product Unit (SPU) aggregate header.
 */
public record Spu(
        long id,
        String tenantId,
        long merchantId,
        String spuCode,
        long categoryId,
        String title,
        String subtitle,
        String mainImageUrl,
        ItemType itemType,
        SaleStatus saleStatus,
        AuditStatus auditStatus,
        String auditRemark,
        String auditedBy,
        Instant auditedAt,
        long minPriceCents,
        long maxPriceCents,
        Long shippingTemplateId,
        Map<String, Object> attributes,
        long version,
        Instant createdAt,
        Instant updatedAt,
        List<GuaranteeService> guarantees) {
    public Spu {
        if (id <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "id", "id must be positive");
        Objects.requireNonNull(tenantId, "tenantId");
        if (merchantId <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
        Objects.requireNonNull(spuCode, "spuCode");
        if (categoryId <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "categoryId", "categoryId must be positive");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(itemType, "itemType");
        Objects.requireNonNull(saleStatus, "saleStatus");
        Objects.requireNonNull(auditStatus, "auditStatus");
        if (minPriceCents < 0 || maxPriceCents < minPriceCents) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "price",
                    "minPriceCents must be >= 0 and <= maxPriceCents");
        }
        attributes = attributes == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
        if (version < 1) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "version", "version must be >= 1");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        guarantees = guarantees == null ? List.of() : List.copyOf(guarantees);
    }

    public Spu(
            long id,
            String tenantId,
            long merchantId,
            String spuCode,
            long categoryId,
            String title,
            String subtitle,
            String mainImageUrl,
            ItemType itemType,
            SaleStatus saleStatus,
            AuditStatus auditStatus,
            String auditRemark,
            String auditedBy,
            Instant auditedAt,
            long minPriceCents,
            long maxPriceCents,
            Long shippingTemplateId,
            Map<String, Object> attributes,
            long version,
            Instant createdAt,
            Instant updatedAt) {
        this(id, tenantId, merchantId, spuCode, categoryId, title, subtitle, mainImageUrl,
                itemType, saleStatus, auditStatus, auditRemark, auditedBy, auditedAt,
                minPriceCents, maxPriceCents, shippingTemplateId, attributes, version,
                createdAt, updatedAt, List.of());
    }

    public Spu withGuarantees(List<GuaranteeService> attached) {
        return new Spu(id, tenantId, merchantId, spuCode, categoryId, title, subtitle, mainImageUrl,
                itemType, saleStatus, auditStatus, auditRemark, auditedBy, auditedAt,
                minPriceCents, maxPriceCents, shippingTemplateId, attributes, version,
                createdAt, updatedAt, attached);
    }
}
