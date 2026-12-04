package io.ledgermall.core.model;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import java.util.Objects;

/**
 * SKU paired with its current inventory snapshot.
 */
public record SkuWithStock(Sku sku, long availableQty, long reservedQty, long soldQty) {
    public SkuWithStock {
        Objects.requireNonNull(sku, "sku");
        if (availableQty < 0 || reservedQty < 0 || soldQty < 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "qty", "Inventory quantities must be >= 0");
        }
    }
}
