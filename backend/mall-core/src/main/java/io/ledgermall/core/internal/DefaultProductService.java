package io.ledgermall.core.internal;

import io.ledgermall.core.command.AddSkuCommand;
import io.ledgermall.core.command.AuditSpuCommand;
import io.ledgermall.core.command.CreateSkuSpec;
import io.ledgermall.core.command.CreateSpuCommand;
import io.ledgermall.core.command.ListAdminSpusQuery;
import io.ledgermall.core.command.ListStoreSpusQuery;
import io.ledgermall.core.command.UpdateSpuCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AuditDecision;
import io.ledgermall.core.model.AuditStatus;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ProductSearchModels.ProductSearchResult;
import io.ledgermall.core.model.ProductSearchModels.ProductSuggestion;
import io.ledgermall.core.model.SaleStatus;
import io.ledgermall.core.model.ShippingTemplateStatus;
import io.ledgermall.core.model.SkuWithStock;
import io.ledgermall.core.model.SpecHash;
import io.ledgermall.core.model.Spu;
import io.ledgermall.core.model.SpuDetail;
import io.ledgermall.core.model.StoreShop;
import io.ledgermall.core.service.ProductService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.GovernancePolicy.MerchantOperationType;
import io.ledgermall.core.spi.GovernancePolicy.ProductPublishContext;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.ProductSearchPort;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

/**
 * Default reactive implementation of {@link ProductService}.
 */
public final class DefaultProductService implements ProductService {
    private static final String DEFAULT_WAREHOUSE = "DEFAULT";

    private final Pool pool;
    private final MerchantScopePolicy scopePolicy;
    private final GovernancePolicy governancePolicy;
    private final SqlMerchantGuard merchantGuard;
    private final ProductRepository repository = new ProductRepository();
    private final ShippingTemplateRepository shippingTemplateRepository = new ShippingTemplateRepository();
    private final GuaranteeRepository guaranteeRepository = new GuaranteeRepository();
    private final ProductSearchSupport searchSupport;
    private final MallOutboxPort outboxPort;
    private final ProductSearchPort productSearchPort;

    public DefaultProductService(Pool pool, MerchantScopePolicy scopePolicy, GovernancePolicy governancePolicy) {
        this(pool, scopePolicy, governancePolicy, null, null);
    }

    public DefaultProductService(Pool pool, MerchantScopePolicy scopePolicy, GovernancePolicy governancePolicy,
                                 MallOutboxPort outboxPort, ProductSearchPort productSearchPort) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.scopePolicy = Objects.requireNonNull(scopePolicy, "scopePolicy");
        this.governancePolicy = Objects.requireNonNull(governancePolicy, "governancePolicy");
        this.merchantGuard = new SqlMerchantGuard(scopePolicy);
        this.searchSupport = new ProductSearchSupport(pool);
        this.outboxPort = outboxPort;
        this.productSearchPort = productSearchPort;
    }

    @Override
    public Future<SpuDetail> createSpu(MallScope scope, CreateSpuCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            String spuCode = requireNonBlank(command.spuCode(), "spuCode", 64);
            require(command.categoryId() > 0, "categoryId", "categoryId must be positive");
            String title = requireNonBlank(command.title(), "title", 200);
            String subtitle = normalizeOptional(command.subtitle(), "subtitle", 300);
            String mainImageUrl = normalizeOptional(command.mainImageUrl(), "mainImageUrl", 512);
            require(command.itemType() != null, "itemType", "itemType is required");
            require(command.skus() != null && !command.skus().isEmpty(), "skus", "At least one SKU is required");

            var preparedSkus = new ArrayList<PreparedSku>(command.skus().size());
            var seenCodes = new HashSet<String>();
            var seenHashes = new HashSet<String>();
            long minPrice = Long.MAX_VALUE;
            long maxPrice = Long.MIN_VALUE;
            for (CreateSkuSpec sku : command.skus()) {
                require(sku != null, "skus", "SKU entry must not be null");
                String skuCode = requireNonBlank(sku.skuCode(), "skuCode", 64);
                requireNonBlank(sku.skuName(), "skuName", 200);
                String warehouseCode = normalizeWarehouse(sku.warehouseCode());
                String specHash = SpecHash.sha256Hex(sku.spec());
                require(seenCodes.add(skuCode), "skuCode", "Duplicate skuCode in request: " + skuCode);
                require(seenHashes.add(specHash), "spec", "Duplicate SKU specification in request");
                minPrice = Math.min(minPrice, sku.salePriceCents());
                maxPrice = Math.max(maxPrice, sku.salePriceCents());
                preparedSkus.add(new PreparedSku(sku, specHash, warehouseCode));
            }
            final long minPriceFinal = minPrice;
            final long maxPriceFinal = maxPrice;

            return merchantGuard.resolveWriteMerchantId(scope, command.merchantId()).compose(targetMerchantId ->
                    verifyMerchantActive(scope.tenantId(), targetMerchantId)
                            .compose(ignored -> verifyCategoryActive(scope.tenantId(), command.categoryId()))
                            .compose(ignored -> verifyShippingTemplate(
                                    pool, scope.tenantId(), targetMerchantId, command.shippingTemplateId()))
                            .compose(ignored -> governancePolicy.evaluateMerchantOperation(
                                    scope, targetMerchantId, MerchantOperationType.PUBLISH_PRODUCT))
                            .compose(opDecision -> {
                                if (!opDecision.allowed()) {
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.PRODUCT_PUBLISH_REJECTED, opDecision.reason()));
                                }
                                return pool.withTransaction(conn -> repository.insertSpu(
                                        conn, scope.tenantId(), targetMerchantId, spuCode, command.categoryId(),
                                        title, subtitle, mainImageUrl, command.itemType(),
                                        minPriceFinal, maxPriceFinal, command.shippingTemplateId(),
                                        command.attributes())
                                        .compose(spu -> insertBatchSkus(conn, scope, spu, preparedSkus)
                                                .compose(skus -> {
                                                    if (command.guaranteeIds() == null) {
                                                        return Future.succeededFuture(new SpuDetail(spu, skus));
                                                    }
                                                    return guaranteeRepository.replaceSpuGuarantees(
                                                                    conn, scope.tenantId(), spu.id(),
                                                                    command.guaranteeIds())
                                                            .compose(v -> guaranteeRepository.attachGuarantees(
                                                                    conn, scope.tenantId(), spu))
                                                            .map(enriched -> new SpuDetail(enriched, skus));
                                                })))
                                        .recover(DefaultProductService::mapSpuSkuDuplicate);
                            }));
        });
    }

    @Override
    public Future<SpuDetail> updateSpu(MallScope scope, UpdateSpuCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            require(command.spuId() > 0, "spuId", "spuId must be positive");
            require(command.categoryId() > 0, "categoryId", "categoryId must be positive");
            String title = requireNonBlank(command.title(), "title", 200);
            String subtitle = normalizeOptional(command.subtitle(), "subtitle", 300);
            String mainImageUrl = normalizeOptional(command.mainImageUrl(), "mainImageUrl", 512);
            require(command.itemType() != null, "itemType", "itemType is required");
            require(command.version() >= 1, "version", "version must be >= 1");

            return pool.withTransaction(conn -> repository.lockSpuById(conn, scope.tenantId(), command.spuId())
                    .compose(current -> {
                        if (current == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.SPU_NOT_FOUND, "SPU does not exist: " + command.spuId()));
                        }
                        return merchantGuard.assertWriteAllowed(scope, current.merchantId()).compose(ignored -> {
                            if (current.saleStatus() != SaleStatus.DRAFT
                                    && current.saleStatus() != SaleStatus.OFF_SALE
                                    && current.saleStatus() != SaleStatus.FORCE_OFF_SHELF) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.SPU_EDIT_NOT_ALLOWED,
                                        "Cannot edit SPU while saleStatus is " + current.saleStatus().name()));
                            }
                            if (current.version() != command.version()) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                        "SPU was concurrently modified"));
                            }
                            Future<Void> catCheck = current.categoryId() == command.categoryId()
                                    ? Future.succeededFuture()
                                    : verifyCategoryActive(conn, scope.tenantId(), command.categoryId()).mapEmpty();
                            Future<Void> tplCheck = verifyShippingTemplate(
                                    conn, scope.tenantId(), current.merchantId(), command.shippingTemplateId());
                            return catCheck.compose(v -> tplCheck).compose(v -> {
                                boolean wasForceOffShelf = current.saleStatus() == SaleStatus.FORCE_OFF_SHELF;
                                boolean keyFieldsChanged = !Objects.equals(current.title(), title)
                                        || current.categoryId() != command.categoryId()
                                        || current.itemType() != command.itemType();
                                boolean resetAudit = wasForceOffShelf || keyFieldsChanged;
                                SaleStatus nextSaleStatus = wasForceOffShelf
                                        ? SaleStatus.OFF_SALE : current.saleStatus();
                                AuditStatus nextAuditStatus = resetAudit
                                        ? AuditStatus.NOT_SUBMITTED : current.auditStatus();
                                String nextRemark = resetAudit ? null : current.auditRemark();
                                String nextAuditedBy = resetAudit ? null : current.auditedBy();
                                Instant nextAuditedAt = resetAudit ? null : current.auditedAt();

                                return repository.updateSpu(
                                        conn, scope.tenantId(), current.id(), command.categoryId(), title,
                                        subtitle, mainImageUrl, command.itemType(), nextSaleStatus, nextAuditStatus,
                                        nextRemark, nextAuditedBy, nextAuditedAt,
                                        command.shippingTemplateId(), command.attributes(), command.version())
                                        .compose(updated -> {
                                            if (!updated) {
                                                return Future.failedFuture(new MallException(
                                                        MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                                        "SPU was concurrently modified"));
                                            }
                                            Future<Void> guaranteesUpdate = command.guaranteeIds() == null
                                                    ? Future.succeededFuture()
                                                    : guaranteeRepository.replaceSpuGuarantees(
                                                            conn, scope.tenantId(), current.id(),
                                                            command.guaranteeIds());
                                            return guaranteesUpdate
                                                    .compose(ignored2 -> ProductSearchSyncPublisher.publish(
                                                            outboxPort, conn, scope.tenantId(), current.id()))
                                                    .compose(ignored2 -> loadSpuDetail(
                                                            conn, scope.tenantId(), current.id(), false));
                                        });
                            });
                        });
                    }));
        });
    }

    @Override
    public Future<SkuWithStock> addSku(MallScope scope, AddSkuCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            require(command.spuId() > 0, "spuId", "spuId must be positive");
            require(command.sku() != null, "sku", "sku is required");
            CreateSkuSpec spec = command.sku();
            requireNonBlank(spec.skuCode(), "skuCode", 64);
            requireNonBlank(spec.skuName(), "skuName", 200);
            String warehouseCode = normalizeWarehouse(spec.warehouseCode());
            String specHash = SpecHash.sha256Hex(spec.spec());

            return pool.withTransaction(conn -> repository.lockSpuById(conn, scope.tenantId(), command.spuId())
                    .compose(spu -> {
                        if (spu == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.SPU_NOT_FOUND, "SPU does not exist: " + command.spuId()));
                        }
                        return merchantGuard.assertWriteAllowed(scope, spu.merchantId())
                                .compose(ignored -> repository.insertSkuWithInventory(
                                        conn, scope.tenantId(), spu.merchantId(), spu.id(),
                                        spu.spuCode(), spec, specHash, warehouseCode, scope.operatorId()))
                                .compose(created -> repository.refreshPriceRange(conn, scope.tenantId(), spu.id())
                                        .compose(ignored -> ProductSearchSyncPublisher.publish(
                                                outboxPort, conn, scope.tenantId(), spu.id()))
                                        .map(created));
                    }))
                    .recover(DefaultProductService::mapSpuSkuDuplicate);
        });
    }

    @Override
    public Future<SpuDetail> publishSpu(MallScope scope, long spuId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(spuId > 0, "spuId", "spuId must be positive");

            return pool.withTransaction(conn -> repository.lockSpuById(conn, scope.tenantId(), spuId)
                    .compose(spu -> {
                        if (spu == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.SPU_NOT_FOUND, "SPU does not exist: " + spuId));
                        }
                        return merchantGuard.assertWriteAllowed(scope, spu.merchantId())
                                .compose(ignored -> {
                                    if (spu.saleStatus() == SaleStatus.FORCE_OFF_SHELF) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.SPU_EDIT_NOT_ALLOWED,
                                                "Force off-shelf SPU cannot be published directly; rectify via updateSpu first"));
                                    }
                                    return repository.countActiveSkus(conn, scope.tenantId(), spu.id());
                                })
                                .compose(activeCount -> {
                                    if (activeCount <= 0) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.INVALID_ARGUMENT, "skus",
                                                "SPU must have at least one ACTIVE SKU to publish"));
                                    }
                                    return verifyCategoryPresent(conn, scope.tenantId(), spu.categoryId());
                                })
                                .compose(catMeta -> governancePolicy.evaluateMerchantOperation(
                                        scope, spu.merchantId(), MerchantOperationType.PUBLISH_PRODUCT)
                                        .compose(opDecision -> {
                                            if (!opDecision.allowed()) {
                                                return Future.failedFuture(new MallException(
                                                        MallErrorCode.PRODUCT_PUBLISH_REJECTED,
                                                        opDecision.reason()));
                                            }
                                            var ctx = new ProductPublishContext(
                                                    spu.merchantId(), catMeta.categoryCode(),
                                                    spu.itemType().name(), spu.minPriceCents());
                                            return governancePolicy.evaluateProductPublish(scope, ctx);
                                        }))
                                .compose(eval -> {
                                    Future<Void> apply = switch (eval.decision()) {
                                        case AUTO_APPROVED -> repository.updateGovernanceState(
                                                conn, scope.tenantId(), spu.id(),
                                                SaleStatus.ON_SALE, AuditStatus.APPROVED,
                                                null, "SYSTEM", Instant.now());
                                        case REQUIRE_AUDIT -> repository.updateGovernanceState(
                                                conn, scope.tenantId(), spu.id(),
                                                SaleStatus.OFF_SALE, AuditStatus.PENDING,
                                                null, null, null);
                                        case REJECTED -> Future.failedFuture(new MallException(
                                                MallErrorCode.PRODUCT_PUBLISH_REJECTED, eval.reason()));
                                    };
                                    return apply
                                            .compose(ignored -> ProductSearchSyncPublisher.publish(
                                                    outboxPort, conn, scope.tenantId(), spu.id()))
                                            .compose(ignored ->
                                                    loadSpuDetail(conn, scope.tenantId(), spu.id(), false));
                                });
                    }));
        });
    }

    @Override
    public Future<SpuDetail> auditSpu(MallScope scope, AuditSpuCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            require(command.spuId() > 0, "spuId", "spuId must be positive");
            require(command.decision() != null, "decision", "decision is required");
            String remark = normalizeOptional(command.auditRemark(), "auditRemark", 500);
            if (!scope.isAdminPlatform()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.MERCHANT_SCOPE_DENIED, "Only platform admin can audit products"));
            }

            return scopePolicy.resolveScope(scope).compose(resolved ->
                    pool.withTransaction(conn -> repository.lockSpuById(conn, scope.tenantId(), command.spuId())
                            .compose(spu -> {
                                if (spu == null) {
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.SPU_NOT_FOUND, "SPU does not exist: " + command.spuId()));
                                }
                                if (!resolved.platformGlobalRead()
                                        && !Objects.equals(resolved.scopedMerchantId(), spu.merchantId())) {
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.MERCHANT_SCOPE_DENIED,
                                            "Scope cannot audit merchant " + spu.merchantId()));
                                }
                                if (spu.auditStatus() != AuditStatus.PENDING) {
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.SPU_EDIT_NOT_ALLOWED,
                                            "SPU is not in PENDING audit status: " + spu.auditStatus().name()));
                                }
                                AuditStatus nextAudit = command.decision() == AuditDecision.APPROVED
                                        ? AuditStatus.APPROVED : AuditStatus.REJECTED;
                                SaleStatus nextSale = command.decision() == AuditDecision.APPROVED
                                        ? (command.autoOnSale() ? SaleStatus.ON_SALE : spu.saleStatus())
                                        : SaleStatus.OFF_SALE;
                                String auditedBy = scope.operatorId() != null
                                        ? Long.toUnsignedString(scope.operatorId()) : "ADMIN";
                                return repository.updateGovernanceState(
                                        conn, scope.tenantId(), spu.id(),
                                        nextSale, nextAudit, remark, auditedBy, Instant.now())
                                        .compose(ignored -> ProductSearchSyncPublisher.publish(
                                                outboxPort, conn, scope.tenantId(), spu.id()))
                                        .compose(ignored ->
                                                loadSpuDetail(conn, scope.tenantId(), spu.id(), false));
                            })));
        });
    }

    @Override
    public Future<SpuDetail> changeSaleStatus(MallScope scope, long spuId, SaleStatus targetStatus) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(spuId > 0, "spuId", "spuId must be positive");
            require(targetStatus == SaleStatus.ON_SALE
                            || targetStatus == SaleStatus.OFF_SALE
                            || targetStatus == SaleStatus.FORCE_OFF_SHELF,
                    "saleStatus", "targetStatus must be ON_SALE, OFF_SALE, or FORCE_OFF_SHELF");
            if (targetStatus == SaleStatus.FORCE_OFF_SHELF && !scope.isAdminPlatform()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.MERCHANT_SCOPE_DENIED, "saleStatus",
                        "Only platform admin can set FORCE_OFF_SHELF"));
            }

            return pool.withTransaction(conn -> repository.lockSpuById(conn, scope.tenantId(), spuId)
                    .compose(spu -> {
                        if (spu == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.SPU_NOT_FOUND, "SPU does not exist: " + spuId));
                        }
                        return merchantGuard.assertWriteAllowed(scope, spu.merchantId()).compose(ignored -> {
                            if (spu.saleStatus() == SaleStatus.FORCE_OFF_SHELF && !scope.isAdminPlatform()) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.SPU_EDIT_NOT_ALLOWED,
                                        "Force off-shelf SPU cannot change saleStatus directly; rectify via updateSpu first"));
                            }
                            Future<Void> preCheck = Future.succeededFuture();
                            if (targetStatus == SaleStatus.ON_SALE) {
                                if (spu.auditStatus() != AuditStatus.APPROVED) {
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.PRODUCT_NOT_APPROVED,
                                            "Cannot put unapproved SPU on sale (auditStatus="
                                                    + spu.auditStatus().name() + ")"));
                                }
                                preCheck = repository.countActiveSkus(conn, scope.tenantId(), spu.id())
                                        .compose(cnt -> cnt > 0
                                                ? Future.succeededFuture()
                                                : Future.failedFuture(new MallException(
                                                        MallErrorCode.INVALID_ARGUMENT, "skus",
                                                        "SPU must have at least one ACTIVE SKU")));
                            }
                            return preCheck
                                    .compose(v -> repository.updateSaleStatus(
                                            conn, scope.tenantId(), spu.id(), targetStatus))
                                    .compose(v -> ProductSearchSyncPublisher.publish(
                                            outboxPort, conn, scope.tenantId(), spu.id()))
                                    .compose(v -> loadSpuDetail(conn, scope.tenantId(), spu.id(), false));
                        });
                    }));
        });
    }

    @Override
    public Future<SpuDetail> getAdminSpu(MallScope scope, long spuId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(spuId > 0, "spuId", "spuId must be positive");
            return merchantGuard.requireReadScope(scope).compose(resolved ->
                    repository.findSpuById(pool, scope.tenantId(), spuId).compose(spu -> {
                        if (spu == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.SPU_NOT_FOUND, "SPU does not exist: " + spuId));
                        }
                        if (!resolved.platformGlobalRead()
                                && !Objects.equals(resolved.scopedMerchantId(), spu.merchantId())) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MERCHANT_SCOPE_DENIED,
                                    "Access denied for merchant " + spu.merchantId() + " SPU " + spuId));
                        }
                        return repository.listSkusWithStock(pool, scope.tenantId(), spu.id(), false)
                                .compose(skus -> guaranteeRepository.attachGuarantees(pool, scope.tenantId(), spu)
                                        .map(enriched -> new SpuDetail(enriched, skus)));
                    }));
        });
    }

    @Override
    public Future<PageResult<Spu>> listAdminSpus(MallScope scope, ListAdminSpusQuery query) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(query != null, "query", "query is required");
            return merchantGuard.merchantFilter(scope, "merchant_id").compose(filter -> {
                if (query.merchantId() != null && !filter.sqlFragment().isEmpty()) {
                    long scopedId = ((Number) filter.params().getFirst()).longValue();
                    if (scopedId != query.merchantId()) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.MERCHANT_SCOPE_DENIED,
                                "Cannot query SPUs for another merchant: " + query.merchantId()));
                    }
                }
                return repository.listAdmin(pool, scope.tenantId(), filter, query)
                        .compose(page -> guaranteeRepository.attachGuarantees(pool, scope.tenantId(), page));
            });
        });
    }

    @Override
    public Future<PageResult<Spu>> listStoreSpus(MallScope scope, ListStoreSpusQuery query) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(query != null, "query", "query is required");
            if (productSearchPort != null) {
                return productSearchPort.search(scope, query).map(ProductSearchResult::page);
            }
            return repository.listStorefront(pool, scope.tenantId(), query)
                    .compose(page -> guaranteeRepository.attachGuarantees(pool, scope.tenantId(), page));
        });
    }

    @Override
    public Future<ProductSearchResult> searchStoreSpus(MallScope scope, ListStoreSpusQuery query) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(query != null, "query", "query is required");
            if (productSearchPort != null) {
                return productSearchPort.search(scope, query);
            }
            return searchSupport.mysqlSearch(scope, query);
        });
    }

    @Override
    public Future<List<ProductSuggestion>> suggestStoreSpus(MallScope scope, String keyword, int limit) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            int safeLimit = Math.max(1, Math.min(20, limit));
            if (productSearchPort != null) {
                return productSearchPort.suggest(scope, keyword, safeLimit);
            }
            return searchSupport.mysqlSuggest(scope, keyword, safeLimit);
        });
    }

    @Override
    public Future<SpuDetail> getStoreSpuDetail(MallScope scope, long spuId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(spuId > 0, "spuId", "spuId must be positive");
            return repository.findStoreSpuById(pool, scope.tenantId(), spuId).compose(spu -> {
                if (spu == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.SPU_NOT_FOUND, "Storefront SPU not found: " + spuId));
                }
                return repository.listSkusWithStock(pool, scope.tenantId(), spu.id(), true)
                        .compose(skus -> guaranteeRepository.attachGuarantees(pool, scope.tenantId(), spu)
                                .map(enriched -> new SpuDetail(enriched, skus.stream()
                                        .map(s -> new SkuWithStock(s.sku(), s.availableQty(), 0L, 0L))
                                        .toList())));
            });
        });
    }

    @Override
    public Future<StoreShop> getStoreShop(MallScope scope, long merchantId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(merchantId > 0L, "merchantId", "merchantId must be positive");
            return repository.findStoreShop(pool, scope.tenantId(), merchantId).map(shop -> {
                if (shop == null || !"ACTIVE".equals(shop.status())) {
                    throw new MallException(MallErrorCode.MERCHANT_NOT_FOUND, "merchantId",
                            "Store shop not found or inactive: " + merchantId);
                }
                return shop;
            });
        });
    }

    private Future<List<SkuWithStock>> insertBatchSkus(SqlConnection conn, MallScope scope, Spu spu,
                                                       List<PreparedSku> preparedSkus) {
        var created = new ArrayList<SkuWithStock>(preparedSkus.size());
        Future<Void> chain = Future.succeededFuture();
        for (PreparedSku item : preparedSkus) {
            chain = chain.compose(ignored -> repository.insertSkuWithInventory(
                    conn, scope.tenantId(), spu.merchantId(), spu.id(), spu.spuCode(),
                    item.spec(), item.specHash(), item.warehouseCode(), scope.operatorId())
                    .map(sku -> {
                        created.add(sku);
                        return null;
                    }));
        }
        return chain.map(created);
    }

    private Future<SpuDetail> loadSpuDetail(SqlConnection conn, String tenantId, long spuId, boolean activeOnly) {
        return repository.findSpuById(conn, tenantId, spuId).compose(spu ->
                repository.listSkusWithStock(conn, tenantId, spuId, activeOnly)
                        .compose(skus -> guaranteeRepository.attachGuarantees(conn, tenantId, spu)
                                .map(enriched -> new SpuDetail(enriched, skus))));
    }

    private Future<Void> verifyMerchantActive(String tenantId, long merchantId) {
        return repository.findMerchant(pool, tenantId, merchantId).compose(meta -> {
            if (meta == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.MERCHANT_NOT_FOUND, "Merchant does not exist: " + merchantId));
            }
            if (!"ACTIVE".equals(meta.status())) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.MERCHANT_SCOPE_DENIED, "Merchant is not ACTIVE: " + merchantId));
            }
            return Future.succeededFuture();
        });
    }

    private Future<ProductRepository.CategoryMeta> verifyCategoryActive(String tenantId, long categoryId) {
        return verifyCategoryActive(pool, tenantId, categoryId);
    }

    private Future<ProductRepository.CategoryMeta> verifyCategoryActive(io.vertx.sqlclient.SqlClient client,
                                                                        String tenantId, long categoryId) {
        return verifyCategoryPresent(client, tenantId, categoryId).map(meta -> {
            if (!"ACTIVE".equals(meta.status())) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "categoryId",
                        "Category is disabled: " + categoryId);
            }
            return meta;
        });
    }

    private Future<Void> verifyShippingTemplate(io.vertx.sqlclient.SqlClient client, String tenantId,
                                                long merchantId, Long shippingTemplateId) {
        if (shippingTemplateId == null) {
            return Future.succeededFuture();
        }
        return shippingTemplateRepository.findById(client, tenantId, shippingTemplateId).map(tpl -> {
            if (tpl == null) {
                throw new MallException(MallErrorCode.SHIPPING_TEMPLATE_NOT_FOUND, "shippingTemplateId",
                        "Shipping template does not exist: " + shippingTemplateId);
            }
            if (tpl.merchantId() != merchantId) {
                throw new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED, "shippingTemplateId",
                        "Shipping template does not belong to merchant " + merchantId);
            }
            if (tpl.status() != ShippingTemplateStatus.ACTIVE) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "shippingTemplateId",
                        "Shipping template is not ACTIVE: " + shippingTemplateId);
            }
            return null;
        });
    }

    private Future<ProductRepository.CategoryMeta> verifyCategoryPresent(io.vertx.sqlclient.SqlClient client,
                                                                         String tenantId, long categoryId) {
        return repository.findCategory(client, tenantId, categoryId).map(meta -> {
            if (meta == null) {
                throw new MallException(MallErrorCode.CATEGORY_NOT_FOUND, "categoryId",
                        "Category does not exist: " + categoryId);
            }
            return meta;
        });
    }

    private static <T> Future<T> mapSpuSkuDuplicate(Throwable cause) {
        if (duplicateConstraint(cause, "uk_mall_spu_code")) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.SPU_CODE_EXISTS, "spuCode", "SPU code already exists"));
        }
        if (duplicateConstraint(cause, "uk_mall_sku_spu_spec")) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.SKU_SPEC_DUPLICATE, "spec", "Duplicate SKU specification for this SPU"));
        }
        if (duplicateConstraint(cause, "uk_mall_sku_code")) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.SKU_CODE_EXISTS, "skuCode", "SKU code already exists"));
        }
        if (duplicate(cause)) {
            return Future.failedFuture(new MallException(MallErrorCode.CONFLICT, cause.getMessage()));
        }
        return Future.failedFuture(cause);
    }

    private static String normalizeWarehouse(String warehouseCode) {
        if (warehouseCode == null || warehouseCode.isBlank()) {
            return DEFAULT_WAREHOUSE;
        }
        String trimmed = warehouseCode.strip();
        require(trimmed.codePointCount(0, trimmed.length()) <= 64,
                "warehouseCode", "warehouseCode exceeds 64 characters");
        return trimmed;
    }

    private static String normalizeOptional(String value, String field, int maxLength) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        require(trimmed.codePointCount(0, trimmed.length()) <= maxLength,
                field, field + " exceeds " + maxLength + " characters");
        return trimmed;
    }

    private record PreparedSku(CreateSkuSpec spec, String specHash, String warehouseCode) {}
}
