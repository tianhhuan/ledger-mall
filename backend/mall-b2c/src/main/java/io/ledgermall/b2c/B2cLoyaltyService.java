package io.ledgermall.b2c;

import io.adminplatform.api.ApiException;
import io.ledgermall.b2c.B2cLoyaltyModels.AdjustPointsResult;
import io.ledgermall.b2c.B2cLoyaltyModels.LoyaltyProfileView;
import io.ledgermall.b2c.B2cLoyaltyModels.MemberLoyaltyAccount;
import io.ledgermall.b2c.B2cLoyaltyModels.MemberTier;
import io.ledgermall.b2c.B2cLoyaltyModels.PointsLedgerEntry;
import io.ledgermall.b2c.B2cLoyaltyModels.RedeemCouponResult;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.UserCoupon;
import io.ledgermall.core.service.CouponService;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.b2c.B2cSql.*;

/**
 * B2C member tier &amp; points loyalty service supporting tier configuration, profile &amp; ledger queries,
 * transactional coupon redemption with rollback-before-replay idempotency, and admin points adjustment.
 */
public final class B2cLoyaltyService {
    private static final String DEFAULT_TIER_CODE = "BRONZE";

    private final Pool pool;
    private final CouponService couponService;

    public B2cLoyaltyService(Pool pool, CouponService couponService) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.couponService = Objects.requireNonNull(couponService, "couponService");
    }

    public Future<List<MemberTier>> listTiers() {
        return listTiers(MallScope.DEFAULT_TENANT);
    }

    public Future<List<MemberTier>> listTiers(String tenantId) {
        String effectiveTenant = (tenantId == null || tenantId.isBlank()) ? MallScope.DEFAULT_TENANT : tenantId;
        return query(pool, """
                SELECT id, tier_code, tier_name, min_growth_value, points_rate_bps,
                       sort_order, status, created_at, updated_at
                FROM mall_b2c_member_tier
                WHERE tenant_id = ?
                ORDER BY sort_order ASC, id ASC
                """, effectiveTenant)
                .compose(rs -> {
                    List<MemberTier> list = rows(rs, B2cLoyaltyService::mapTier);
                    if (!list.isEmpty() || MallScope.DEFAULT_TENANT.equals(effectiveTenant)) {
                        return Future.succeededFuture(list);
                    }
                    return query(pool, """
                            SELECT id, tier_code, tier_name, min_growth_value, points_rate_bps,
                                   sort_order, status, created_at, updated_at
                            FROM mall_b2c_member_tier
                            WHERE tenant_id = ?
                            ORDER BY sort_order ASC, id ASC
                            """, MallScope.DEFAULT_TENANT)
                            .map(fb -> rows(fb, B2cLoyaltyService::mapTier));
                });
    }

    public Future<MemberTier> updateTier(String rawTierCode, String tierName, Long minGrowthValue,
                                         Integer pointsRateBps, Integer sortOrder, String status) {
        return updateTier(MallScope.DEFAULT_TENANT, rawTierCode, tierName, minGrowthValue,
                pointsRateBps, sortOrder, status);
    }

    public Future<MemberTier> updateTier(String tenantId, String rawTierCode, String tierName, Long minGrowthValue,
                                         Integer pointsRateBps, Integer sortOrder, String status) {
        String effectiveTenant = (tenantId == null || tenantId.isBlank()) ? MallScope.DEFAULT_TENANT : tenantId;
        return checked(() -> {
            String tierCode = requireNonBlank(rawTierCode, "tierCode", 32);
            String cleanName = normalizeOptional(tierName, "tierName", 64);
            if (minGrowthValue != null) {
                require(minGrowthValue >= 0L, "minGrowthValue", "minGrowthValue must be >= 0");
            }
            if (pointsRateBps != null) {
                require(pointsRateBps >= 0 && pointsRateBps <= 100_000, "pointsRateBps",
                        "pointsRateBps must be between 0 and 100000");
            }
            String cleanStatus = normalizeOptional(status, "status", 16);
            if (cleanStatus != null) {
                require("ACTIVE".equals(cleanStatus) || "DISABLED".equals(cleanStatus), "status",
                        "status must be ACTIVE or DISABLED");
            }
            return pool.withTransaction(conn -> first(conn, """
                            SELECT id, tier_code, tier_name, min_growth_value, points_rate_bps,
                                   sort_order, status, created_at, updated_at
                            FROM mall_b2c_member_tier
                            WHERE tenant_id = ? AND tier_code = ?
                            FOR UPDATE
                            """, effectiveTenant, tierCode)
                    .compose(row -> {
                        if (row == null) {
                            return Future.failedFuture(new ApiException(
                                    404, "MALL_B2C_TIER_NOT_FOUND", "Tier not found: " + tierCode));
                        }
                        String nextName = cleanName != null ? cleanName : row.getString("tier_name");
                        long nextGrowth = minGrowthValue != null ? minGrowthValue : row.getLong("min_growth_value");
                        int nextRate = pointsRateBps != null ? pointsRateBps : row.getInteger("points_rate_bps");
                        int nextSort = sortOrder != null ? sortOrder : row.getInteger("sort_order");
                        String nextStatus = cleanStatus != null ? cleanStatus : row.getString("status");
                        return query(conn, """
                                        UPDATE mall_b2c_member_tier
                                        SET tier_name = ?,
                                            min_growth_value = ?,
                                            points_rate_bps = ?,
                                            sort_order = ?,
                                            status = ?,
                                            updated_at = UTC_TIMESTAMP(3)
                                        WHERE tenant_id = ? AND tier_code = ?
                                        """, nextName, nextGrowth, nextRate, nextSort, nextStatus,
                                        effectiveTenant, tierCode)
                                .compose(ignored -> first(conn, """
                                        SELECT id, tier_code, tier_name, min_growth_value, points_rate_bps,
                                               sort_order, status, created_at, updated_at
                                        FROM mall_b2c_member_tier
                                        WHERE tenant_id = ? AND tier_code = ?
                                        """, effectiveTenant, tierCode))
                                .map(B2cLoyaltyService::mapTier);
                    }));
        });
    }

    public Future<LoyaltyProfileView> getMemberLoyalty(MallScope scope, long memberId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            return requireMemberExists(pool, scope.tenantId(), memberId)
                    .compose(ignored -> loadAccountOrDefault(pool, scope.tenantId(), memberId))
                    .compose(account -> listTiers(scope.tenantId()).map(tiers -> buildProfileView(account, tiers)));
        });
    }

    public Future<PageResult<PointsLedgerEntry>> listMemberPointsLedger(MallScope scope, long memberId,
                                                                        int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            int offset = (page - 1) * pageSize;
            String tenantId = scope.tenantId();
            return first(pool, """
                            SELECT COUNT(*) AS cnt FROM mall_b2c_points_ledger
                            WHERE tenant_id = ? AND member_id = ?
                            """, tenantId, memberId)
                    .compose(countRow -> {
                        long total = countRow == null ? 0L : countRow.getLong("cnt");
                        if (total == 0L) {
                            return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                        }
                        return query(pool, """
                                        SELECT id, member_id, change_type, delta_points, balance_after,
                                               growth_delta, ref_type, ref_id, idempotency_key, remark, created_at
                                        FROM mall_b2c_points_ledger
                                        WHERE tenant_id = ? AND member_id = ?
                                        ORDER BY created_at DESC, id DESC
                                        LIMIT ? OFFSET ?
                                        """, tenantId, memberId, pageSize, offset)
                                .map(rs -> new PageResult<>(
                                        rows(rs, B2cLoyaltyService::mapLedger), total, page, pageSize));
                    });
        });
    }

    public Future<RedeemCouponResult> redeemCoupon(MallScope scope, long memberId, String rawIdempotencyKey,
                                                   long templateId, long pointsCost) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            String clientKey = requireNonBlank(rawIdempotencyKey, "idempotencyKey", 128);
            require(templateId > 0L, "templateId", "templateId must be positive");
            require(pointsCost > 0L, "pointsCost", "pointsCost must be positive");
            String tenantId = scope.tenantId();
            String idemKey = scopedIdempotencyKey("COUPON_REDEEM", memberId, clientKey);

            return findLedgerByIdemKey(pool, tenantId, idemKey).compose(existing -> {
                if (existing != null) {
                    return replayRedeemAfterRead(scope, memberId, existing);
                }
                return pool.withTransaction(conn -> B2cLoyaltyOrderHook.lockOrCreateAccount(conn, tenantId, memberId)
                                .compose(accRow -> findLedgerByIdemKey(conn, tenantId, idemKey).compose(dupInTx -> {
                                    if (dupInTx != null) {
                                        return Future.failedFuture(new DuplicatePointsIdemSignal());
                                    }
                                    return first(conn, """
                                                    SELECT id, merchant_id, status
                                                    FROM mall_coupon_template
                                                    WHERE tenant_id = ? AND id = ?
                                                    """, tenantId, templateId)
                                            .compose(tplRow -> {
                                                if (tplRow == null) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.COUPON_TEMPLATE_NOT_FOUND, "templateId",
                                                            "Coupon template not found: " + templateId));
                                                }
                                                if (tplRow.getLong("merchant_id")
                                                        != B2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.COUPON_MERCHANT_MISMATCH, "templateId",
                                                            "Only self-operated merchant=1 coupons can be redeemed"));
                                                }
                                                if (!"ACTIVE".equals(tplRow.getString("status"))) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.COUPON_NOT_AVAILABLE, "templateId",
                                                            "Coupon template is not active: "
                                                                    + tplRow.getString("status")));
                                                }
                                                long balance = accRow.getLong("points_balance");
                                                if (balance < pointsCost) {
                                                    return Future.failedFuture(insufficientPoints(balance, pointsCost));
                                                }
                                                long newBalance = balance - pointsCost;
                                                long newSpent = Math.addExact(
                                                        accRow.getLong("lifetime_points_spent"), pointsCost);
                                                return couponService.claimCouponWithConnection(
                                                                conn, scope, memberId, templateId)
                                                        .compose(coupon -> query(conn, """
                                                                UPDATE mall_b2c_member_account
                                                                SET points_balance = ?,
                                                                    lifetime_points_spent = ?,
                                                                    version = version + 1,
                                                                    updated_at = UTC_TIMESTAMP(3)
                                                                WHERE tenant_id = ? AND member_id = ?
                                                                """, newBalance, newSpent, tenantId, memberId)
                                                                .compose(ignored -> query(conn, """
                                                                        INSERT INTO mall_b2c_points_ledger
                                                                            (tenant_id, member_id, change_type,
                                                                             delta_points, balance_after, growth_delta,
                                                                             ref_type, ref_id, idempotency_key,
                                                                             remark, created_at)
                                                                        VALUES (?, ?, 'COUPON_REDEEM', ?, ?, 0,
                                                                                'COUPON', ?, ?, ?, UTC_TIMESTAMP(3))
                                                                        """, tenantId, memberId, -pointsCost,
                                                                        newBalance, coupon.couponNo(), idemKey,
                                                                        "Redeem coupon template " + templateId))
                                                                .recover(cause -> {
                                                                    if (duplicateConstraint(cause,
                                                                            "uk_b2c_points_idem")) {
                                                                        return Future.failedFuture(
                                                                                new DuplicatePointsIdemSignal());
                                                                    }
                                                                    return Future.failedFuture(cause);
                                                                })
                                                                .compose(res -> Future.all(
                                                                                loadAccountOrDefault(
                                                                                        conn, tenantId, memberId),
                                                                                findLedgerById(conn, insertedId(res)))
                                                                        .map(all -> new RedeemCouponResult(
                                                                                all.resultAt(0),
                                                                                all.resultAt(1),
                                                                                coupon,
                                                                                false))));
                                            });
                                })))
                        .recover(cause -> {
                            if (cause instanceof DuplicatePointsIdemSignal) {
                                return findLedgerByIdemKey(pool, tenantId, idemKey).compose(replayed -> {
                                    if (replayed == null) {
                                        return Future.failedFuture(new ApiException(
                                                409, "MALL_CONFLICT",
                                                "Idempotent replay conflict for key: " + clientKey));
                                    }
                                    return replayRedeemAfterRead(scope, memberId, replayed);
                                });
                            }
                            return Future.failedFuture(cause);
                        });
            });
        });
    }

    public Future<AdjustPointsResult> adjustPoints(MallScope scope, long memberId, String rawIdempotencyKey,
                                                   long deltaPoints, long growthDelta, String rawRemark) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            String clientKey = requireNonBlank(rawIdempotencyKey, "idempotencyKey", 128);
            require(deltaPoints != 0L, "deltaPoints", "deltaPoints must be non-zero");
            String remark = normalizeOptional(rawRemark, "remark", 255);
            String tenantId = scope.tenantId();
            String idemKey = scopedIdempotencyKey("ADMIN_ADJUST", memberId, clientKey);

            return requireMemberExists(pool, tenantId, memberId)
                    .compose(ignored -> findLedgerByIdemKey(pool, tenantId, idemKey))
                    .compose(existing -> {
                        if (existing != null) {
                            return loadAccountOrDefault(pool, tenantId, memberId)
                                    .map(acc -> new AdjustPointsResult(acc, existing, true));
                        }
                        return pool.withTransaction(conn -> B2cLoyaltyOrderHook.lockOrCreateAccount(
                                                conn, tenantId, memberId)
                                        .compose(accRow -> findLedgerByIdemKey(conn, tenantId, idemKey)
                                                .compose(dupInTx -> {
                                                    if (dupInTx != null) {
                                                        return Future.failedFuture(new DuplicatePointsIdemSignal());
                                                    }
                                                    long balance = accRow.getLong("points_balance");
                                                    long newBalance = Math.addExact(balance, deltaPoints);
                                                    if (newBalance < 0L) {
                                                        return Future.failedFuture(
                                                                insufficientPoints(balance, -deltaPoints));
                                                    }
                                                    long currentGrowth = accRow.getLong("growth_value");
                                                    long newGrowth = Math.max(0L,
                                                            Math.addExact(currentGrowth, growthDelta));
                                                    long actualGrowthDelta = newGrowth - currentGrowth;
                                                    long lifetimeEarned = deltaPoints > 0L
                                                            ? Math.addExact(accRow.getLong("lifetime_points_earned"),
                                                                    deltaPoints)
                                                            : accRow.getLong("lifetime_points_earned");
                                                    long lifetimeSpent = deltaPoints < 0L
                                                            ? Math.addExact(accRow.getLong("lifetime_points_spent"),
                                                                    -deltaPoints)
                                                            : accRow.getLong("lifetime_points_spent");
                                                    String currentTierCode = accRow.getString("tier_code");
                                                    String refId = scope.operatorId() != null
                                                            ? Long.toString(scope.operatorId()) : "ADMIN";

                                                    return B2cLoyaltyOrderHook.resolveHighestTierCode(
                                                                    conn, tenantId, newGrowth, currentTierCode)
                                                            .compose(nextTierCode -> query(conn, """
                                                                    UPDATE mall_b2c_member_account
                                                                    SET tier_code = ?,
                                                                        growth_value = ?,
                                                                        points_balance = ?,
                                                                        lifetime_points_earned = ?,
                                                                        lifetime_points_spent = ?,
                                                                        version = version + 1,
                                                                        updated_at = UTC_TIMESTAMP(3)
                                                                    WHERE tenant_id = ? AND member_id = ?
                                                                    """, nextTierCode, newGrowth, newBalance,
                                                                    lifetimeEarned, lifetimeSpent, tenantId, memberId))
                                                            .compose(v -> query(conn, """
                                                                    INSERT INTO mall_b2c_points_ledger
                                                                        (tenant_id, member_id, change_type,
                                                                         delta_points, balance_after, growth_delta,
                                                                         ref_type, ref_id, idempotency_key,
                                                                         remark, created_at)
                                                                    VALUES (?, ?, 'ADMIN_ADJUST', ?, ?, ?,
                                                                            'ADMIN', ?, ?, ?, UTC_TIMESTAMP(3))
                                                                    """, tenantId, memberId, deltaPoints, newBalance,
                                                                    actualGrowthDelta, refId, idemKey, remark))
                                                            .recover(cause -> {
                                                                if (duplicateConstraint(cause, "uk_b2c_points_idem")) {
                                                                    return Future.failedFuture(
                                                                            new DuplicatePointsIdemSignal());
                                                                }
                                                                return Future.failedFuture(cause);
                                                            })
                                                            .compose(res -> Future.all(
                                                                            loadAccountOrDefault(
                                                                                    conn, tenantId, memberId),
                                                                            findLedgerById(conn, insertedId(res)))
                                                                    .map(all -> new AdjustPointsResult(
                                                                            all.resultAt(0),
                                                                            all.resultAt(1),
                                                                            false)));
                                                })))
                                .recover(cause -> {
                                    if (cause instanceof DuplicatePointsIdemSignal) {
                                        return findLedgerByIdemKey(pool, tenantId, idemKey).compose(replayed -> {
                                            if (replayed == null) {
                                                return Future.failedFuture(new ApiException(
                                                        409, "MALL_CONFLICT",
                                                        "Idempotent replay conflict for key: " + clientKey));
                                            }
                                            return loadAccountOrDefault(pool, tenantId, memberId)
                                                    .map(acc -> new AdjustPointsResult(acc, replayed, true));
                                        });
                                    }
                                    return Future.failedFuture(cause);
                                });
                    });
        });
    }

    private Future<RedeemCouponResult> replayRedeemAfterRead(MallScope scope, long memberId, PointsLedgerEntry entry) {
        return Future.all(
                        loadAccountOrDefault(pool, scope.tenantId(), memberId),
                        couponService.listMemberCoupons(scope, memberId, null))
                .map(all -> {
                    MemberLoyaltyAccount account = all.resultAt(0);
                    List<UserCoupon> coupons = all.resultAt(1);
                    UserCoupon matched = coupons.stream()
                            .filter(c -> c.couponNo().equals(entry.refId()))
                            .findFirst()
                            .orElse(null);
                    return new RedeemCouponResult(account, entry, matched, true);
                });
    }

    private static Future<Void> requireMemberExists(SqlClient client, String tenantId, long memberId) {
        return first(client, "SELECT id FROM mall_member WHERE tenant_id = ? AND id = ?", tenantId, memberId)
                .compose(row -> row == null
                        ? Future.failedFuture(new MallException(
                                MallErrorCode.MEMBER_NOT_FOUND, "memberId", "Member not found: " + memberId))
                        : Future.succeededFuture());
    }

    private static Future<MemberLoyaltyAccount> loadAccountOrDefault(SqlClient client, String tenantId, long memberId) {
        return first(client, """
                        SELECT member_id, tier_code, growth_value, points_balance,
                               lifetime_points_earned, lifetime_points_spent, version, created_at, updated_at
                        FROM mall_b2c_member_account
                        WHERE tenant_id = ? AND member_id = ?
                        """, tenantId, memberId)
                .map(row -> {
                    if (row == null) {
                        Instant now = Instant.now();
                        return new MemberLoyaltyAccount(
                                memberId, DEFAULT_TIER_CODE, 0L, 0L, 0L, 0L, 0L, now, now);
                    }
                    return mapAccount(row);
                });
    }

    private static Future<PointsLedgerEntry> findLedgerById(SqlClient client, long id) {
        return first(client, """
                        SELECT id, member_id, change_type, delta_points, balance_after,
                               growth_delta, ref_type, ref_id, idempotency_key, remark, created_at
                        FROM mall_b2c_points_ledger
                        WHERE id = ?
                        """, id)
                .map(row -> row == null ? null : mapLedger(row));
    }

    private static Future<PointsLedgerEntry> findLedgerByIdemKey(SqlClient client, String tenantId, String idemKey) {
        return first(client, """
                        SELECT id, member_id, change_type, delta_points, balance_after,
                               growth_delta, ref_type, ref_id, idempotency_key, remark, created_at
                        FROM mall_b2c_points_ledger
                        WHERE tenant_id = ? AND idempotency_key = ?
                        """, tenantId, idemKey)
                .map(row -> row == null ? null : mapLedger(row));
    }

    private static LoyaltyProfileView buildProfileView(MemberLoyaltyAccount account, List<MemberTier> tiers) {
        MemberTier current = tiers.stream()
                .filter(t -> t.tierCode().equals(account.tierCode()))
                .findFirst()
                .orElse(null);
        MemberTier next = tiers.stream()
                .filter(t -> "ACTIVE".equals(t.status()) && t.minGrowthValue() > account.growthValue())
                .findFirst()
                .orElse(null);
        return new LoyaltyProfileView(account, current, next);
    }

    private static String scopedIdempotencyKey(String prefix, long memberId, String rawKey) {
        String candidate = prefix + ":" + memberId + ":" + rawKey;
        if (candidate.length() <= 128) {
            return candidate;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(candidate.getBytes(StandardCharsets.UTF_8));
            return prefix + ":" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static ApiException insufficientPoints(long available, long required) {
        return new ApiException(409, "MALL_B2C_INSUFFICIENT_POINTS",
                "Insufficient points balance: available=" + available + ", required=" + required);
    }

    private static MemberTier mapTier(Row row) {
        return new MemberTier(
                row.getLong("id"),
                row.getString("tier_code"),
                row.getString("tier_name"),
                row.getLong("min_growth_value"),
                row.getInteger("points_rate_bps"),
                row.getInteger("sort_order"),
                row.getString("status"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static MemberLoyaltyAccount mapAccount(Row row) {
        return new MemberLoyaltyAccount(
                row.getLong("member_id"),
                row.getString("tier_code"),
                row.getLong("growth_value"),
                row.getLong("points_balance"),
                row.getLong("lifetime_points_earned"),
                row.getLong("lifetime_points_spent"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static PointsLedgerEntry mapLedger(Row row) {
        return new PointsLedgerEntry(
                row.getLong("id"),
                row.getLong("member_id"),
                row.getString("change_type"),
                row.getLong("delta_points"),
                row.getLong("balance_after"),
                row.getLong("growth_delta"),
                row.getString("ref_type"),
                row.getString("ref_id"),
                row.getString("idempotency_key"),
                row.getString("remark"),
                instant(row, "created_at"));
    }

    private static final class DuplicatePointsIdemSignal extends RuntimeException {
        DuplicatePointsIdemSignal() {
            super(null, null, false, false);
        }
    }
}
