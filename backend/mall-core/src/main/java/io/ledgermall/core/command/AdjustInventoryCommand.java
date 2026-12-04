package io.ledgermall.core.command;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;

public record AdjustInventoryCommand(
        long skuId,
        long deltaQty,
        String idempotencyKey,
        String bizNo,
        String remark) {
    public AdjustInventoryCommand {
        if (skuId <= 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "skuId", "skuId must be positive");
        }
        if (deltaQty == 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "deltaQty", "deltaQty must be non-zero");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "idempotencyKey", "idempotencyKey is required");
        }
    }
}
