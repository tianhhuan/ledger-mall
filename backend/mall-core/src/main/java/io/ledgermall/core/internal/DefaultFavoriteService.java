package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.Spu;
import io.ledgermall.core.service.FavoriteService;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultFavoriteService implements FavoriteService {
    private final Pool pool;
    private final FavoriteRepository repository = new FavoriteRepository();
    private final ProductRepository productRepository = new ProductRepository();

    public DefaultFavoriteService(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    @Override
    public Future<PageResult<Spu>> listMyFavorites(MallScope scope, long memberId, int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            return repository.listByMember(pool, scope.tenantId(), memberId, page, pageSize);
        });
    }

    @Override
    public Future<Boolean> isFavorited(MallScope scope, long memberId, long spuId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            require(spuId > 0L, "spuId", "spuId must be positive");
            return repository.exists(pool, scope.tenantId(), memberId, spuId);
        });
    }

    @Override
    public Future<Boolean> addFavorite(MallScope scope, long memberId, long spuId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            require(spuId > 0L, "spuId", "spuId must be positive");
            return productRepository.findStoreSpuById(pool, scope.tenantId(), spuId).compose(spu -> {
                if (spu == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.SPU_NOT_FOUND, "spuId", "Storefront SPU not found: " + spuId));
                }
                return pool.withTransaction(conn -> repository.insertIgnore(conn, scope.tenantId(), memberId, spuId))
                        .map(ignored -> true);
            });
        });
    }

    @Override
    public Future<Boolean> removeFavorite(MallScope scope, long memberId, long spuId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            require(spuId > 0L, "spuId", "spuId must be positive");
            return pool.withTransaction(conn -> repository.delete(conn, scope.tenantId(), memberId, spuId))
                    .map(ignored -> false);
        });
    }
}
