package io.ledgermall.core.spi;

import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.sqlclient.SqlConnection;
import java.util.Map;
import java.util.Objects;

/**
 * Transactional SPI hook invoked inside the committing DB transaction for B2B2C merchant clawback
 * advances (arbitration refunds exceeding available payable balance) and automatic settlement debt offsets.
 */
public interface MerchantDebtHook {
    MerchantDebtHook NOOP = new MerchantDebtHook() {};

    default Future<Void> onClawbackAdvanced(SqlConnection conn, ClawbackAdvanceEvent event) {
        return Future.succeededFuture();
    }

    default Future<Long> offsetDebtOnOrderSettled(SqlConnection conn, OrderSettledDebtEvent event) {
        return Future.succeededFuture(0L);
    }

    record ClawbackAdvanceEvent(
            MallScope scope,
            String tenantId,
            long merchantId,
            long afterSaleId,
            String afterSaleNo,
            long orderId,
            String orderNo,
            long advanceCents,
            String currency,
            Long operatorId) {
        public ClawbackAdvanceEvent {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(tenantId, "tenantId");
            Objects.requireNonNull(afterSaleNo, "afterSaleNo");
            Objects.requireNonNull(orderNo, "orderNo");
            Objects.requireNonNull(currency, "currency");
        }
    }

    record OrderSettledDebtEvent(
            MallScope scope,
            String tenantId,
            long merchantId,
            long orderId,
            String orderNo,
            long merchantNetPayableCents,
            String currency,
            Map<String, String> resolvedAccounts) {
        public OrderSettledDebtEvent {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(tenantId, "tenantId");
            Objects.requireNonNull(orderNo, "orderNo");
            Objects.requireNonNull(currency, "currency");
            resolvedAccounts = resolvedAccounts == null ? Map.of() : Map.copyOf(resolvedAccounts);
        }
    }
}
