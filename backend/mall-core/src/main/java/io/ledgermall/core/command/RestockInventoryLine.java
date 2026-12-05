package io.ledgermall.core.command;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;

public record RestockInventoryLine(long skuId, long qty) {
    public RestockInventoryLine {
        if (skuId <= 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "skuId", "skuId must be positive");
        }
        if (qty <= 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "qty", "qty must be positive");
        }
    }
}
