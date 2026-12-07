package io.ledgermall.core.service;

import io.ledgermall.core.command.CreateGuaranteeCommand;
import io.ledgermall.core.command.UpdateGuaranteeCommand;
import io.ledgermall.core.internal.DefaultGuaranteeCatalogService;
import io.ledgermall.core.model.GuaranteeService;
import io.ledgermall.core.model.GuaranteeServiceStatus;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.SpuDetail;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;
import java.util.Map;

/**
 * Standard guarantee service catalog and SPU guarantee badge association contract.
 */
public interface GuaranteeCatalogService {
    Future<List<GuaranteeService>> listStoreGuarantees(MallScope scope);

    Future<List<GuaranteeService>> listAdminGuarantees(MallScope scope, GuaranteeServiceStatus status);

    Future<GuaranteeService> createGuarantee(MallScope scope, CreateGuaranteeCommand command);

    Future<GuaranteeService> updateGuarantee(MallScope scope, UpdateGuaranteeCommand command);

    Future<SpuDetail> bindSpuGuarantees(MallScope scope, long spuId, List<Long> guaranteeIds);

    Future<Map<Long, List<GuaranteeService>>> listGuaranteesBySpuIds(String tenantId, List<Long> spuIds);

    static GuaranteeCatalogService create(Pool pool, MerchantScopePolicy scopePolicy) {
        return new DefaultGuaranteeCatalogService(pool, scopePolicy, null);
    }

    static GuaranteeCatalogService create(Pool pool, MerchantScopePolicy scopePolicy, MallOutboxPort outboxPort) {
        return new DefaultGuaranteeCatalogService(pool, scopePolicy, outboxPort);
    }
}
