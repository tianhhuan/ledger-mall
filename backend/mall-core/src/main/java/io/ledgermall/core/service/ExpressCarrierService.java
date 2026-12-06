package io.ledgermall.core.service;

import io.ledgermall.core.internal.DefaultExpressCarrierService;
import io.ledgermall.core.model.ExpressCarrier;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;

public interface ExpressCarrierService {

    static ExpressCarrierService create(Pool pool) {
        return new DefaultExpressCarrierService(pool);
    }

    Future<List<ExpressCarrier>> listCarriers(String keyword, boolean showOnly);
}
