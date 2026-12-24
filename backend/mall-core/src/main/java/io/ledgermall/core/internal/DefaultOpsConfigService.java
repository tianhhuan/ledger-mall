package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OpsConfigModels.OpsSlot;
import io.ledgermall.core.model.OpsConfigModels.OpsSlotType;
import io.ledgermall.core.model.OpsConfigModels.PlatformAgreement;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.service.OpsConfigService;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultOpsConfigService implements OpsConfigService {
    private final Pool pool;
    private final OpsConfigRepository repository = new OpsConfigRepository();

    public DefaultOpsConfigService(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    @Override
    public Future<PageResult<OpsSlot>> listAdminSlots(MallScope scope, OpsSlotType slotType,
                                                      String status, int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            return repository.listAdminSlots(pool, scope.tenantId(), slotType, status, page, pageSize);
        });
    }

    @Override
    public Future<OpsSlot> createSlot(MallScope scope, OpsSlotType slotType, String rawTitle, String rawSubtitle,
                                      String rawImageUrl, String rawLinkUrl, Long spuId, int sortOrder,
                                      String rawStatus, Instant startAt, Instant endAt) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(slotType != null, "slotType", "slotType is required");
            String title = requireNonBlank(rawTitle, "title", 128);
            String subtitle = normalizeOptional(rawSubtitle, "subtitle", 255);
            String imageUrl = normalizeOptional(rawImageUrl, "imageUrl", 512);
            String linkUrl = normalizeOptional(rawLinkUrl, "linkUrl", 512);
            if (spuId != null) {
                require(spuId > 0L, "spuId", "spuId must be positive");
            }
            String status = normalizeSlotStatus(rawStatus);
            if (startAt != null && endAt != null) {
                require(endAt.isAfter(startAt), "endAt", "endAt must be after startAt");
            }
            return pool.withTransaction(conn -> MediaLibrary.lockImage(conn, scope, imageUrl)
                    .compose(v -> repository.insertSlot(conn, scope.tenantId(), slotType, title, subtitle,
                            imageUrl, linkUrl, spuId, sortOrder, status, startAt, endAt)));
        });
    }

    @Override
    public Future<OpsSlot> updateSlot(MallScope scope, long id, OpsSlotType slotType, String rawTitle,
                                      String rawSubtitle, String rawImageUrl, String rawLinkUrl, Long spuId,
                                      int sortOrder, String rawStatus, Instant startAt, Instant endAt, long version) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(id > 0L, "id", "id must be positive");
            require(slotType != null, "slotType", "slotType is required");
            String title = requireNonBlank(rawTitle, "title", 128);
            String subtitle = normalizeOptional(rawSubtitle, "subtitle", 255);
            String imageUrl = normalizeOptional(rawImageUrl, "imageUrl", 512);
            String linkUrl = normalizeOptional(rawLinkUrl, "linkUrl", 512);
            if (spuId != null) {
                require(spuId > 0L, "spuId", "spuId must be positive");
            }
            String status = normalizeSlotStatus(rawStatus);
            if (startAt != null && endAt != null) {
                require(endAt.isAfter(startAt), "endAt", "endAt must be after startAt");
            }
            return pool.withTransaction(conn -> repository.lockSlotById(conn, scope.tenantId(), id)
                    .compose(existing -> {
                        if (existing == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.OPS_SLOT_NOT_FOUND, "id", "Ops slot not found: " + id));
                        }
                        long expectedVer = version > 0L ? version : existing.version();
                        if (existing.version() != expectedVer) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                    "Ops slot version mismatch"));
                        }
                        Future<Void> imageCheck = Objects.equals(existing.imageUrl(), imageUrl)
                                ? Future.succeededFuture() : MediaLibrary.lockImage(conn, scope, imageUrl);
                        return imageCheck.compose(v -> repository.updateSlot(
                                        conn, scope.tenantId(), id, slotType, title, subtitle, imageUrl, linkUrl,
                                        spuId, sortOrder, status, startAt, endAt, expectedVer))
                                .compose(rows -> rows == 0
                                        ? Future.failedFuture(new MallException(
                                                MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                                "Ops slot updated concurrently"))
                                        : repository.findSlotById(conn, scope.tenantId(), id));
                    }));
        });
    }

    @Override
    public Future<Boolean> deleteSlot(MallScope scope, long id) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(id > 0L, "id", "id must be positive");
            return pool.withTransaction(conn -> repository.deleteSlot(conn, scope.tenantId(), id))
                    .compose(rows -> rows == 0
                            ? Future.failedFuture(new MallException(
                                    MallErrorCode.OPS_SLOT_NOT_FOUND, "id", "Ops slot not found: " + id))
                            : Future.succeededFuture(true));
        });
    }

    @Override
    public Future<List<OpsSlot>> listStoreSlots(MallScope scope, OpsSlotType slotType) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            return repository.listStoreActiveSlots(pool, scope.tenantId(), slotType);
        });
    }

    @Override
    public Future<List<PlatformAgreement>> listAdminAgreements(MallScope scope) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            return repository.listAgreements(pool, scope.tenantId(), false);
        });
    }

    @Override
    public Future<PlatformAgreement> upsertAgreement(MallScope scope, String rawCode, String rawTitle,
                                                     String rawContent, String rawVersionNo, String rawStatus) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String code = requireNonBlank(rawCode, "agreementCode", 64);
            require(code.matches("[A-Za-z0-9_-]{1,64}"), "agreementCode",
                    "agreementCode must match [A-Za-z0-9_-]{1,64}");
            String title = requireNonBlank(rawTitle, "title", 128);
            require(rawContent != null && !rawContent.isBlank(), "content", "content is required");
            String content = rawContent.strip();
            String versionNo = requireNonBlank(rawVersionNo, "versionNo", 32);
            String status = (rawStatus == null || rawStatus.isBlank()) ? "PUBLISHED" : rawStatus.strip();
            require("PUBLISHED".equals(status) || "DRAFT".equals(status), "status",
                    "status must be PUBLISHED or DRAFT");
            return pool.withTransaction(conn -> repository.upsertAgreement(
                    conn, scope.tenantId(), code, title, content, versionNo, status, scope.operatorId()));
        });
    }

    @Override
    public Future<List<PlatformAgreement>> listStoreAgreements(MallScope scope) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            return repository.listAgreements(pool, scope.tenantId(), true);
        });
    }

    @Override
    public Future<PlatformAgreement> getStoreAgreement(MallScope scope, String rawCode) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String code = requireNonBlank(rawCode, "agreementCode", 64);
            return repository.findAgreementByCode(pool, scope.tenantId(), code, true)
                    .compose(agreement -> agreement == null
                            ? Future.failedFuture(new MallException(
                                    MallErrorCode.AGREEMENT_NOT_FOUND, "agreementCode",
                                    "Agreement not found: " + code))
                            : Future.succeededFuture(agreement));
        });
    }

    private static String normalizeSlotStatus(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return "ACTIVE";
        }
        String trimmed = rawStatus.strip();
        require("ACTIVE".equals(trimmed) || "DISABLED".equals(trimmed), "status",
                "status must be ACTIVE or DISABLED");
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
}
