package io.ledgermall.core.service;

import io.ledgermall.core.command.AddSkuCommand;
import io.ledgermall.core.command.AuditSpuCommand;
import io.ledgermall.core.command.CreateSpuCommand;
import io.ledgermall.core.command.ListAdminSpusQuery;
import io.ledgermall.core.command.ListStoreSpusQuery;
import io.ledgermall.core.command.UpdateSpuCommand;
import io.ledgermall.core.internal.DefaultProductService;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.SaleStatus;
import io.ledgermall.core.model.SkuWithStock;
import io.ledgermall.core.model.Spu;
import io.ledgermall.core.model.SpuDetail;
import io.ledgermall.core.model.StoreShop;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;

/**
 * Product SPU/SKU lifecycle, dual-path publish/audit governance, and storefront query contract.
 */
public interface ProductService {
    Future<SpuDetail> createSpu(MallScope scope, CreateSpuCommand command);

    Future<SpuDetail> updateSpu(MallScope scope, UpdateSpuCommand command);

    Future<SkuWithStock> addSku(MallScope scope, AddSkuCommand command);

    Future<SpuDetail> publishSpu(MallScope scope, long spuId);

    Future<SpuDetail> auditSpu(MallScope scope, AuditSpuCommand command);

    Future<SpuDetail> changeSaleStatus(MallScope scope, long spuId, SaleStatus targetStatus);

    Future<SpuDetail> getAdminSpu(MallScope scope, long spuId);

    Future<PageResult<Spu>> listAdminSpus(MallScope scope, ListAdminSpusQuery query);

    Future<PageResult<Spu>> listStoreSpus(MallScope scope, ListStoreSpusQuery query);

    Future<SpuDetail> getStoreSpuDetail(MallScope scope, long spuId);

    Future<StoreShop> getStoreShop(MallScope scope, long merchantId);

    static ProductService create(Pool pool, MerchantScopePolicy scopePolicy, GovernancePolicy governancePolicy) {
        return new DefaultProductService(pool, scopePolicy, governancePolicy);
    }
}
