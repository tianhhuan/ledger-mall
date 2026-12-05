package io.ledgermall.core.spi;

import io.vertx.core.Future;
import io.vertx.sqlclient.SqlConnection;
import java.util.List;
import java.util.Objects;

/**
 * Transactional lifecycle hook SPI invoked inside the committing database transaction
 * of order completion and after-sale refund settlement.
 */
public interface OrderLifecycleHook {
    OrderLifecycleHook NOOP = new OrderLifecycleHook() {};

    default Future<Void> onOrderCompleted(SqlConnection conn, OrderCompletionEvent event) {
        return Future.succeededFuture();
    }

    default Future<Void> onAfterSaleRefunded(SqlConnection conn, AfterSaleRefundEvent event) {
        return Future.succeededFuture();
    }

    record OrderCompletionEvent(
            String tenantId,
            long orderId,
            String orderNo,
            long memberId,
            long merchantId,
            long paidAmountCents,
            long settledCommissionCents,
            List<OrderCompletionItem> items) {
        public OrderCompletionEvent {
            Objects.requireNonNull(tenantId, "tenantId");
            Objects.requireNonNull(orderNo, "orderNo");
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    record OrderCompletionItem(
            long orderItemId,
            long spuId,
            long skuId,
            int quantity,
            int refundedQty,
            long payableAmountCents,
            long refundedAmountCents) {}

    record AfterSaleRefundEvent(
            String tenantId,
            long afterSaleId,
            String afterSaleNo,
            long orderId,
            String orderNo,
            long memberId,
            long merchantId,
            long refundAmountCents,
            long orderPaidAmountCents,
            boolean orderSettled) {
        public AfterSaleRefundEvent {
            Objects.requireNonNull(tenantId, "tenantId");
            Objects.requireNonNull(afterSaleNo, "afterSaleNo");
            Objects.requireNonNull(orderNo, "orderNo");
        }
    }
}
