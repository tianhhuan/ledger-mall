package io.ledgermall.b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.OrderSplitStrategy;
import io.vertx.core.Future;
import java.util.List;

/**
 * B2C order split strategy: collapses all checkout lines into a single self-operated order group.
 */
public final class B2cOrderSplitStrategy implements OrderSplitStrategy {
    @Override
    public Future<OrderSplitPlan> split(MallScope scope, List<OrderLineSpec> lines) {
        if (scope == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope", "scope is required"));
        }
        if (lines == null || lines.isEmpty()) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "lines",
                    "Order lines must not be empty"));
        }
        long total = 0L;
        for (OrderLineSpec line : lines) {
            total = Math.addExact(total, line.subtotalCents());
        }
        var group = new OrderSplitGroup(B2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID, lines, total);
        return Future.succeededFuture(new OrderSplitPlan(List.of(group), total));
    }
}
