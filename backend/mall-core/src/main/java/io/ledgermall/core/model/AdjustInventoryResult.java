package io.ledgermall.core.model;

import java.util.Objects;

/**
 * Result of manual inventory adjustment operation.
 */
public record AdjustInventoryResult(Inventory inventory, boolean idempotentReplay) {
    public AdjustInventoryResult {
        Objects.requireNonNull(inventory, "inventory");
    }
}
