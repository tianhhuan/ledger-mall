package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.FulfillmentType;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderStatus;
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
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.PickupService;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import static io.ledgermall.core.internal.MallSql.*;
import static io.ledgermall.core.internal.OrderSupport.normalizeOptional;

public final class DefaultPickupService implements PickupService {
    private static final Pattern TIME_RE = Pattern.compile("^([01][0-9]|2[0-3]):[0-5][0-9]$");
    private static final long CREDENTIAL_TTL_SECONDS = 300L;
    private static final int CREDENTIAL_MAX_ATTEMPTS = 5;
    private static final long VERIFY_FAILURE_WINDOW_SECONDS = 300L;
    private static final long VERIFY_FAILURE_LIMIT = 10L;
    private static final Pattern SHORT_CODE_RE = Pattern.compile("^[0-9]{6}$");

    private final Pool pool;
    private final OrderService orderService;
    private final PickupRepository repository = new PickupRepository();
    private final OrderRepository orderRepository = new OrderRepository();
    private final AfterSaleRepository afterSaleRepository = new AfterSaleRepository();
    private final SecureRandom secureRandom = new SecureRandom();

    public DefaultPickupService(Pool pool, OrderService orderService) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.orderService = Objects.requireNonNull(orderService, "orderService");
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
            return pool.withTransaction(conn -> first(conn, """
                            SELECT id FROM mall_merchant WHERE tenant_id = ? AND id = ? FOR SHARE
                            """, scope.tenantId(), PickupRepository.productMerchant(effectiveMerchant))
                    .compose(owner -> {
                        if (owner == null || (!scope.isAdminPlatform() && effectiveMerchant <= 1L)) {
                            return Future.failedFuture(new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED,
                                    "merchantId", "Invalid pickup store owner"));
                        }
                        return repository.insertStore(
                            conn, scope.tenantId(), effectiveMerchant, storeNo, name,
                            contactName, contactMobile, province, city, district, address,
                            effectiveRegion, hours, status);
                    })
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
                                        if (spuMerchantId != PickupRepository.productMerchant(store.merchantId())) {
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

    private Future<Void> validateStaffBinding(io.vertx.sqlclient.SqlConnection conn, MallScope scope,
                                              long owner, Long operatorId, StaffStatus status) {
        if (owner > 1L) return Future.succeededFuture();
        if (!scope.isAdminPlatform() || scope.merchantId() != null) {
            return Future.failedFuture(new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    "storeId", "Only platform admins may authorize self-operated staff"));
        }
        if (operatorId == null || status == StaffStatus.DISABLED) return Future.succeededFuture();
        return first(conn, "SELECT id FROM sys_user WHERE id = ? AND enabled AND deleted_at IS NULL FOR SHARE",
                operatorId).map(row -> {
                    require(row != null, "operatorId", "Active admin account required");
                    return null;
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
                        return validateStaffBinding(conn, scope, store.merchantId(), operatorId, status)
                                .compose(v -> repository.insertStaff(conn, scope.tenantId(), store.merchantId(),
                                        storeId, staffNo, name, mobile, role, operatorId, status))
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
                        return validateStaffBinding(conn, scope, existing.merchantId(), operatorId, status)
                                .compose(v -> repository.updateStaff(conn, scope.tenantId(), staffId, version + 1,
                                        name, mobile, role, operatorId, status));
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
                        return validateStaffBinding(conn, scope, existing.merchantId(), null, StaffStatus.DISABLED)
                                .compose(v -> repository.disableStaff(conn, scope.tenantId(), staffId, existing.version() + 1));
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
                                                    && PickupRepository.productMerchant(store.merchantId()) != requiredSpuMerchant) {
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

    @Override
    public Future<PickupModels.Credential> issuePickupCredential(MallScope scope, long memberId, String orderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);
            String tenantId = scope.tenantId();
            return pool.withTransaction(conn -> orderRepository.lockOrderByNo(conn, tenantId, normalizedOrderNo).compose(order -> {
                if (order == null || order.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + normalizedOrderNo));
                }
                if (order.fulfillmentType() != FulfillmentType.PICKUP
                        || order.status() != OrderStatus.PICKUP_PENDING_VERIFY
                        || order.pickupStoreId() == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PICKUP_ORDER_NOT_VERIFIABLE, "orderNo",
                            "Order is not a paid pickup order pending verification"));
                }
                long remainingPay = order.payableAmountCents() - order.refundedAmountCents();
                if (remainingPay <= 0L) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_STATE_CONFLICT, "orderNo",
                            "Fully refunded pickup order cannot issue a verification credential"));
                }
                return afterSaleRepository.countInFlightByOrderId(conn, tenantId, order.id())
                        .compose(inFlight -> {
                            if (inFlight > 0L) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.PICKUP_ORDER_HAS_OPEN_AFTER_SALE, "orderNo",
                                        "Pickup order has an in-flight after-sale"));
                            }
                            long storeId = order.pickupStoreId();
                            return repository.findStoreById(conn, tenantId, storeId, false).compose(store -> {
                                String storeName = order.pickupStoreName() != null ? order.pickupStoreName()
                                        : (store != null ? store.name() : "自提门店");
                                String storeAddress = order.pickupStoreAddress() != null ? order.pickupStoreAddress()
                                        : (store != null ? String.join(" ", store.provinceName(),
                                                store.cityName(), store.districtName(),
                                                store.detailAddress()).strip() : order.receiverAddress());
                                Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
                                Instant expiresAt = now.plusSeconds(CREDENTIAL_TTL_SECONDS);
                                String token = randomHex(32);
                                String shortCode = String.format("%06d", secureRandom.nextInt(1_000_000));
                                String salt = randomHex(16);
                                String tokenHash = sha256Hex(token);
                                String shortHash = sha256Hex(salt + ":" + shortCode);
                                final String finalStoreName = storeName;
                                final String finalStoreAddress = storeAddress;
                                return repository.revokeActiveCredentials(conn, tenantId, normalizedOrderNo)
                                        .compose(ignored -> repository.insertCredential(
                                                conn, tenantId, order.id(), normalizedOrderNo,
                                                storeId, memberId, tokenHash, shortHash,
                                                salt, expiresAt, CREDENTIAL_MAX_ATTEMPTS))
                                        .map(credentialId -> new PickupModels.Credential(
                                                normalizedOrderNo, storeId, finalStoreName, finalStoreAddress,
                                                shortCode, token, expiresAt, Instant.now().truncatedTo(ChronoUnit.MILLIS),
                                                CREDENTIAL_MAX_ATTEMPTS));
                            });
                        });
            }));
        });
    }

    @Override
    public Future<PickupModels.VerificationPreview> lookupPickupVerification(MallScope scope, String code,
                                                                              Long storeId) {
        return checked(() -> {
            Attempt attempt = new Attempt("LOOKUP", scope, code, storeId);
            return resolveVerification(scope, code, storeId, attempt)
                    .compose(resolved -> buildPreview(scope, resolved, attempt))
                    .recover(cause -> failWithLog(attempt, cause));
        });
    }

    @Override
    public Future<OrderDetail> confirmPickupVerification(MallScope scope, String code, Long storeId,
                                                          String orderNo, Long previewId) {
        return checked(() -> {
            Attempt attempt = new Attempt("CONFIRM", scope, code, storeId);
            return resolveVerification(scope, code, storeId, attempt)
                    .compose(resolved -> {
                        if ((previewId != null || orderNo != null) && (previewId == null || storeId == null
                                || !resolved.order.orderNo().equals(orderNo))) {
                            return Future.failedFuture(new MallException(MallErrorCode.PICKUP_CREDENTIAL_INVALID,
                                    "previewId", "Order and store must match the pickup preview"));
                        }
                        return orderService.completePickupOrder(scope, resolved.credential.orderNo(),
                                resolved.credential.id(), resolved.credential.storeId(), resolved.binding.staffId(),
                                attempt.channel, previewId);
                    })
                    .recover(cause -> failWithLog(attempt, cause));
        });
    }

    @Override
    public Future<PageResult<PickupModels.VerifyLog>> listPickupVerificationLogs(
            MallScope scope, Long storeId, int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            PickupRepository.requireVerifier(scope);
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            if (storeId != null) {
                require(storeId > 0L, "storeId", "storeId must be positive");
            }
            return repository.findActiveStaffBindings(pool, scope)
                    .compose(bindings -> {
                        List<Long> authorized = bindings.stream().map(PickupRepository.StaffBinding::storeId)
                                .distinct().toList();
                        if (authorized.isEmpty()) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.PICKUP_STAFF_NOT_AUTHORIZED, "staffId",
                                    "No active pickup verification authorization for this operator"));
                        }
                        if (storeId != null && !authorized.contains(storeId)) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.PICKUP_STAFF_NOT_AUTHORIZED, "storeId",
                                    "Operator is not authorized for pickup store " + storeId));
                        }
                        List<Long> scoped = storeId == null ? authorized : List.of(storeId);
                        return repository.listVerifyLogs(pool, scope, scoped, page, pageSize);
                    });
        });
    }

    private static final class Attempt {
        final String action;
        final MallScope scope;
        String channel;
        Long storeId;
        Long staffId;
        String orderNo;
        Long credentialId;

        Attempt(String action, MallScope scope, String rawCode, Long requestedStoreId) {
            this.action = action;
            this.scope = scope;
            this.channel = rawCode != null && SHORT_CODE_RE.matcher(rawCode.strip()).matches()
                    ? "SHORT_CODE" : "QR";
            this.storeId = requestedStoreId == null ? 0L : requestedStoreId;
        }
    }

    private record ResolvedPickup(PickupRepository.CredentialRow credential,
                                  PickupRepository.StaffBinding binding,
                                  MallOrder order) {}

    private <T> Future<T> failWithLog(Attempt attempt, Throwable cause) {
        String reason = cause instanceof MallException mall ? mall.code().name() : "INTERNAL_ERROR";
        long storeId = attempt.storeId == null ? 0L : attempt.storeId;
        String channel = attempt.channel == null ? "QR" : attempt.channel;
        String action = attempt.action == null ? "LOOKUP" : attempt.action;
        if (attempt.scope == null) return Future.failedFuture(cause);
        return repository.insertVerifyLog(pool, attempt.scope, storeId, attempt.staffId,
                        attempt.orderNo, attempt.credentialId, action, "FAILED", reason, channel)
                .recover(ignored -> Future.succeededFuture())
                .compose(ignored -> Future.failedFuture(cause));
    }

    private Future<ResolvedPickup> resolveVerification(MallScope scope, String rawCode,
                                                       Long requestedStoreId, Attempt attempt) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            PickupRepository.requireVerifier(scope);
            if (requestedStoreId != null) {
                require(requestedStoreId > 0L, "storeId", "storeId must be positive");
            }
            String code = requireNonBlank(rawCode, "code", 128);
            String channel = SHORT_CODE_RE.matcher(code).matches() ? "SHORT_CODE" : "QR";
            Attempt ctx = attempt;
            ctx.channel = channel;
            String tenantId = scope.tenantId();
            return repository.findActiveStaffBindings(pool, scope)
                    .compose(bindings -> {
                        if (bindings.isEmpty()) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.PICKUP_STAFF_NOT_AUTHORIZED, "staffId",
                                    "No active pickup verification authorization for this operator"));
                        }
                        Map<Long, PickupRepository.StaffBinding> byStore = new LinkedHashMap<>();
                        for (PickupRepository.StaffBinding b : bindings) {
                            byStore.put(b.storeId(), b);
                        }
                        if (requestedStoreId != null && !byStore.containsKey(requestedStoreId)) {
                            ctx.storeId = requestedStoreId;
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.PICKUP_STAFF_NOT_AUTHORIZED, "storeId",
                                    "Operator is not authorized for pickup store " + requestedStoreId));
                        }
                        return repository.countFailedLogsSince(pool, scope,
                                        Instant.now().minusSeconds(VERIFY_FAILURE_WINDOW_SECONDS))
                                .compose(failedCount -> {
                                    if (failedCount >= VERIFY_FAILURE_LIMIT) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.PICKUP_VERIFY_RATE_LIMITED, "code",
                                                "Too many failed pickup verification attempts; please retry later"));
                                    }
                                    List<Long> searchStores = requestedStoreId != null
                                            ? List.of(requestedStoreId) : new ArrayList<>(byStore.keySet());
                                    return resolveCredentialRow(tenantId, code, channel, searchStores)
                                            .compose(credential -> {
                                                if (credential == null) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.PICKUP_CREDENTIAL_INVALID, "code",
                                                            "Pickup verification credential is invalid"));
                                                }
                                                PickupRepository.StaffBinding binding = byStore.get(credential.storeId());
                                                if (binding == null || !searchStores.contains(credential.storeId())) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.PICKUP_STAFF_NOT_AUTHORIZED,
                                                            "storeId", "Credential outside authorized store scope"));
                                                }
                                                attempt.channel = channel;
                                                attempt.storeId = credential.storeId();
                                                attempt.staffId = binding.staffId();
                                                attempt.orderNo = credential.orderNo();
                                                attempt.credentialId = credential.id();
                                                if ("USED".equals(credential.status())) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.PICKUP_CREDENTIAL_USED, "code",
                                                            "Pickup credential has already been used"));
                                                }
                                                if (!"ACTIVE".equals(credential.status())) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.PICKUP_CREDENTIAL_INVALID, "code",
                                                            "Pickup credential is not active"));
                                                }
                                                if (credential.attempts() >= credential.maxAttempts()) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.PICKUP_CREDENTIAL_ATTEMPTS_EXCEEDED,
                                                            "code",
                                                            "Pickup credential attempt limit exceeded"));
                                                }
                                                if (!Instant.now().isBefore(credential.expiresAt())) {
                                                    return repository.markCredentialExpired(
                                                                    pool, tenantId, credential.id())
                                                            .compose(ignored -> Future.failedFuture(new MallException(
                                                                    MallErrorCode.PICKUP_CREDENTIAL_EXPIRED,
                                                                    "code",
                                                                    "Pickup credential has expired")));
                                                }
                                                return orderRepository.findOrderByNo(
                                                                pool, tenantId, credential.orderNo())
                                                        .compose(order -> {
                                                            if (order == null
                                                                    || !PickupRepository.ownsOrder(scope, order)
                                                                    || order.fulfillmentType() != FulfillmentType.PICKUP
                                                                    || order.status()
                                                                            != OrderStatus.PICKUP_PENDING_VERIFY
                                                                    || order.pickupStoreId() == null
                                                                    || !Objects.equals(order.pickupStoreId(),
                                                                            credential.storeId())) {
                                                                return Future.failedFuture(new MallException(
                                                                        MallErrorCode.PICKUP_ORDER_NOT_VERIFIABLE,
                                                                        "orderNo",
                                                                        "Pickup order is not verifiable"));
                                                            }
                                                            long remaining = order.payableAmountCents()
                                                                    - order.refundedAmountCents();
                                                            if (remaining <= 0L) {
                                                                return Future.failedFuture(new MallException(
                                                                        MallErrorCode.PICKUP_ORDER_NOT_VERIFIABLE,
                                                                        "orderNo",
                                                                        "Pickup order has been fully refunded"));
                                                            }
                                                            return afterSaleRepository.countInFlightByOrderId(
                                                                            pool, tenantId, order.id())
                                                                    .compose(inFlight -> {
                                                                        if (inFlight > 0L) {
                                                                            return Future.failedFuture(new MallException(
                                                                                    MallErrorCode.PICKUP_ORDER_HAS_OPEN_AFTER_SALE,
                                                                                    "orderNo",
                                                                                    "Pickup order has an in-flight after-sale"));
                                                                        }
                                                                        return Future.succeededFuture(
                                                                                new ResolvedPickup(
                                                                                        credential, binding, order));
                                                                    });
                                                        });
                                            });
                                });
                    });
        });
    }

    private Future<PickupRepository.CredentialRow> resolveCredentialRow(String tenantId, String code,
                                                                         String channel, List<Long> storeIds) {
        if ("QR".equals(channel)) {
            return repository.findCredentialByTokenHash(pool, tenantId, sha256Hex(code));
        }
        return repository.listActiveCredentialsForStores(pool, tenantId, storeIds).map(rows -> {
            PickupRepository.CredentialRow match = null;
            Instant now = Instant.now();
            for (PickupRepository.CredentialRow row : rows) {
                if (!now.isBefore(row.expiresAt())) continue;
                String computed = sha256Hex(row.shortCodeSalt() + ":" + code);
                if (MessageDigest.isEqual(
                        computed.getBytes(StandardCharsets.UTF_8),
                        row.shortCodeHash().getBytes(StandardCharsets.UTF_8))) {
                    if (match != null) throw new MallException(MallErrorCode.PICKUP_CREDENTIAL_INVALID,
                            "code", "Ambiguous short code; scan the QR credential instead");
                    match = row;
                }
            }
            return match;
        });
    }

    private Future<PickupModels.VerificationPreview> buildPreview(MallScope scope, ResolvedPickup resolved,
                                                                   Attempt attempt) {
        String tenantId = scope.tenantId();
        MallOrder order = resolved.order();
        return Future.all(
                        orderRepository.findItemsByOrderId(pool, tenantId, order.id()),
                        first(pool, "SELECT nickname, mobile FROM mall_member WHERE tenant_id = ? AND id = ?",
                                tenantId, order.memberId()))
                .compose(all -> {
                    List<OrderItem> items = all.resultAt(0);
                    io.vertx.sqlclient.Row memberRow = all.resultAt(1);
                    String displayName = "会员";
                    if (memberRow != null) {
                        String nickname = memberRow.getString("nickname");
                        String mobile = memberRow.getString("mobile");
                        if (nickname != null && !nickname.isBlank()) {
                            int cp = nickname.strip().codePointAt(0);
                            displayName = new String(Character.toChars(cp)) + "**";
                        } else if (mobile != null && mobile.length() >= 4) {
                            displayName = "***" + mobile.substring(mobile.length() - 4);
                        }
                    }
                    List<PickupModels.VerificationItem> previewItems = items.stream()
                            .map(item -> new PickupModels.VerificationItem(
                                    item.id(), item.spuTitle(), item.skuName(),
                                    item.quantity(), item.refundedQty()))
                            .toList();
                    String storeName = order.pickupStoreName() == null ? "自提门店" : order.pickupStoreName();
                    String storeAddress = order.pickupStoreAddress() == null
                            ? order.receiverAddress() : order.pickupStoreAddress();
                    String buyer = displayName;
                    return repository.recordPreview(pool, scope, order, resolved.binding,
                            resolved.credential.id(), attempt.channel).map(id -> new PickupModels.VerificationPreview(
                            id, Instant.now().truncatedTo(ChronoUnit.MILLIS), order.orderNo(),
                            order.status().name(),
                            order.fulfillmentType().name(),
                            order.merchantId(),
                            resolved.credential.storeId(),
                            storeName,
                            storeAddress,
                            buyer,
                            order.payableAmountCents(),
                            order.refundedAmountCents(),
                            order.paidAt(),
                            previewItems,
                            resolved.credential.expiresAt(),
                            Math.max(0, resolved.credential.maxAttempts() - resolved.credential.attempts())));
                });
    }

    private String randomHex(int bytes) {
        byte[] data = new byte[bytes];
        secureRandom.nextBytes(data);
        return HexFormat.of().formatHex(data);
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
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
