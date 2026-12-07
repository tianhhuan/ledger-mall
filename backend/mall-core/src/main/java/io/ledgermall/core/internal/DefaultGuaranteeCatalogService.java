package io.ledgermall.core.internal;

import io.ledgermall.core.command.CreateGuaranteeCommand;
import io.ledgermall.core.command.UpdateGuaranteeCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.GuaranteeService;
import io.ledgermall.core.model.GuaranteeServiceStatus;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.SpuDetail;
import io.ledgermall.core.service.GuaranteeCatalogService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultGuaranteeCatalogService implements GuaranteeCatalogService {
    private final Pool pool;
    private final SqlMerchantGuard merchantGuard;
    private final MallOutboxPort outboxPort;
    private final GuaranteeRepository repository = new GuaranteeRepository();
    private final ProductRepository productRepository = new ProductRepository();

    public DefaultGuaranteeCatalogService(Pool pool, MerchantScopePolicy scopePolicy) {
        this(pool, scopePolicy, null);
    }

    public DefaultGuaranteeCatalogService(Pool pool, MerchantScopePolicy scopePolicy, MallOutboxPort outboxPort) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.merchantGuard = new SqlMerchantGuard(Objects.requireNonNull(scopePolicy, "scopePolicy"));
        this.outboxPort = outboxPort;
    }

    @Override
    public Future<List<GuaranteeService>> listStoreGuarantees(MallScope scope) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            return repository.list(pool, scope.tenantId(), GuaranteeServiceStatus.ACTIVE);
        });
    }

    @Override
    public Future<List<GuaranteeService>> listAdminGuarantees(MallScope scope, GuaranteeServiceStatus status) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            return repository.list(pool, scope.tenantId(), status);
        });
    }

    @Override
    public Future<GuaranteeService> createGuarantee(MallScope scope, CreateGuaranteeCommand command) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(command != null, "command", "command is required");
            String serviceCode = requireNonBlank(command.serviceCode(), "serviceCode", 64);
            String name = requireNonBlank(command.name(), "name", 100);
            String description = normalizeOptional(command.description(), 500, "description");
            String icon = normalizeOptional(command.icon(), 128, "icon");
            return pool.withTransaction(conn -> repository.insert(
                            conn, scope.tenantId(), serviceCode, name, description, icon, command.sortOrder()))
                    .recover(cause -> {
                        if (duplicateConstraint(cause, "uk_mall_guarantee_code") || duplicate(cause)) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.GUARANTEE_CODE_EXISTS, "serviceCode",
                                    "Guarantee service code already exists: " + serviceCode));
                        }
                        return Future.failedFuture(cause);
                    });
        });
    }

    @Override
    public Future<GuaranteeService> updateGuarantee(MallScope scope, UpdateGuaranteeCommand command) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(command != null, "command", "command is required");
            require(command.id() > 0, "id", "id must be positive");
            String name = requireNonBlank(command.name(), "name", 100);
            String description = normalizeOptional(command.description(), 500, "description");
            String icon = normalizeOptional(command.icon(), 128, "icon");
            require(command.status() != null, "status", "status is required");
            require(command.version() >= 1, "version", "version must be >= 1");

            return pool.withTransaction(conn -> repository.lockById(conn, scope.tenantId(), command.id())
                    .compose(current -> {
                        if (current == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.GUARANTEE_NOT_FOUND, "id",
                                    "Guarantee service not found: " + command.id()));
                        }
                        return repository.update(conn, scope.tenantId(), command.id(), name, description, icon,
                                command.sortOrder(), command.status(), command.version()).compose(updated -> {
                            if (!updated) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                        "Guarantee service version mismatch"));
                            }
                            return repository.findById(conn, scope.tenantId(), command.id());
                        });
                    }));
        });
    }

    @Override
    public Future<SpuDetail> bindSpuGuarantees(MallScope scope, long spuId, List<Long> guaranteeIds) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(spuId > 0, "spuId", "spuId must be positive");
            List<Long> ids = guaranteeIds == null ? List.of() : guaranteeIds;
            return pool.withTransaction(conn -> productRepository.lockSpuById(conn, scope.tenantId(), spuId)
                    .compose(spu -> {
                        if (spu == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.SPU_NOT_FOUND, "SPU does not exist: " + spuId));
                        }
                        return merchantGuard.assertWriteAllowed(scope, spu.merchantId())
                                .compose(ignored -> repository.replaceSpuGuarantees(
                                        conn, scope.tenantId(), spuId, ids))
                                .compose(ignored -> ProductSearchSyncPublisher.publish(
                                        outboxPort, conn, scope.tenantId(), spuId))
                                .compose(ignored -> repository.attachGuarantees(conn, scope.tenantId(), spu))
                                .compose(enrichedSpu -> productRepository
                                        .listSkusWithStock(conn, scope.tenantId(), spuId, false)
                                        .map(skus -> new SpuDetail(enrichedSpu, skus)));
                    }));
        });
    }

    @Override
    public Future<Map<Long, List<GuaranteeService>>> listGuaranteesBySpuIds(String tenantId, List<Long> spuIds) {
        String effectiveTenant = tenantId == null || tenantId.isBlank() ? MallScope.DEFAULT_TENANT : tenantId;
        return repository.findBySpuIds(pool, effectiveTenant, spuIds);
    }

    private static String normalizeOptional(String raw, int maxLen, String field) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        require(trimmed.codePointCount(0, trimmed.length()) <= maxLen,
                field, field + " exceeds " + maxLen + " characters");
        return trimmed;
    }
}
