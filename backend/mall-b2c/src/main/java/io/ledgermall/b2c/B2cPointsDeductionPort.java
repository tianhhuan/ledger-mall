package io.ledgermall.b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.PointsDeductionPort;
import io.vertx.core.Future;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.util.Objects;

import static io.ledgermall.b2c.B2cSql.*;

/**
 * Path A implementation of {@link PointsDeductionPort} backed by {@code mall_b2c_member_account}
 * and {@code mall_b2c_points_ledger} (1 point = 1 cent).
 */
public final class B2cPointsDeductionPort implements PointsDeductionPort {

    @Override
    public Future<Long> previewDeduction(SqlClient client, MallScope scope, long memberId,
                                         long requestedPoints, long maxDeductibleCents) {
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(scope, "scope");
        if (requestedPoints < 0L) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "pointsToUse", "pointsToUse must be >= 0"));
        }
        if (requestedPoints == 0L) {
            return Future.succeededFuture(0L);
        }
        if (memberId <= 0L) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "memberId", "memberId must be positive"));
        }
        return first(client, """
                        SELECT points_balance
                        FROM mall_b2c_member_account
                        WHERE tenant_id = ? AND member_id = ?
                        """, scope.tenantId(), memberId)
                .map(row -> {
                    long balance = row == null ? 0L : row.getLong("points_balance");
                    if (balance < requestedPoints) {
                        throw new MallException(MallErrorCode.INSUFFICIENT_POINTS, "pointsToUse",
                                "Insufficient points balance: available=" + balance + ", requested=" + requestedPoints);
                    }
                    return Math.min(requestedPoints, Math.max(0L, maxDeductibleCents));
                });
    }

    @Override
    public Future<Void> deductInOrderTx(SqlConnection conn, MallScope scope, long memberId,
                                        String payOrderNo, long pointsToDeduct) {
        Objects.requireNonNull(conn, "conn");
        Objects.requireNonNull(scope, "scope");
        if (pointsToDeduct <= 0L) {
            return Future.succeededFuture();
        }
        String tenantId = scope.tenantId();
        String idemKey = "ORDER_DEDUCT:" + payOrderNo;
        return first(conn, """
                        SELECT id FROM mall_b2c_points_ledger
                        WHERE tenant_id = ? AND idempotency_key = ?
                        """, tenantId, idemKey)
                .compose(existing -> {
                    if (existing != null) {
                        return Future.succeededFuture();
                    }
                    return B2cLoyaltyOrderHook.lockOrCreateAccount(conn, tenantId, memberId)
                            .compose(acc -> {
                                long balance = acc.getLong("points_balance");
                                if (balance < pointsToDeduct) {
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.INSUFFICIENT_POINTS, "pointsToUse",
                                            "Insufficient points balance: available=" + balance
                                                    + ", required=" + pointsToDeduct));
                                }
                                long newBalance = balance - pointsToDeduct;
                                long newSpent = Math.addExact(acc.getLong("lifetime_points_spent"), pointsToDeduct);
                                return query(conn, """
                                                UPDATE mall_b2c_member_account
                                                SET points_balance = ?,
                                                    lifetime_points_spent = ?,
                                                    version = version + 1,
                                                    updated_at = UTC_TIMESTAMP(3)
                                                WHERE tenant_id = ? AND member_id = ?
                                                """, newBalance, newSpent, tenantId, memberId)
                                        .compose(ignored -> query(conn, """
                                                INSERT INTO mall_b2c_points_ledger
                                                    (tenant_id, member_id, change_type, delta_points,
                                                     balance_after, growth_delta, ref_type, ref_id,
                                                     idempotency_key, remark, created_at)
                                                VALUES (?, ?, 'ORDER_DEDUCT', ?, ?, 0, 'PAY_ORDER', ?, ?, ?,
                                                        UTC_TIMESTAMP(3))
                                                """, tenantId, memberId, -pointsToDeduct, newBalance,
                                                payOrderNo, idemKey, "Order points deduction " + payOrderNo))
                                        .mapEmpty();
                            });
                });
    }

    @Override
    public Future<Void> refundInOrderTx(SqlConnection conn, MallScope scope, long memberId,
                                        String payOrderNo, long pointsToRefund, String reason) {
        Objects.requireNonNull(conn, "conn");
        Objects.requireNonNull(scope, "scope");
        if (pointsToRefund <= 0L) {
            return Future.succeededFuture();
        }
        String tenantId = scope.tenantId();
        String deductKey = "ORDER_DEDUCT:" + payOrderNo;
        String refundKey = "ORDER_DEDUCT_REFUND:" + payOrderNo;
        return first(conn, """
                        SELECT id FROM mall_b2c_points_ledger
                        WHERE tenant_id = ? AND idempotency_key = ?
                        """, tenantId, refundKey)
                .compose(alreadyRefunded -> {
                    if (alreadyRefunded != null) {
                        return Future.succeededFuture();
                    }
                    return first(conn, """
                                    SELECT id FROM mall_b2c_points_ledger
                                    WHERE tenant_id = ? AND idempotency_key = ?
                                    """, tenantId, deductKey)
                            .compose(deductRow -> {
                                if (deductRow == null) {
                                    return Future.succeededFuture();
                                }
                                return B2cLoyaltyOrderHook.lockOrCreateAccount(conn, tenantId, memberId)
                                        .compose(acc -> {
                                            long newBalance = Math.addExact(
                                                    acc.getLong("points_balance"), pointsToRefund);
                                            long newSpent = Math.max(0L,
                                                    acc.getLong("lifetime_points_spent") - pointsToRefund);
                                            String remark = "Refund points for " + payOrderNo
                                                    + (reason == null ? "" : ": " + reason);
                                            return query(conn, """
                                                            UPDATE mall_b2c_member_account
                                                            SET points_balance = ?,
                                                                lifetime_points_spent = ?,
                                                                version = version + 1,
                                                                updated_at = UTC_TIMESTAMP(3)
                                                            WHERE tenant_id = ? AND member_id = ?
                                                            """, newBalance, newSpent, tenantId, memberId)
                                                    .compose(ignored -> query(conn, """
                                                            INSERT INTO mall_b2c_points_ledger
                                                                (tenant_id, member_id, change_type, delta_points,
                                                                 balance_after, growth_delta, ref_type, ref_id,
                                                                 idempotency_key, remark, created_at)
                                                            VALUES (?, ?, 'ORDER_DEDUCT_REFUND', ?, ?, 0,
                                                                    'PAY_ORDER', ?, ?, ?, UTC_TIMESTAMP(3))
                                                            """, tenantId, memberId, pointsToRefund, newBalance,
                                                            payOrderNo, refundKey, remark))
                                                    .mapEmpty();
                                        });
                            });
                });
    }
}
