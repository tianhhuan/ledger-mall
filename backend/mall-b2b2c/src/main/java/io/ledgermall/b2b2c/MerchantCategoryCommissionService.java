package io.ledgermall.b2b2c;

import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.b2b2c.B2b2cSql.*;

/**
 * Service managing per-merchant per-category commission overrides in {@code mall_merchant_category_commission}.
 */
public final class MerchantCategoryCommissionService {
    private final Pool pool;

    public MerchantCategoryCommissionService(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    public Future<List<CategoryCommissionRule>> listRules(MallScope scope, long merchantId) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(merchantId > 0L, "merchantId", "merchantId must be positive");
            return requireMerchantExists(scope.tenantId(), merchantId).compose(ignored ->
                    query(pool, """
                                    SELECT id, tenant_id, merchant_id, category_id, commission_bps,
                                           status, remark, created_at, updated_at
                                    FROM mall_merchant_category_commission
                                    WHERE tenant_id = ? AND merchant_id = ?
                                    ORDER BY category_id ASC, id ASC
                                    """, scope.tenantId(), merchantId)
                            .map(rs -> rows(rs, MerchantCategoryCommissionService::mapRule)));
        });
    }

    public Future<CategoryCommissionRule> upsertRule(MallScope scope, long merchantId, long categoryId,
                                                     int commissionBps, String status, String rawRemark) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(merchantId > 0L, "merchantId", "merchantId must be positive");
            require(categoryId > 0L, "categoryId", "categoryId must be positive");
            require(commissionBps >= 0 && commissionBps <= 5_000, "commissionBps",
                    "commissionBps must be between 0 and 5000");
            String normStatus = status == null || status.isBlank() ? "ACTIVE" : status.strip();
            require("ACTIVE".equals(normStatus) || "DISABLED".equals(normStatus),
                    "status", "status must be ACTIVE or DISABLED");
            String remark = normalizeOptional(rawRemark, "remark", 255);

            return requireMerchantExists(scope.tenantId(), merchantId)
                    .compose(ignored -> requireCategoryExists(scope.tenantId(), categoryId))
                    .compose(ignored -> pool.withTransaction(conn -> query(conn, """
                                    INSERT INTO mall_merchant_category_commission
                                        (tenant_id, merchant_id, category_id, commission_bps, status, remark,
                                         created_at, updated_at)
                                    VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                                    ON DUPLICATE KEY UPDATE
                                        commission_bps = VALUES(commission_bps),
                                        status = VALUES(status),
                                        remark = VALUES(remark),
                                        updated_at = UTC_TIMESTAMP(3)
                                    """, scope.tenantId(), merchantId, categoryId, commissionBps, normStatus, remark)
                            .compose(v -> first(conn, """
                                    SELECT id, tenant_id, merchant_id, category_id, commission_bps,
                                           status, remark, created_at, updated_at
                                    FROM mall_merchant_category_commission
                                    WHERE merchant_id = ? AND category_id = ?
                                    """, merchantId, categoryId))
                            .map(MerchantCategoryCommissionService::mapRule)));
        });
    }

    public Future<Boolean> deleteRule(MallScope scope, long merchantId, long categoryId) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(merchantId > 0L, "merchantId", "merchantId must be positive");
            require(categoryId > 0L, "categoryId", "categoryId must be positive");
            return requireMerchantExists(scope.tenantId(), merchantId).compose(ignored ->
                    query(pool, """
                                    DELETE FROM mall_merchant_category_commission
                                    WHERE tenant_id = ? AND merchant_id = ? AND category_id = ?
                                    """, scope.tenantId(), merchantId, categoryId)
                            .map(res -> res.rowCount() > 0));
        });
    }

    private Future<Void> requireMerchantExists(String tenantId, long merchantId) {
        return first(pool, "SELECT id FROM mall_merchant WHERE tenant_id = ? AND id = ?", tenantId, merchantId)
                .compose(row -> row == null
                        ? Future.failedFuture(new B2b2cException(
                                B2b2cErrorCode.MERCHANT_NOT_FOUND, "merchantId", "Merchant not found: " + merchantId))
                        : Future.succeededFuture());
    }

    private Future<Void> requireCategoryExists(String tenantId, long categoryId) {
        return first(pool, "SELECT id FROM mall_category WHERE tenant_id = ? AND id = ?", tenantId, categoryId)
                .compose(row -> row == null
                        ? Future.failedFuture(new B2b2cException(
                                B2b2cErrorCode.CATEGORY_NOT_FOUND, "categoryId", "Category not found: " + categoryId))
                        : Future.succeededFuture());
    }

    private static CategoryCommissionRule mapRule(Row row) {
        return new CategoryCommissionRule(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getLong("category_id"),
                row.getInteger("commission_bps"),
                row.getString("status"),
                row.getString("remark"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    public record CategoryCommissionRule(
            long id,
            String tenantId,
            long merchantId,
            long categoryId,
            int commissionBps,
            String status,
            String remark,
            Instant createdAt,
            Instant updatedAt) {}
}
