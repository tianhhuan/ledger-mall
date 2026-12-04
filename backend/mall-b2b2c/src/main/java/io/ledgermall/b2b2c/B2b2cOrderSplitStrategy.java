package io.ledgermall.b2b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.OrderSplitStrategy;
import io.vertx.core.Future;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * B2B2C order split strategy: groups order lines by merchantId in ascending order.
 */
public final class B2b2cOrderSplitStrategy implements OrderSplitStrategy {
    @Override
    public Future<OrderSplitPlan> split(MallScope scope, List<OrderLineSpec> lines) {
        if (scope == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope", "scope is required"));
        }
        if (lines == null || lines.isEmpty()) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "lines",
                    "Order lines must not be empty"));
        }
        var grouped = new TreeMap<Long, List<OrderLineSpec>>();
        long total = 0L;
        for (OrderLineSpec line : lines) {
            grouped.computeIfAbsent(line.merchantId(), ignored -> new ArrayList<>()).add(line);
            total = Math.addExact(total, line.subtotalCents());
        }
        var groups = new ArrayList<OrderSplitGroup>(grouped.size());
        for (var entry : grouped.entrySet()) {
            long groupSubtotal = 0L;
            for (OrderLineSpec line : entry.getValue()) {
                groupSubtotal = Math.addExact(groupSubtotal, line.subtotalCents());
            }
            groups.add(new OrderSplitGroup(entry.getKey(), entry.getValue(), groupSubtotal));
        }
        return Future.succeededFuture(new OrderSplitPlan(groups, total));
    }
}
