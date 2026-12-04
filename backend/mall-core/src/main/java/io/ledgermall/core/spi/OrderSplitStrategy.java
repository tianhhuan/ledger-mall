package io.ledgermall.core.spi;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import java.util.List;
import java.util.Objects;

/**
 * SPI governing how checkout order lines are grouped into merchant orders.
 */
public interface OrderSplitStrategy {
    Future<OrderSplitPlan> split(MallScope scope, List<OrderLineSpec> lines);

    record OrderLineSpec(long skuId, long merchantId, long unitPriceCents, int quantity, long subtotalCents) {
        public OrderLineSpec {
            if (skuId <= 0) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "skuId", "skuId must be positive");
            if (merchantId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
            }
            if (unitPriceCents < 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "unitPriceCents", "unitPriceCents must be >= 0");
            }
            if (quantity <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "quantity", "quantity must be > 0");
            }
            if (subtotalCents != Math.multiplyExact(unitPriceCents, quantity)) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "subtotalCents",
                        "subtotalCents must equal unitPriceCents * quantity");
            }
        }
    }

    record OrderSplitGroup(long merchantId, List<OrderLineSpec> lines, long subtotalCents) {
        public OrderSplitGroup {
            if (merchantId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
            }
            lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
            if (lines.isEmpty()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "lines", "group lines must not be empty");
            }
            long expected = 0L;
            for (OrderLineSpec line : lines) {
                expected = Math.addExact(expected, line.subtotalCents());
            }
            if (subtotalCents != expected) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "subtotalCents",
                        "group subtotalCents does not match sum of lines");
            }
        }
    }

    record OrderSplitPlan(List<OrderSplitGroup> groups, long totalSubtotalCents) {
        public OrderSplitPlan {
            groups = List.copyOf(Objects.requireNonNull(groups, "groups"));
            if (groups.isEmpty()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "groups", "groups must not be empty");
            }
            long expected = 0L;
            for (OrderSplitGroup group : groups) {
                expected = Math.addExact(expected, group.subtotalCents());
            }
            if (totalSubtotalCents != expected) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "totalSubtotalCents",
                        "totalSubtotalCents does not match sum of groups");
            }
        }
    }
}
