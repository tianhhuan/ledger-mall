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
import io.ledgermall.core.model.ProductSearchModels.ProductSearchResult;
import io.ledgermall.core.model.ProductSearchModels.ProductSuggestion;
import io.ledgermall.core.model.SaleStatus;
import io.ledgermall.core.model.SkuWithStock;
import io.ledgermall.core.model.Spu;
import io.ledgermall.core.model.SpuDetail;
import io.ledgermall.core.model.StoreShop;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.ProductSearchPort;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;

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

    Future<ProductSearchResult> searchStoreSpus(MallScope scope, ListStoreSpusQuery query);

    Future<List<ProductSuggestion>> suggestStoreSpus(MallScope scope, String keyword, int limit);

    Future<SpuDetail> getStoreSpuDetail(MallScope scope, long spuId);

    Future<StoreShop> getStoreShop(MallScope scope, long merchantId);

    static ProductService create(Pool pool, MerchantScopePolicy scopePolicy, GovernancePolicy governancePolicy) {
        return new DefaultProductService(pool, scopePolicy, governancePolicy, null, null);
    }

    static ProductService create(Pool pool, MerchantScopePolicy scopePolicy, GovernancePolicy governancePolicy,
                                 MallOutboxPort outboxPort, ProductSearchPort productSearchPort) {
        return new DefaultProductService(pool, scopePolicy, governancePolicy, outboxPort, productSearchPort);
    }
}
