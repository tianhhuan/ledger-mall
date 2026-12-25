package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PickupModels;
import io.ledgermall.core.model.PickupModels.BusinessHours;
import io.ledgermall.core.model.PickupModels.Options;
import io.ledgermall.core.model.PickupModels.Setting;
import io.ledgermall.core.model.PickupModels.Staff;
import io.ledgermall.core.model.PickupModels.StaffCommand;
import io.ledgermall.core.model.PickupModels.StaffRole;
import io.ledgermall.core.model.PickupModels.StaffStatus;
import io.ledgermall.core.model.PickupModels.Store;
import io.ledgermall.core.model.PickupModels.StoreCommand;
import io.ledgermall.core.model.PickupModels.StoreStatus;
import io.ledgermall.core.service.PickupService;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import static io.ledgermall.core.internal.MallSql.*;
import static io.ledgermall.core.internal.OrderSupport.normalizeOptional;

public final class DefaultPickupService implements PickupService {
    private static final Pattern TIME_RE = Pattern.compile("^([01][0-9]|2[0-3]):[0-5][0-9]$");
    private final Pool pool;
    private final PickupRepository repository = new PickupRepository();

    public DefaultPickupService(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    @Override
    public Future<Setting> getSetting(MallScope scope) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            return repository.findSetting(pool, scope.tenantId());
        });
    }

    @Override
    public Future<Setting> updateSetting(MallScope scope, boolean enabled, Long expectedVersion) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(scope.isAdminPlatform(), "scope", "Only platform admins can update pickup setting");
            if (expectedVersion != null) {
                require(expectedVersion >= 0L, "version", "version must be >= 0");
            }
            return pool.withTransaction(conn -> repository.lockSetting(conn, scope.tenantId())
                    .compose(current -> {
                        long currentVersion = current.version();
                        if (expectedVersion != null && expectedVersion != currentVersion) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                    "Pickup setting version conflict: expected " + expectedVersion
                                            + ", current " + currentVersion));
                        }
                        return repository.updateSetting(conn, scope.tenantId(), enabled, currentVersion + 1);
                    }));
        });
    }

    @Override
    public Future<PageResult<Store>> listStores(MallScope scope, Long merchantId,
                                                StoreStatus status, int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            Long effectiveMerchant = resolveListMerchantScope(scope, merchantId);
            return repository.listStores(pool, scope.tenantId(), effectiveMerchant, status, page, pageSize);
        });
    }

    @Override
    public Future<Store> createStore(MallScope scope, Long merchantId, StoreCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            String storeNo = requireNonBlank(command.storeNo(), "storeNo", 64);
            String name = requireNonBlank(command.name(), "name", 128);
            String contactName = requireNonBlank(command.contactName(), "contactName", 100);
            String contactMobile = requireNonBlank(command.contactMobile(), "contactMobile", 32);
            String province = requireNonBlank(command.provinceName(), "provinceName", 100);
            String city = requireNonBlank(command.cityName(), "cityName", 100);
            String district = requireNonBlank(command.districtName(), "districtName", 100);
            String address = requireNonBlank(command.detailAddress(), "detailAddress", 255);
            String regionCode = normalizeOptional(command.regionCode(), "regionCode", 32);
            if (regionCode == null) regionCode = "DEFAULT";
            String effectiveRegion = regionCode;
            List<BusinessHours> hours = normalizeHours(command.businessHours());
            StoreStatus status = command.status() == null ? StoreStatus.ACTIVE : command.status();
            long effectiveMerchant = resolveWriteMerchantScope(scope, merchantId, true);
            return pool.withTransaction(conn -> repository.insertStore(
                            conn, scope.tenantId(), effectiveMerchant, storeNo, name,
                            contactName, contactMobile, province, city, district, address,
                            effectiveRegion, hours, status)
                    .recover(cause -> duplicateConstraint(cause, "uk_mall_pickup_store_no")
                            ? Future.failedFuture(new MallException(
                                    MallErrorCode.CONFLICT, "storeNo", "Store number already exists: " + storeNo))
                            : Future.failedFuture(cause))
                    .compose(store -> repository.loadRelations(conn, scope.tenantId(), store)));
        });
    }

    @Override
    public Future<Store> getStore(MallScope scope, long storeId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(storeId > 0L, "storeId", "storeId must be positive");
            return repository.findStoreById(pool, scope.tenantId(), storeId, true)
                    .map(store -> requireStoreVisible(scope, store, "storeId"));
        });
    }

    @Override
    public Future<Store> updateStore(MallScope scope, long storeId, long version, StoreCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(storeId > 0L, "storeId", "storeId must be positive");
            require(version >= 1L, "version", "version must be >= 1");
            require(command != null, "command", "command is required");
            String name = requireNonBlank(command.name(), "name", 128);
            String contactName = requireNonBlank(command.contactName(), "contactName", 100);
            String contactMobile = requireNonBlank(command.contactMobile(), "contactMobile", 32);
            String province = requireNonBlank(command.provinceName(), "provinceName", 100);
            String city = requireNonBlank(command.cityName(), "cityName", 100);
            String district = requireNonBlank(command.districtName(), "districtName", 100);
            String address = requireNonBlank(command.detailAddress(), "detailAddress", 255);
            String regionCode = normalizeOptional(command.regionCode(), "regionCode", 32);
            if (regionCode == null) regionCode = "DEFAULT";
            String effectiveRegion = regionCode;
            List<BusinessHours> hours = normalizeHours(command.businessHours());
            StoreStatus status = command.status() == null ? StoreStatus.ACTIVE : command.status();
            return pool.withTransaction(conn -> repository.lockStoreById(conn, scope.tenantId(), storeId)
                    .compose(existing -> {
                        if (existing == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.PICKUP_STORE_NOT_FOUND, "storeId",
                                    "Pickup store not found: " + storeId));
                        }
                        requireStoreWritable(scope, existing);
                        if (existing.version() != version) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                    "Pickup store version conflict: expected " + version
                                            + ", current " + existing.version()));
                        }
                        return repository.updateStore(conn, scope.tenantId(), storeId, version + 1,
                                        name, contactName, contactMobile, province, city, district,
                                        address, effectiveRegion, hours, status)
                                .compose(updated -> repository.loadRelations(conn, scope.tenantId(), updated));
                    }));
        });
    }

    @Override
    public Future<Store> replaceStoreProducts(MallScope scope, long storeId, List<Long> spuIds) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(storeId > 0L, "storeId", "storeId must be positive");
            List<Long> normalized = normalizeIds(spuIds, "spuIds");
            return pool.withTransaction(conn -> repository.lockStoreById(conn, scope.tenantId(), storeId)
                    .compose(store -> {
                        if (store == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.PICKUP_STORE_NOT_FOUND, "storeId",
                                    "Pickup store not found: " + storeId));
                        }
                        requireStoreWritable(scope, store);
                        return repository.findSpuMerchants(conn, scope.tenantId(), normalized)
                                .compose(spuMerchants -> {
                                    for (Long spuId : normalized) {
                                        Long spuMerchantId = spuMerchants.get(spuId);
                                        if (spuMerchantId == null) {
                                            return Future.failedFuture(new MallException(
                                                    MallErrorCode.SPU_NOT_FOUND, "spuIds",
                                                    "SPU not found: " + spuId));
                                        }
                                        if (store.merchantId() > 0L
                                                && !Objects.equals(spuMerchantId, store.merchantId())) {
                                            return Future.failedFuture(new MallException(
                                                    MallErrorCode.PICKUP_ITEM_NOT_SUPPORTED, "spuIds",
                                                    "SPU " + spuId + " does not belong to store merchant "
                                                            + store.merchantId()));
                                        }
                                    }
                                    return repository.replaceProducts(conn, scope.tenantId(), storeId, normalized)
                                            .compose(ignored -> repository.findStoreById(
                                                            conn, scope.tenantId(), storeId, false))
                                            .compose(updated -> repository.loadRelations(
                                                    conn, scope.tenantId(), updated));
                                });
                    }));
        });
    }

    @Override
    public Future<Staff> createStaff(MallScope scope, long storeId, StaffCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(storeId > 0L, "storeId", "storeId must be positive");
            require(command != null, "command", "command is required");
            String staffNo = requireNonBlank(command.staffNo(), "staffNo", 64);
            String name = requireNonBlank(command.name(), "name", 100);
            String mobile = requireNonBlank(command.mobile(), "mobile", 32);
            StaffRole role = command.roleCode() == null ? StaffRole.VERIFIER : command.roleCode();
            StaffStatus status = command.status() == null ? StaffStatus.ACTIVE : command.status();
            Long operatorId = command.operatorId();
            if (operatorId != null) {
                require(operatorId > 0L, "operatorId", "operatorId must be positive");
            }
            return pool.withTransaction(conn -> repository.lockStoreById(conn, scope.tenantId(), storeId)
                    .compose(store -> {
                        if (store == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.PICKUP_STORE_NOT_FOUND, "storeId",
                                    "Pickup store not found: " + storeId));
                        }
                        requireStoreWritable(scope, store);
                        return repository.insertStaff(conn, scope.tenantId(), store.merchantId(), storeId,
                                        staffNo, name, mobile, role, operatorId, status)
                                .recover(cause -> duplicateConstraint(cause, "uk_mall_pickup_staff_no")
                                        ? Future.failedFuture(new MallException(
                                                MallErrorCode.CONFLICT, "staffNo",
                                                "Staff number already exists: " + staffNo))
                                        : Future.failedFuture(cause));
                    }));
        });
    }

    @Override
    public Future<Staff> updateStaff(MallScope scope, long staffId, long version, StaffCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(staffId > 0L, "staffId", "staffId must be positive");
            require(version >= 1L, "version", "version must be >= 1");
            require(command != null, "command", "command is required");
            String name = requireNonBlank(command.name(), "name", 100);
            String mobile = requireNonBlank(command.mobile(), "mobile", 32);
            StaffRole role = command.roleCode() == null ? StaffRole.VERIFIER : command.roleCode();
            StaffStatus status = command.status() == null ? StaffStatus.ACTIVE : command.status();
            Long operatorId = command.operatorId();
            if (operatorId != null) {
                require(operatorId > 0L, "operatorId", "operatorId must be positive");
            }
            return pool.withTransaction(conn -> repository.lockStaffById(conn, scope.tenantId(), staffId)
                    .compose(existing -> {
                        if (existing == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.PICKUP_STORE_NOT_FOUND, "staffId",
                                    "Pickup staff not found: " + staffId));
                        }
                        if (scope.merchantId() != null && existing.merchantId() != scope.merchantId()) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MERCHANT_SCOPE_DENIED, "staffId",
                                    "Cannot manage pickup staff of another merchant"));
                        }
                        if (existing.version() != version) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                    "Pickup staff version conflict: expected " + version
                                            + ", current " + existing.version()));
                        }
                        return repository.updateStaff(conn, scope.tenantId(), staffId, version + 1,
                                name, mobile, role, operatorId, status);
                    }));
        });
    }

    @Override
    public Future<Staff> disableStaff(MallScope scope, long staffId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(staffId > 0L, "staffId", "staffId must be positive");
            return pool.withTransaction(conn -> repository.lockStaffById(conn, scope.tenantId(), staffId)
                    .compose(existing -> {
                        if (existing == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.PICKUP_STORE_NOT_FOUND, "staffId",
                                    "Pickup staff not found: " + staffId));
                        }
                        if (scope.merchantId() != null && existing.merchantId() != scope.merchantId()) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MERCHANT_SCOPE_DENIED, "staffId",
                                    "Cannot manage pickup staff of another merchant"));
                        }
                        return repository.disableStaff(conn, scope.tenantId(), staffId, existing.version() + 1);
                    }));
        });
    }

    @Override
    public Future<Options> getStorefrontOptions(MallScope scope, Long merchantId, List<Long> spuIds) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            if (merchantId != null) {
                require(merchantId >= 0L, "merchantId", "merchantId must be >= 0");
            }
            List<Long> normalizedSpus = normalizeIds(spuIds, "spuIds");
            return repository.findSetting(pool, scope.tenantId()).compose(setting -> {
                if (!setting.enabled()) {
                    return Future.succeededFuture(new Options(false, List.of()));
                }
                return repository.findSpuMerchants(pool, scope.tenantId(), normalizedSpus)
                        .compose(spuMerchants -> {
                            for (Long spuId : normalizedSpus) {
                                if (!spuMerchants.containsKey(spuId)) {
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.SPU_NOT_FOUND, "spuIds", "SPU not found: " + spuId));
                                }
                            }
                            Set<Long> spuMerchantIds = new LinkedHashSet<>(spuMerchants.values());
                            if (spuMerchantIds.size() > 1) {
                                return Future.succeededFuture(new Options(true, List.of()));
                            }
                            Long requiredSpuMerchant = spuMerchantIds.isEmpty() ? null
                                    : spuMerchantIds.iterator().next();
                            return repository.listActiveStores(pool, scope.tenantId(), merchantId)
                                    .map(stores -> {
                                        List<Store> filtered = new ArrayList<>();
                                        for (Store store : stores) {
                                            if (merchantId != null && store.merchantId() != merchantId) {
                                                continue;
                                            }
                                            if (requiredSpuMerchant != null
                                                    && store.merchantId() > 0L
                                                    && !Objects.equals(store.merchantId(), requiredSpuMerchant)) {
                                                continue;
                                            }
                                            if (!normalizedSpus.isEmpty()
                                                    && !store.productSpuIds().containsAll(normalizedSpus)) {
                                                continue;
                                            }
                                            filtered.add(store);
                                        }
                                        return new Options(true, filtered);
                                    });
                        });
            });
        });
    }

    private Long resolveListMerchantScope(MallScope scope, Long requestedMerchantId) {
        if (requestedMerchantId != null) {
            require(requestedMerchantId >= 0L, "merchantId", "merchantId must be >= 0");
        }
        if (scope.merchantId() != null) {
            if (requestedMerchantId != null && !Objects.equals(requestedMerchantId, scope.merchantId())) {
                throw new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                        "Cannot list pickup stores of another merchant");
            }
            return scope.merchantId();
        }
        return requestedMerchantId;
    }

    private long resolveWriteMerchantScope(MallScope scope, Long requestedMerchantId, boolean allowPlatformZero) {
        if (requestedMerchantId != null) {
            require(requestedMerchantId >= 0L, "merchantId", "merchantId must be >= 0");
            if (requestedMerchantId == 0L && !allowPlatformZero) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
            }
        }
        if (scope.merchantId() != null) {
            if (requestedMerchantId != null && !Objects.equals(requestedMerchantId, scope.merchantId())) {
                throw new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                        "Cannot manage pickup stores of another merchant");
            }
            return scope.merchantId();
        }
        return requestedMerchantId == null ? 0L : requestedMerchantId;
    }

    private Store requireStoreVisible(MallScope scope, Store store, String field) {
        if (store == null) {
            throw new MallException(MallErrorCode.PICKUP_STORE_NOT_FOUND, field, "Pickup store not found");
        }
        if (scope.merchantId() != null && store.merchantId() != scope.merchantId()) {
            throw new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED, field,
                    "Cannot access pickup store of another merchant");
        }
        return store;
    }

    private void requireStoreWritable(MallScope scope, Store store) {
        if (scope.merchantId() != null && store.merchantId() != scope.merchantId()) {
            throw new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED, "storeId",
                    "Cannot manage pickup store of another merchant");
        }
        if (!scope.isAdminPlatform() && scope.merchantId() == null) {
            throw new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED, "scope",
                    "Pickup store write requires admin or merchant scope");
        }
    }

    private static List<BusinessHours> normalizeHours(List<BusinessHours> raw) {
        require(raw != null && !raw.isEmpty(), "businessHours", "businessHours is required");
        require(raw.size() <= 7, "businessHours", "businessHours can contain at most 7 days");
        Map<Integer, BusinessHours> byDay = new LinkedHashMap<>();
        for (BusinessHours h : raw) {
            require(h != null, "businessHours", "businessHours item must not be null");
            require(h.dayOfWeek() >= 1 && h.dayOfWeek() <= 7, "dayOfWeek",
                    "dayOfWeek must be between 1 and 7");
            require(byDay.put(h.dayOfWeek(), h) == null, "dayOfWeek",
                    "Duplicate dayOfWeek in businessHours: " + h.dayOfWeek());
            require(TIME_RE.matcher(h.openTime()).matches(), "openTime",
                    "openTime must be HH:mm");
            require(TIME_RE.matcher(h.closeTime()).matches(), "closeTime",
                    "closeTime must be HH:mm");
            if (!h.closed()) {
                require(h.openTime().compareTo(h.closeTime()) < 0, "closeTime",
                        "closeTime must be after openTime for day " + h.dayOfWeek());
            }
        }
        List<BusinessHours> normalized = new ArrayList<>(byDay.size());
        for (BusinessHours h : byDay.values()) {
            normalized.add(new BusinessHours(h.dayOfWeek(), h.openTime(), h.closeTime(), h.closed()));
        }
        normalized.sort(Comparator.comparingInt(BusinessHours::dayOfWeek));
        return List.copyOf(normalized);
    }

    private static List<Long> normalizeIds(List<Long> raw, String field) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        require(raw.size() <= 100, field, field + " can contain at most 100 items");
        Set<Long> ids = new LinkedHashSet<>();
        for (Long id : raw) {
            require(id != null && id > 0L, field, field + " must contain positive ids");
            ids.add(id);
        }
        List<Long> sorted = new ArrayList<>(ids);
        sorted.sort(Long::compareTo);
        return List.copyOf(sorted);
    }
}
