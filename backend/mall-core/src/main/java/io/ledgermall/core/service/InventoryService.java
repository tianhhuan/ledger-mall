package io.ledgermall.core.service;

import io.ledgermall.core.command.AdjustInventoryCommand;
import io.ledgermall.core.command.ConfirmInventoryCommand;
import io.ledgermall.core.command.ReleaseInventoryCommand;
import io.ledgermall.core.command.ReserveInventoryCommand;
import io.ledgermall.core.command.RestockInventoryCommand;
import io.ledgermall.core.internal.DefaultInventoryService;
import io.ledgermall.core.model.AdjustInventoryResult;
import io.ledgermall.core.model.Inventory;
import io.ledgermall.core.model.InventoryLog;
import io.ledgermall.core.model.InventoryReservationResult;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlConnection;

/**
 * Anti-oversell inventory reservation, confirmation, release, and adjustment contract.
 */
public interface InventoryService {
    Future<InventoryReservationResult> reserve(MallScope scope, ReserveInventoryCommand command);

    Future<InventoryReservationResult> reserveWithConnection(
            SqlConnection conn, MallScope scope, ReserveInventoryCommand command);

    Future<InventoryReservationResult> confirm(MallScope scope, ConfirmInventoryCommand command);

    Future<InventoryReservationResult> confirmWithConnection(
            SqlConnection conn, MallScope scope, ConfirmInventoryCommand command);

    Future<InventoryReservationResult> release(MallScope scope, ReleaseInventoryCommand command);

    Future<InventoryReservationResult> releaseWithConnection(
            SqlConnection conn, MallScope scope, ReleaseInventoryCommand command);

    Future<Void> restockWithConnection(
            SqlConnection conn, MallScope scope, RestockInventoryCommand command);

    Future<AdjustInventoryResult> adjustAvailable(MallScope scope, AdjustInventoryCommand command);

    Future<Inventory> getBySkuId(MallScope scope, long skuId);

    Future<PageResult<InventoryLog>> listLogs(MallScope scope, long skuId, int page, int pageSize);

    static InventoryService create(Pool pool, MerchantScopePolicy scopePolicy) {
        return new DefaultInventoryService(pool, scopePolicy);
    }
}
