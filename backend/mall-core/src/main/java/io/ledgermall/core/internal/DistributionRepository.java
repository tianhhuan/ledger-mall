package io.ledgermall.core.internal;

import io.ledgermall.core.model.DistributionModels.DistributionConfig;
import io.ledgermall.core.model.DistributionModels.DistributionOrder;
import io.ledgermall.core.model.DistributionModels.DistributorProfile;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static io.ledgermall.core.internal.MallSql.*;

final class DistributionRepository {
    private static final String DIST_COLUMNS = """
            id, tenant_id, member_id, parent_member_id, grandparent_member_id, invite_code, status,
            total_commission_cents, frozen_commission_cents, available_commission_cents,
            created_at, updated_at
            """;

    private static final String ORDER_COLUMNS = """
            id, tenant_id, order_id, order_no, pay_order_no, buyer_member_id, beneficiary_member_id,
            level, commission_base_cents, commission_bps, commission_cents, ledger_hold_id,
            status, freeze_until, settled_at, released_at, release_reason, created_at
            """;

    Future<DistributionConfig> findConfig(SqlClient client, String tenantId) {
        return first(client, """
                        SELECT tenant_id, enabled, level1_bps, level2_bps, freeze_days, updated_at
                        FROM mall_distribution_config
                        WHERE tenant_id = ?
                        """, tenantId)
                .compose(row -> {
                    if (row != null || MallScope.DEFAULT_TENANT.equals(tenantId)) {
                        return Future.succeededFuture(row == null
                                ? new DistributionConfig(tenantId, true, 500, 200, 7, Instant.now())
                                : mapConfig(row));
                    }
                    return first(client, """
                                    SELECT tenant_id, enabled, level1_bps, level2_bps, freeze_days, updated_at
                                    FROM mall_distribution_config
                                    WHERE tenant_id = ?
                                    """, MallScope.DEFAULT_TENANT)
                            .map(fb -> fb == null
                                    ? new DistributionConfig(tenantId, true, 500, 200, 7, Instant.now())
                                    : new DistributionConfig(tenantId, fb.getBoolean("enabled"),
                                            fb.getInteger("level1_bps"), fb.getInteger("level2_bps"),
                                            fb.getInteger("freeze_days"), instant(fb, "updated_at")));
                });
    }

    Future<DistributionConfig> upsertConfig(SqlConnection conn, String tenantId, boolean enabled,
                                            int level1Bps, int level2Bps, int freezeDays, Long updatedBy) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_distribution_config
                    (tenant_id, enabled, level1_bps, level2_bps, freeze_days, updated_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    enabled = VALUES(enabled),
                    level1_bps = VALUES(level1_bps),
                    level2_bps = VALUES(level2_bps),
                    freeze_days = VALUES(freeze_days),
                    updated_by = VALUES(updated_by),
                    updated_at = VALUES(updated_at)
                """, tenantId, enabled ? 1 : 0, level1Bps, level2Bps, freezeDays, updatedBy, now, now)
                .compose(ignored -> findConfig(conn, tenantId));
    }

    Future<Boolean> memberExists(SqlClient client, String tenantId, long memberId) {
        return first(client, "SELECT id FROM mall_member WHERE tenant_id = ? AND id = ?", tenantId, memberId)
                .map(row -> row != null);
    }

    Future<DistributorProfile> findByMemberId(SqlClient client, String tenantId, long memberId) {
        return first(client, "SELECT " + DIST_COLUMNS
                        + " FROM mall_distributor WHERE tenant_id = ? AND member_id = ?",
                tenantId, memberId).map(row -> row == null ? null : mapProfile(row, 0L));
    }

    Future<DistributorProfile> lockByMemberId(SqlConnection conn, String tenantId, long memberId) {
        return first(conn, "SELECT " + DIST_COLUMNS
                        + " FROM mall_distributor WHERE tenant_id = ? AND member_id = ? FOR UPDATE",
                tenantId, memberId).map(row -> row == null ? null : mapProfile(row, 0L));
    }

    Future<DistributorProfile> findByInviteCode(SqlClient client, String tenantId, String inviteCode) {
        return first(client, "SELECT " + DIST_COLUMNS
                        + " FROM mall_distributor WHERE tenant_id = ? AND invite_code = ?",
                tenantId, inviteCode).map(row -> row == null ? null : mapProfile(row, 0L));
    }

    Future<DistributorProfile> lockOrCreateDistributor(SqlConnection conn, String tenantId, long memberId,
                                                       String inviteCode) {
        return lockByMemberId(conn, tenantId, memberId).compose(existing -> {
            if (existing != null) {
                return Future.succeededFuture(existing);
            }
            var now = now();
            return query(conn, """
                            INSERT IGNORE INTO mall_distributor
                                (tenant_id, member_id, invite_code, status,
                                 total_commission_cents, frozen_commission_cents, available_commission_cents,
                                 version, created_at, updated_at)
                            VALUES (?, ?, ?, 'ACTIVE', 0, 0, 0, 1, ?, ?)
                            """, tenantId, memberId, inviteCode, now, now)
                    .compose(ignored -> lockByMemberId(conn, tenantId, memberId));
        });
    }

    Future<Void> updateReferrer(SqlConnection conn, String tenantId, long memberId,
                                long parentMemberId, Long grandparentMemberId) {
        return query(conn, """
                UPDATE mall_distributor
                SET parent_member_id = ?,
                    grandparent_member_id = ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND member_id = ?
                """, parentMemberId, grandparentMemberId, tenantId, memberId).mapEmpty();
    }

    Future<Void> addFrozenCommission(SqlConnection conn, String tenantId, long memberId, long addCents) {
        return query(conn, """
                UPDATE mall_distributor
                SET total_commission_cents = total_commission_cents + ?,
                    frozen_commission_cents = frozen_commission_cents + ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND member_id = ?
                """, addCents, addCents, tenantId, memberId).mapEmpty();
    }

    Future<Void> settleFrozenCommission(SqlConnection conn, String tenantId, long memberId, long cents) {
        return query(conn, """
                UPDATE mall_distributor
                SET frozen_commission_cents = GREATEST(0, frozen_commission_cents - ?),
                    available_commission_cents = available_commission_cents + ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND member_id = ?
                """, cents, cents, tenantId, memberId).mapEmpty();
    }

    Future<Void> releaseFrozenCommission(SqlConnection conn, String tenantId, long memberId, long cents) {
        return query(conn, """
                UPDATE mall_distributor
                SET total_commission_cents = GREATEST(0, total_commission_cents - ?),
                    frozen_commission_cents = GREATEST(0, frozen_commission_cents - ?),
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND member_id = ?
                """, cents, cents, tenantId, memberId).mapEmpty();
    }

    Future<Void> insertDistributionOrder(SqlConnection conn, String tenantId, long orderId, String orderNo,
                                         String payOrderNo, long buyerMemberId, long beneficiaryMemberId,
                                         int level, long commissionBaseCents, int commissionBps,
                                         long commissionCents, String ledgerHoldId, Instant freezeUntil) {
        var now = now();
        return query(conn, """
                INSERT IGNORE INTO mall_distribution_order
                    (tenant_id, order_id, order_no, pay_order_no, buyer_member_id, beneficiary_member_id,
                     level, commission_base_cents, commission_bps, commission_cents, ledger_hold_id,
                     status, freeze_until, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'FROZEN', ?, ?, ?)
                """, tenantId, orderId, orderNo, payOrderNo, buyerMemberId, beneficiaryMemberId,
                level, commissionBaseCents, commissionBps, commissionCents, ledgerHoldId,
                utc(freezeUntil), now, now).mapEmpty();
    }

    Future<List<DistributionOrder>> findFrozenByOrderNo(SqlClient client, String tenantId, String orderNo) {
        return query(client, "SELECT " + ORDER_COLUMNS + """
                FROM mall_distribution_order
                WHERE tenant_id = ? AND order_no = ? AND status = 'FROZEN'
                ORDER BY id ASC
                """, tenantId, orderNo).map(rs -> rows(rs, DistributionRepository::mapOrder));
    }

    Future<List<DistributionOrder>> lockFrozenByOrderNo(SqlConnection conn, String tenantId, String orderNo) {
        return query(conn, "SELECT " + ORDER_COLUMNS + """
                FROM mall_distribution_order
                WHERE tenant_id = ? AND order_no = ? AND status = 'FROZEN'
                ORDER BY id ASC
                FOR UPDATE
                """, tenantId, orderNo).map(rs -> rows(rs, DistributionRepository::mapOrder));
    }

    Future<List<DistributionOrder>> findByOrderNo(SqlClient client, String tenantId, String orderNo) {
        return query(client, "SELECT " + ORDER_COLUMNS + """
                FROM mall_distribution_order
                WHERE tenant_id = ? AND order_no = ?
                ORDER BY id ASC
                """, tenantId, orderNo).map(rs -> rows(rs, DistributionRepository::mapOrder));
    }

    Future<Void> markOrderSettled(SqlConnection conn, String tenantId, long id) {
        return query(conn, """
                UPDATE mall_distribution_order
                SET status = 'SETTLED', settled_at = UTC_TIMESTAMP(3), updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ? AND status = 'FROZEN'
                """, tenantId, id).mapEmpty();
    }

    Future<Void> markOrderReleased(SqlConnection conn, String tenantId, long id, String reason) {
        return query(conn, """
                UPDATE mall_distribution_order
                SET status = 'RELEASED', released_at = UTC_TIMESTAMP(3), release_reason = ?,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ? AND status = 'FROZEN'
                """, reason, tenantId, id).mapEmpty();
    }

    Future<PageResult<DistributorProfile>> listDistributors(SqlClient client, String tenantId,
                                                            Long memberId, String status, int page, int pageSize) {
        var where = new StringBuilder(" WHERE tenant_id = ?");
        var params = new ArrayList<Object>();
        params.add(tenantId);
        if (memberId != null) {
            where.append(" AND member_id = ?");
            params.add(memberId);
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND status = ?");
            params.add(status.strip());
        }
        String countSql = "SELECT COUNT(*) FROM mall_distributor" + where;
        int offset = (page - 1) * pageSize;
        var dataParams = new ArrayList<Object>(params);
        dataParams.add(pageSize);
        dataParams.add(offset);
        String dataSql = "SELECT " + DIST_COLUMNS + " FROM mall_distributor" + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?";
        return client.preparedQuery(countSql).execute(Tuple.from(params)).compose(countRs -> {
            long total = countRs.iterator().next().getLong(0);
            if (total == 0L) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
            }
            return client.preparedQuery(dataSql).execute(Tuple.from(dataParams))
                    .map(rs -> new PageResult<>(rows(rs, r -> mapProfile(r, 0L)), total, page, pageSize));
        });
    }

    Future<PageResult<DistributionOrder>> listOrders(SqlClient client, String tenantId,
                                                     String orderNo, Long beneficiaryMemberId,
                                                     String status, int page, int pageSize) {
        var where = new StringBuilder(" WHERE tenant_id = ?");
        var params = new ArrayList<Object>();
        params.add(tenantId);
        if (orderNo != null && !orderNo.isBlank()) {
            where.append(" AND order_no = ?");
            params.add(orderNo.strip());
        }
        if (beneficiaryMemberId != null) {
            where.append(" AND beneficiary_member_id = ?");
            params.add(beneficiaryMemberId);
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND status = ?");
            params.add(status.strip());
        }
        String countSql = "SELECT COUNT(*) FROM mall_distribution_order" + where;
        int offset = (page - 1) * pageSize;
        var dataParams = new ArrayList<Object>(params);
        dataParams.add(pageSize);
        dataParams.add(offset);
        String dataSql = "SELECT " + ORDER_COLUMNS + " FROM mall_distribution_order" + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?";
        return client.preparedQuery(countSql).execute(Tuple.from(params)).compose(countRs -> {
            long total = countRs.iterator().next().getLong(0);
            if (total == 0L) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
            }
            return client.preparedQuery(dataSql).execute(Tuple.from(dataParams))
                    .map(rs -> new PageResult<>(rows(rs, DistributionRepository::mapOrder), total, page, pageSize));
        });
    }

    private static DistributionConfig mapConfig(Row row) {
        return new DistributionConfig(
                row.getString("tenant_id"),
                row.getBoolean("enabled"),
                row.getInteger("level1_bps"),
                row.getInteger("level2_bps"),
                row.getInteger("freeze_days"),
                instant(row, "updated_at"));
    }

    private static DistributorProfile mapProfile(Row row, long ledgerAvail) {
        return new DistributorProfile(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("member_id"),
                row.getLong("parent_member_id"),
                row.getLong("grandparent_member_id"),
                row.getString("invite_code"),
                row.getString("status"),
                row.getLong("total_commission_cents"),
                row.getLong("frozen_commission_cents"),
                row.getLong("available_commission_cents"),
                ledgerAvail,
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static DistributionOrder mapOrder(Row row) {
        return new DistributionOrder(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("order_id"),
                row.getString("order_no"),
                row.getString("pay_order_no"),
                row.getLong("buyer_member_id"),
                row.getLong("beneficiary_member_id"),
                row.getInteger("level"),
                row.getLong("commission_base_cents"),
                row.getInteger("commission_bps"),
                row.getLong("commission_cents"),
                row.getString("ledger_hold_id"),
                row.getString("status"),
                instant(row, "freeze_until"),
                instant(row, "settled_at"),
                instant(row, "released_at"),
                row.getString("release_reason"),
                instant(row, "created_at"));
    }
}
