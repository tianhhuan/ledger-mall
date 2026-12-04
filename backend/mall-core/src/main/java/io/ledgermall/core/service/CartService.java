package io.ledgermall.core.service;

import io.ledgermall.core.command.UpsertCartItemCommand;
import io.ledgermall.core.internal.DefaultCartService;
import io.ledgermall.core.model.CartView;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;

/**
 * Shopping cart service contract in mall-core.
 */
public interface CartService {
    Future<CartView> getCart(MallScope scope, long memberId);

    Future<CartView> upsertItem(MallScope scope, long memberId, UpsertCartItemCommand command);

    Future<CartView> removeItem(MallScope scope, long memberId, long skuId);

    static CartService create(Pool pool) {
        return new DefaultCartService(pool);
    }
}
