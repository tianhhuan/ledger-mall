package io.ledgermall.core.command;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record CreateSkuSpec(
        String skuCode,
        String skuName,
        Map<String, Object> spec,
        long salePriceCents,
        long marketPriceCents,
        long costPriceCents,
        int weightGrams,
        String warehouseCode,
        long initialStock) {
    public CreateSkuSpec {
        spec = spec == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(spec));
        if (salePriceCents < 0 || marketPriceCents < 0 || costPriceCents < 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "price", "SKU prices must be >= 0");
        }
        if (weightGrams < 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "weightGrams", "weightGrams must be >= 0");
        }
        if (initialStock < 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "initialStock", "initialStock must be >= 0");
        }
    }
}
