package io.ledgermall.core.service;

import io.ledgermall.core.internal.DefaultFavoriteService;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.Spu;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;

public interface FavoriteService {

    static FavoriteService create(Pool pool) {
        return new DefaultFavoriteService(pool);
    }

    Future<PageResult<Spu>> listMyFavorites(MallScope scope, long memberId, int page, int pageSize);

    Future<Boolean> isFavorited(MallScope scope, long memberId, long spuId);

    Future<Boolean> addFavorite(MallScope scope, long memberId, long spuId);

    Future<Boolean> removeFavorite(MallScope scope, long memberId, long spuId);
}
