package io.ledgermall.core.spi;

import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.vertx.core.Future;
import io.vertx.sqlclient.SqlConnection;
import java.util.List;
import java.util.Map;

/**
 * Transactional SPI hook for two-level distribution freeze on order completion
 * and release/absorption on after-sale refunds.
 */
public interface DistributionHook {

    DistributionHook NOOP = new DistributionHook() {};

    default Future<List<AccountSpec>> prepareOrderCompletionAccounts(MallScope scope, MallOrder order,
                                                                     PayOrder payOrder, List<OrderItem> items) {
        return Future.succeededFuture(List.of());
    }

    default Future<Void> onOrderCompleted(SqlConnection conn, MallScope scope, MallOrder order,
                                          PayOrder payOrder, List<OrderItem> items,
                                          Map<String, String> resolvedAccounts) {
        return Future.succeededFuture();
    }

    default Future<List<AccountSpec>> prepareAfterSaleRefundAccounts(MallScope scope, MallOrder order, AfterSale as) {
        return Future.succeededFuture(List.of());
    }

    default Future<Void> onAfterSaleRefunded(SqlConnection conn, MallScope scope, MallOrder order, AfterSale as,
                                             Map<String, String> resolvedAccounts) {
        return Future.succeededFuture();
    }

    default Future<Void> onAfterSaleInFlightResolved(SqlConnection conn, MallScope scope, MallOrder order) {
        return Future.succeededFuture();
    }
}
