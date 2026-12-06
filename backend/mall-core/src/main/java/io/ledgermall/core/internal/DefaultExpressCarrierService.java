package io.ledgermall.core.internal;

import io.ledgermall.core.model.ExpressCarrier;
import io.ledgermall.core.service.ExpressCarrierService;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;
import java.util.Objects;

public final class DefaultExpressCarrierService implements ExpressCarrierService {
    private final Pool pool;
    private final ExpressCarrierRepository repository = new ExpressCarrierRepository();

    public DefaultExpressCarrierService(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    @Override
    public Future<List<ExpressCarrier>> listCarriers(String keyword, boolean showOnly) {
        return repository.listCarriers(pool, keyword, showOnly);
    }
}
