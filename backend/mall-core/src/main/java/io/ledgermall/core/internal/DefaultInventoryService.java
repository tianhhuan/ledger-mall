package io.ledgermall.core.internal;

import io.ledgermall.core.command.AdjustInventoryCommand;
import io.ledgermall.core.command.ConfirmInventoryCommand;
import io.ledgermall.core.command.ReleaseInventoryCommand;
import io.ledgermall.core.command.ReserveInventoryCommand;
import io.ledgermall.core.command.ReserveInventoryLine;
import io.ledgermall.core.command.RestockInventoryCommand;
import io.ledgermall.core.command.RestockInventoryLine;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AdjustInventoryResult;
import io.ledgermall.core.model.Inventory;
import io.ledgermall.core.model.InventoryChangeType;
import io.ledgermall.core.model.InventoryLog;
import io.ledgermall.core.model.InventoryReservation;
import io.ledgermall.core.model.InventoryReservationResult;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ReservationStatus;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlConnection;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

/**
 * Default reactive implementation of {@link InventoryService} enforcing deterministic lock order
 * ({@code sku_id ASC}; {@code mall_inventory_reservation -> mall_inventory -> mall_inventory_log})
 * and rollback-before-reread idempotency on MySQL 1062 conflicts.
 */
public final class DefaultInventoryService implements InventoryService {
    private final Pool pool;
    private final SqlMerchantGuard merchantGuard;
    private final InventoryRepository repository = new InventoryRepository();

    public DefaultInventoryService(Pool pool, MerchantScopePolicy scopePolicy) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.merchantGuard = new SqlMerchantGuard(Objects.requireNonNull(scopePolicy, "scopePolicy"));
    }

    @Override
    public Future<InventoryReservationResult> reserve(MallScope scope, ReserveInventoryCommand command) {
        return checked(() -> {
            validateReserveArgs(scope, command);
            List<ReserveInventoryLine> sortedLines = command.sortedLines();
            return pool.withTransaction(conn -> executeReserve(conn, scope, command, sortedLines, false))
                    .recover(cause -> {
                        if (cause instanceof DuplicateKeySignal) {
                            return replayReserveAfterRollback(scope.tenantId(), command.reservationNo().strip(),
                                    sortedLines);
                        }
                        return Future.failedFuture(cause);
                    });
        });
    }

    @Override
    public Future<InventoryReservationResult> reserveWithConnection(
            SqlConnection conn, MallScope scope, ReserveInventoryCommand command) {
        return checked(() -> {
            require(conn != null, "conn", "conn is required");
            validateReserveArgs(scope, command);
            return executeReserve(conn, scope, command, command.sortedLines(), true);
        });
    }

    @Override
    public Future<InventoryReservationResult> confirm(MallScope scope, ConfirmInventoryCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            String reservationNo = requireNonBlank(command.reservationNo(), "reservationNo", 64);
            String bizNo = normalizeOptional(command.bizNo(), "bizNo", 64);
            return pool.withTransaction(conn -> executeConfirm(conn, scope, reservationNo, bizNo));
        });
    }

    @Override
    public Future<InventoryReservationResult> confirmWithConnection(
            SqlConnection conn, MallScope scope, ConfirmInventoryCommand command) {
        return checked(() -> {
            require(conn != null, "conn", "conn is required");
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            String reservationNo = requireNonBlank(command.reservationNo(), "reservationNo", 64);
            String bizNo = normalizeOptional(command.bizNo(), "bizNo", 64);
            return executeConfirm(conn, scope, reservationNo, bizNo);
        });
    }

    @Override
    public Future<InventoryReservationResult> release(MallScope scope, ReleaseInventoryCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            String reservationNo = requireNonBlank(command.reservationNo(), "reservationNo", 64);
            String bizNo = normalizeOptional(command.bizNo(), "bizNo", 64);
            String reason = normalizeOptional(command.releaseReason(), "releaseReason", 255);
            return pool.withTransaction(conn -> executeRelease(conn, scope, reservationNo, bizNo, reason));
        });
    }

    @Override
    public Future<InventoryReservationResult> releaseWithConnection(
            SqlConnection conn, MallScope scope, ReleaseInventoryCommand command) {
        return checked(() -> {
            require(conn != null, "conn", "conn is required");
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            String reservationNo = requireNonBlank(command.reservationNo(), "reservationNo", 64);
            String bizNo = normalizeOptional(command.bizNo(), "bizNo", 64);
            String reason = normalizeOptional(command.releaseReason(), "releaseReason", 255);
            return executeRelease(conn, scope, reservationNo, bizNo, reason);
        });
    }

    @Override
    public Future<Void> restockWithConnection(
            SqlConnection conn, MallScope scope, RestockInventoryCommand command) {
        return checked(() -> {
            require(conn != null, "conn", "conn is required");
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            String afterSaleNo = requireNonBlank(command.afterSaleNo(), "afterSaleNo", 64);
            String bizNo = normalizeOptional(command.bizNo(), "bizNo", 64);
            String remark = normalizeOptional(command.remark(), "remark", 255);
            List<RestockInventoryLine> sorted = command.sortedMergedLines();
            List<Long> skuIds = sorted.stream().map(RestockInventoryLine::skuId).toList();

            return repository.findMerchantIdsBySkuIds(conn, scope.tenantId(), skuIds).compose(merchantIds -> {
                for (Long skuId : skuIds) {
                    if (!merchantIds.containsKey(skuId)) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.SKU_NOT_FOUND, "skuId", "Inventory not found for SKU: " + skuId));
                    }
                }
                Future<Void> chain = Future.succeededFuture();
                for (RestockInventoryLine line : sorted) {
                    long merchantId = merchantIds.get(line.skuId());
                    String idemKey = "RESTOCK:" + afterSaleNo + ":" + line.skuId();
                    chain = chain.compose(ignored -> repository.existsLogByIdempotencyKey(conn, scope.tenantId(), idemKey)
                            .compose(exists -> {
                                if (exists) {
                                    return Future.succeededFuture();
                                }
                                return repository.insertLog(
                                                conn, scope.tenantId(), merchantId, line.skuId(),
                                                InventoryChangeType.REFUND_RESTOCK, bizNo, idemKey,
                                                line.qty(), 0L, scope.operatorId(), remark)
                                        .compose(v -> repository.restockAvailableStock(
                                                conn, scope.tenantId(), line.skuId(), line.qty()))
                                        .compose(rows -> rows > 0
                                                ? Future.succeededFuture()
                                                : Future.failedFuture(new MallException(
                                                        MallErrorCode.SKU_NOT_FOUND, "skuId",
                                                        "Inventory not found for SKU: " + line.skuId())));
                            }));
                }
                return chain;
            });
        });
    }

    @Override
    public Future<AdjustInventoryResult> adjustAvailable(MallScope scope, AdjustInventoryCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            String idemKey = "ADJUST:" + requireNonBlank(command.idempotencyKey(), "idempotencyKey", 120);
            String bizNo = normalizeOptional(command.bizNo(), "bizNo", 64);
            String remark = normalizeOptional(command.remark(), "remark", 255);

            return repository.findBySkuId(pool, scope.tenantId(), command.skuId()).compose(existing -> {
                if (existing == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.SKU_NOT_FOUND, "Inventory not found for SKU: " + command.skuId()));
                }
                return merchantGuard.assertWriteAllowed(scope, existing.merchantId()).compose(ignored ->
                        pool.withTransaction(conn -> repository.insertLog(
                                conn, scope.tenantId(), existing.merchantId(), command.skuId(),
                                InventoryChangeType.ADJUST, bizNo, idemKey,
                                command.deltaQty(), 0L, scope.operatorId(), remark)
                                .recover(cause -> {
                                    if (duplicate(cause)) {
                                        return Future.failedFuture(new DuplicateKeySignal());
                                    }
                                    return Future.failedFuture(cause);
                                })
                                .compose(v -> repository.adjustAvailableStock(
                                        conn, scope.tenantId(), existing.merchantId(),
                                        command.skuId(), command.deltaQty()))
                                .compose(rows -> {
                                    if (rows == 0) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.INSUFFICIENT_STOCK, "deltaQty",
                                                "Insufficient available stock for adjustment on SKU "
                                                        + command.skuId()));
                                    }
                                    return repository.findBySkuId(conn, scope.tenantId(), command.skuId())
                                            .map(updated -> new AdjustInventoryResult(updated, false));
                                }))
                                .recover(cause -> {
                                    if (cause instanceof DuplicateKeySignal) {
                                        // Fresh read-only query AFTER transaction rollback to avoid stale MVCC snapshot.
                                        return repository.findBySkuId(pool, scope.tenantId(), command.skuId())
                                                .map(current -> new AdjustInventoryResult(current, true));
                                    }
                                    return Future.failedFuture(cause);
                                }));
            });
        });
    }

    @Override
    public Future<Inventory> getBySkuId(MallScope scope, long skuId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(skuId > 0, "skuId", "skuId must be positive");
            return merchantGuard.requireReadScope(scope).compose(resolved ->
                    repository.findBySkuId(pool, scope.tenantId(), skuId).map(inv -> {
                        if (inv == null) {
                            throw new MallException(MallErrorCode.SKU_NOT_FOUND,
                                    "Inventory not found for SKU: " + skuId);
                        }
                        if (!resolved.platformGlobalRead()
                                && !Objects.equals(resolved.scopedMerchantId(), inv.merchantId())) {
                            throw new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED,
                                    "Access denied for merchant " + inv.merchantId() + " SKU " + skuId);
                        }
                        return inv;
                    }));
        });
    }

    @Override
    public Future<PageResult<InventoryLog>> listLogs(MallScope scope, long skuId, int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(skuId > 0, "skuId", "skuId must be positive");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            return getBySkuId(scope, skuId)
                    .compose(ignored -> repository.listLogs(pool, scope.tenantId(), skuId, page, pageSize));
        });
    }

    private Future<InventoryReservationResult> executeReserve(
            SqlConnection conn, MallScope scope, ReserveInventoryCommand command,
            List<ReserveInventoryLine> sortedLines, boolean failOnDuplicate) {
        String reservationNo = command.reservationNo().strip();
        String bizType = command.bizType().strip();
        String bizNo = command.bizNo().strip();
        List<Long> skuIds = sortedLines.stream().map(ReserveInventoryLine::skuId).toList();

        // Plain non-locking SELECT first to resolve immutable merchantId and fail fast on unknown SKUs.
        return repository.findMerchantIdsBySkuIds(conn, scope.tenantId(), skuIds).compose(merchantIds -> {
            for (Long skuId : skuIds) {
                if (!merchantIds.containsKey(skuId)) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.SKU_NOT_FOUND, "SKU not found: " + skuId));
                }
            }
            // Step A: mall_inventory_reservation (sku_id ASC)
            Future<Void> stepA = Future.succeededFuture();
            for (ReserveInventoryLine line : sortedLines) {
                long merchantId = merchantIds.get(line.skuId());
                stepA = stepA.compose(ignored -> repository.insertReservation(
                        conn, scope.tenantId(), merchantId, reservationNo, bizType, bizNo,
                        line.skuId(), line.qty(), command.expiresAt()));
            }
            stepA = stepA.recover(cause -> {
                if (duplicate(cause)) {
                    if (failOnDuplicate) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.RESERVATION_DUPLICATE, "reservationNo",
                                "Duplicate reservationNo: " + reservationNo));
                    }
                    return Future.failedFuture(new DuplicateKeySignal());
                }
                return Future.failedFuture(cause);
            });

            // Step B: mall_inventory atomic conditional deduct (sku_id ASC)
            Future<Void> stepB = stepA;
            for (ReserveInventoryLine line : sortedLines) {
                stepB = stepB.compose(ignored -> repository.reserveStock(
                        conn, scope.tenantId(), line.skuId(), line.qty())
                        .compose(rows -> rows > 0
                                ? Future.succeededFuture()
                                : Future.failedFuture(new MallException(
                                        MallErrorCode.INSUFFICIENT_STOCK, "skuId",
                                        "Insufficient available stock for SKU " + line.skuId()))));
            }

            // Step C: mall_inventory_log append-only (sku_id ASC)
            Future<Void> stepC = stepB;
            for (ReserveInventoryLine line : sortedLines) {
                long merchantId = merchantIds.get(line.skuId());
                String idemKey = "RESERVE:" + reservationNo + ":" + line.skuId();
                stepC = stepC.compose(ignored -> repository.insertLog(
                        conn, scope.tenantId(), merchantId, line.skuId(),
                        InventoryChangeType.RESERVE, bizNo, idemKey,
                        -line.qty(), line.qty(), scope.operatorId(), null));
            }

            return stepC.compose(ignored -> repository.findReservations(conn, scope.tenantId(), reservationNo))
                    .map(rows -> new InventoryReservationResult(
                            reservationNo, ReservationStatus.RESERVED, false, rows));
        });
    }

    private Future<InventoryReservationResult> replayReserveAfterRollback(
            String tenantId, String reservationNo, List<ReserveInventoryLine> sortedLines) {
        return repository.findReservations(pool, tenantId, reservationNo).map(existing -> {
            if (existing.size() != sortedLines.size()) {
                throw new MallException(MallErrorCode.INVENTORY_RESERVATION_CONFLICT, "reservationNo",
                        "Reservation already exists with different SKU count: " + reservationNo);
            }
            for (int i = 0; i < sortedLines.size(); i++) {
                InventoryReservation row = existing.get(i);
                ReserveInventoryLine req = sortedLines.get(i);
                if (row.skuId() != req.skuId() || row.qty() != req.qty()) {
                    throw new MallException(MallErrorCode.INVENTORY_RESERVATION_CONFLICT, "reservationNo",
                            "Reservation already exists with conflicting lines: " + reservationNo);
                }
            }
            ReservationStatus status = existing.getFirst().status();
            return new InventoryReservationResult(reservationNo, status, true, existing);
        });
    }

    private Future<InventoryReservationResult> executeConfirm(
            SqlConnection conn, MallScope scope, String reservationNo, String bizNo) {
        return repository.lockReservations(conn, scope.tenantId(), reservationNo).compose(rows -> {
            if (rows.isEmpty()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.RESERVATION_NOT_FOUND, "Reservation not found: " + reservationNo));
            }
            boolean allConfirmed = true;
            for (InventoryReservation row : rows) {
                if (row.status() == ReservationStatus.RELEASED) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.RESERVATION_STATE_CONFLICT,
                            "Cannot confirm reservation already RELEASED: " + reservationNo));
                }
                if (row.status() != ReservationStatus.CONFIRMED) {
                    allConfirmed = false;
                }
            }
            if (allConfirmed) {
                return Future.succeededFuture(new InventoryReservationResult(
                        reservationNo, ReservationStatus.CONFIRMED, true, rows));
            }
            for (InventoryReservation row : rows) {
                if (row.status() != ReservationStatus.RESERVED) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.RESERVATION_STATE_CONFLICT,
                            "Mixed reservation state for: " + reservationNo));
                }
            }

            // Step A: mall_inventory_reservation -> CONFIRMED (sku_id ASC)
            Future<Void> chain = Future.succeededFuture();
            for (InventoryReservation row : rows) {
                chain = chain.compose(ignored -> repository.markReservationConfirmed(conn, row.id())
                        .compose(updated -> updated > 0
                                ? Future.succeededFuture()
                                : Future.failedFuture(new MallException(
                                        MallErrorCode.RESERVATION_STATE_CONFLICT,
                                        "Reservation state changed concurrently: " + reservationNo))));
            }
            // Step B: mall_inventory reserved -> sold (sku_id ASC)
            for (InventoryReservation row : rows) {
                chain = chain.compose(ignored -> repository.confirmStock(
                        conn, scope.tenantId(), row.skuId(), row.qty())
                        .compose(updated -> updated > 0
                                ? Future.succeededFuture()
                                : Future.failedFuture(new MallException(
                                        MallErrorCode.RESERVATION_STATE_CONFLICT,
                                        "Insufficient reserved stock on confirm for SKU " + row.skuId()))));
            }
            // Step C: mall_inventory_log CONFIRM (sku_id ASC)
            for (InventoryReservation row : rows) {
                String effectiveBizNo = bizNo != null ? bizNo : row.bizNo();
                String idemKey = "CONFIRM:" + reservationNo + ":" + row.skuId();
                chain = chain.compose(ignored -> repository.insertLog(
                        conn, scope.tenantId(), row.merchantId(), row.skuId(),
                        InventoryChangeType.CONFIRM, effectiveBizNo, idemKey,
                        0L, -row.qty(), scope.operatorId(), null));
            }

            return chain.compose(ignored -> repository.findReservations(conn, scope.tenantId(), reservationNo))
                    .map(updatedRows -> new InventoryReservationResult(
                            reservationNo, ReservationStatus.CONFIRMED, false, updatedRows));
        });
    }

    private Future<InventoryReservationResult> executeRelease(
            SqlConnection conn, MallScope scope, String reservationNo, String bizNo, String releaseReason) {
        return repository.lockReservations(conn, scope.tenantId(), reservationNo).compose(rows -> {
            if (rows.isEmpty()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.RESERVATION_NOT_FOUND, "Reservation not found: " + reservationNo));
            }
            boolean allReleased = true;
            for (InventoryReservation row : rows) {
                if (row.status() == ReservationStatus.CONFIRMED) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.RESERVATION_STATE_CONFLICT,
                            "Cannot release reservation already CONFIRMED: " + reservationNo));
                }
                if (row.status() != ReservationStatus.RELEASED) {
                    allReleased = false;
                }
            }
            if (allReleased) {
                return Future.succeededFuture(new InventoryReservationResult(
                        reservationNo, ReservationStatus.RELEASED, true, rows));
            }
            for (InventoryReservation row : rows) {
                if (row.status() != ReservationStatus.RESERVED) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.RESERVATION_STATE_CONFLICT,
                            "Mixed reservation state for: " + reservationNo));
                }
            }

            // Step A: mall_inventory_reservation -> RELEASED (sku_id ASC)
            Future<Void> chain = Future.succeededFuture();
            for (InventoryReservation row : rows) {
                chain = chain.compose(ignored -> repository.markReservationReleased(conn, row.id(), releaseReason)
                        .compose(updated -> updated > 0
                                ? Future.succeededFuture()
                                : Future.failedFuture(new MallException(
                                        MallErrorCode.RESERVATION_STATE_CONFLICT,
                                        "Reservation state changed concurrently: " + reservationNo))));
            }
            // Step B: mall_inventory reserved -> available (sku_id ASC)
            for (InventoryReservation row : rows) {
                chain = chain.compose(ignored -> repository.releaseStock(
                        conn, scope.tenantId(), row.skuId(), row.qty())
                        .compose(updated -> updated > 0
                                ? Future.succeededFuture()
                                : Future.failedFuture(new MallException(
                                        MallErrorCode.RESERVATION_STATE_CONFLICT,
                                        "Insufficient reserved stock on release for SKU " + row.skuId()))));
            }
            // Step C: mall_inventory_log RELEASE (sku_id ASC)
            for (InventoryReservation row : rows) {
                String effectiveBizNo = bizNo != null ? bizNo : row.bizNo();
                String idemKey = "RELEASE:" + reservationNo + ":" + row.skuId();
                chain = chain.compose(ignored -> repository.insertLog(
                        conn, scope.tenantId(), row.merchantId(), row.skuId(),
                        InventoryChangeType.RELEASE, effectiveBizNo, idemKey,
                        row.qty(), -row.qty(), scope.operatorId(), releaseReason));
            }

            return chain.compose(ignored -> repository.findReservations(conn, scope.tenantId(), reservationNo))
                    .map(updatedRows -> new InventoryReservationResult(
                            reservationNo, ReservationStatus.RELEASED, false, updatedRows));
        });
    }

    private static void validateReserveArgs(MallScope scope, ReserveInventoryCommand command) {
        require(scope != null, "scope", "scope is required");
        require(command != null, "command", "command is required");
        requireNonBlank(command.reservationNo(), "reservationNo", 64);
        requireNonBlank(command.bizType(), "bizType", 32);
        requireNonBlank(command.bizNo(), "bizNo", 64);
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

    private static final class DuplicateKeySignal extends RuntimeException {
        DuplicateKeySignal() {
            super(null, null, false, false);
        }
    }
}
