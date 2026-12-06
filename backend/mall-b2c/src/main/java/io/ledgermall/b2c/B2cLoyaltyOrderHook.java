package io.ledgermall.b2c;

import io.ledgermall.core.spi.OrderLifecycleHook;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlConnection;
import java.math.BigInteger;
import java.util.Objects;

import static io.ledgermall.b2c.B2cSql.*;

/**
 * B2C transactional order lifecycle hook awarding points &amp; growth value on completion
 * and performing non-blocking proportional clawback on post-settlement after-sale refunds.
 */
public final class B2cLoyaltyOrderHook implements OrderLifecycleHook {
    private static final BigInteger BPS_SCALE = BigInteger.valueOf(10_000L);
    private static final int DEFAULT_POINTS_RATE_BPS = 10_000;

    @Override
    public Future<Void> onOrderCompleted(SqlConnection conn, OrderCompletionEvent event) {
        Objects.requireNonNull(conn, "conn");
        Objects.requireNonNull(event, "event");
        if (event.paidAmountCents() <= 0L) {
            return Future.succeededFuture();
        }
        String idemKey = "ORDER_EARN:" + event.orderId();
        return first(conn, "SELECT id FROM mall_b2c_points_ledger WHERE idempotency_key = ?", idemKey)
                .compose(existing -> {
                    if (existing != null) {
                        return Future.succeededFuture();
                    }
                    return lockOrCreateAccount(conn, event.memberId()).compose(account ->
                            resolveTierPointsRate(conn, account.getString("tier_code")).compose(rateBps -> {
                                long basePoints = event.paidAmountCents() / 100L;
                                long earnedPoints = BigInteger.valueOf(basePoints)
                                        .multiply(BigInteger.valueOf(rateBps))
                                        .divide(BPS_SCALE)
                                        .longValueExact();
                                long growthDelta = event.paidAmountCents();
                                long newGrowth = Math.addExact(account.getLong("growth_value"), growthDelta);
                                long newPoints = Math.addExact(account.getLong("points_balance"), earnedPoints);
                                long newLifetimeEarned = Math.addExact(
                                        account.getLong("lifetime_points_earned"), earnedPoints);
                                String currentTierCode = account.getString("tier_code");
                                return resolveHighestTierCode(conn, newGrowth, currentTierCode).compose(nextTierCode ->
                                        query(conn, """
                                                UPDATE mall_b2c_member_account
                                                SET tier_code = ?,
                                                    growth_value = ?,
                                                    points_balance = ?,
                                                    lifetime_points_earned = ?,
                                                    version = version + 1,
                                                    updated_at = UTC_TIMESTAMP(3)
                                                WHERE member_id = ?
                                                """, nextTierCode, newGrowth, newPoints, newLifetimeEarned,
                                                event.memberId())
                                                .compose(ignored -> query(conn, """
                                                        INSERT INTO mall_b2c_points_ledger
                                                            (member_id, change_type, delta_points, balance_after,
                                                             growth_delta, ref_type, ref_id, idempotency_key,
                                                             remark, created_at)
                                                        VALUES (?, 'ORDER_EARN', ?, ?, ?, 'ORDER', ?, ?, ?, UTC_TIMESTAMP(3))
                                                        """,
                                                        event.memberId(), earnedPoints, newPoints, growthDelta,
                                                        Long.toString(event.orderId()), idemKey,
                                                        "Order completed " + event.orderNo()))
                                                .mapEmpty());
                            }));
                });
    }

    @Override
    public Future<Void> onAfterSaleRefunded(SqlConnection conn, AfterSaleRefundEvent event) {
        Objects.requireNonNull(conn, "conn");
        Objects.requireNonNull(event, "event");
        if (!event.orderSettled() || event.refundAmountCents() <= 0L) {
            return Future.succeededFuture();
        }
        String idemKey = "AFTERSALE_CLAWBACK:" + event.afterSaleId();
        return first(conn, "SELECT id FROM mall_b2c_points_ledger WHERE idempotency_key = ?", idemKey)
                .compose(existing -> {
                    if (existing != null) {
                        return Future.succeededFuture();
                    }
                    String earnKey = "ORDER_EARN:" + event.orderId();
                    return first(conn, """
                                    SELECT delta_points, growth_delta
                                    FROM mall_b2c_points_ledger
                                    WHERE idempotency_key = ?
                                    """, earnKey)
                            .compose(earnRow -> {
                                if (earnRow == null) {
                                    return Future.succeededFuture();
                                }
                                long earnedPoints = Math.max(0L, earnRow.getLong("delta_points"));
                                long earnedGrowth = Math.max(0L, earnRow.getLong("growth_delta"));
                                long orderPaid = event.orderPaidAmountCents() > 0L
                                        ? event.orderPaidAmountCents() : event.refundAmountCents();

                                long expectedClawback = Math.min(earnedPoints,
                                        BigInteger.valueOf(earnedPoints)
                                                .multiply(BigInteger.valueOf(event.refundAmountCents()))
                                                .divide(BigInteger.valueOf(orderPaid))
                                                .longValueExact());
                                long expectedGrowthClawback = Math.min(earnedGrowth,
                                        BigInteger.valueOf(earnedGrowth)
                                                .multiply(BigInteger.valueOf(event.refundAmountCents()))
                                                .divide(BigInteger.valueOf(orderPaid))
                                                .longValueExact());

                                return lockOrCreateAccount(conn, event.memberId()).compose(account -> {
                                    long currentPoints = account.getLong("points_balance");
                                    long currentGrowth = account.getLong("growth_value");
                                    long actualClawback = Math.min(expectedClawback, currentPoints);
                                    long actualGrowthClawback = Math.min(expectedGrowthClawback, currentGrowth);
                                    long newPoints = currentPoints - actualClawback;
                                    long newGrowth = currentGrowth - actualGrowthClawback;
                                    String currentTierCode = account.getString("tier_code");
                                    String remark = String.format(
                                            "AfterSale %s clawback expected=%d,actual=%d,growthExpected=%d,growthActual=%d",
                                            event.afterSaleNo(), expectedClawback, actualClawback,
                                            expectedGrowthClawback, actualGrowthClawback);
                                    return resolveHighestTierCode(conn, newGrowth, currentTierCode)
                                            .compose(nextTierCode -> query(conn, """
                                                    UPDATE mall_b2c_member_account
                                                    SET tier_code = ?,
                                                        growth_value = ?,
                                                        points_balance = ?,
                                                        version = version + 1,
                                                        updated_at = UTC_TIMESTAMP(3)
                                                    WHERE member_id = ?
                                                    """, nextTierCode, newGrowth, newPoints, event.memberId()))
                                            .compose(ignored -> query(conn, """
                                                    INSERT INTO mall_b2c_points_ledger
                                                        (member_id, change_type, delta_points, balance_after,
                                                         growth_delta, ref_type, ref_id, idempotency_key,
                                                         remark, created_at)
                                                    VALUES (?, 'AFTERSALE_CLAWBACK', ?, ?, ?, 'AFTER_SALE', ?, ?, ?, UTC_TIMESTAMP(3))
                                                    """,
                                                    event.memberId(), -actualClawback, newPoints,
                                                    -actualGrowthClawback, Long.toString(event.afterSaleId()),
                                                    idemKey, remark))
                                            .mapEmpty();
                                });
                            });
                });
    }

    static Future<Row> lockOrCreateAccount(SqlConnection conn, long memberId) {
        String selectSql = """
                SELECT member_id, tier_code, growth_value, points_balance,
                       lifetime_points_earned, lifetime_points_spent, version,
                       created_at, updated_at
                FROM mall_b2c_member_account
                WHERE member_id = ?
                FOR UPDATE
                """;
        return first(conn, selectSql, memberId).compose(existing -> {
            if (existing != null) {
                return Future.succeededFuture(existing);
            }
            return query(conn, "INSERT IGNORE INTO mall_b2c_member_account (member_id) VALUES (?)", memberId)
                    .compose(ignored -> first(conn, selectSql, memberId));
        });
    }

    static Future<Integer> resolveTierPointsRate(SqlConnection conn, String tierCode) {
        return first(conn, """
                        SELECT points_rate_bps
                        FROM mall_b2c_member_tier
                        WHERE tier_code = ?
                        """, tierCode)
                .map(row -> row == null ? DEFAULT_POINTS_RATE_BPS : row.getInteger("points_rate_bps"));
    }

    static Future<String> resolveHighestTierCode(SqlConnection conn, long growthValue, String fallbackTierCode) {
        return first(conn, """
                        SELECT tier_code
                        FROM mall_b2c_member_tier
                        WHERE status = 'ACTIVE' AND min_growth_value <= ?
                        ORDER BY min_growth_value DESC, sort_order DESC
                        LIMIT 1
                        """, growthValue)
                .map(row -> row == null ? fallbackTierCode : row.getString("tier_code"));
    }
}
