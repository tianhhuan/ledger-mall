package io.ledgermall.core.model;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Stock Keeping Unit (SKU) variant belonging to an SPU.
 */
public record Sku(
        long id,
        String tenantId,
        long merchantId,
        long spuId,
        String skuCode,
        String skuName,
        Map<String, Object> spec,
        String specHash,
        long salePriceCents,
        long marketPriceCents,
        long costPriceCents,
        int weightGrams,
        String warehouseCode,
        SkuStatus status,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public Sku {
        if (id <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "id", "id must be positive");
        Objects.requireNonNull(tenantId, "tenantId");
        if (merchantId <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
        if (spuId <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "spuId", "spuId must be positive");
        Objects.requireNonNull(skuCode, "skuCode");
        Objects.requireNonNull(skuName, "skuName");
        spec = spec == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(spec));
        Objects.requireNonNull(specHash, "specHash");
        if (salePriceCents < 0 || marketPriceCents < 0 || costPriceCents < 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "price", "SKU prices must be >= 0");
        }
        if (weightGrams < 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "weightGrams", "weightGrams must be >= 0");
        }
        Objects.requireNonNull(warehouseCode, "warehouseCode");
        Objects.requireNonNull(status, "status");
        if (version < 1) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "version", "version must be >= 1");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
