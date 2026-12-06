package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.FinancialOverview;
import io.ledgermall.core.model.FinancialOverview.TrendPoint;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.ProductSalesRankItem;
import io.ledgermall.core.model.ProductSalesRankItem.RankResponse;
import io.ledgermall.core.service.MallAnalyticsService;
import io.ledgermall.core.service.MallCsvStream;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultMallAnalyticsService implements MallAnalyticsService {
    private static final long DEFAULT_WINDOW_DAYS = 30L;
    private static final long MAX_WINDOW_DAYS = 366L;

    private static final String ORDER_CSV_HEADER = MallCsvStream.row(
            "order_no", "pay_order_no", "merchant_id", "member_id", "order_status",
            "paid_at", "completed_at", "created_at",
            "order_payable_cents", "order_shipping_cents", "order_refunded_cents",
            "spu_id", "sku_id", "spu_title", "sku_name", "item_type",
            "quantity", "unit_price_cents", "line_subtotal_cents",
            "item_total_discount_cents", "item_platform_discount_cents", "item_merchant_discount_cents",
            "item_payable_cents", "item_payable_yuan", "shipped_qty", "refunded_qty", "item_refunded_cents",
            "receiver_name");

    private final Pool pool;
    private final SqlMerchantGuard merchantGuard;

    public DefaultMallAnalyticsService(Pool pool, MerchantScopePolicy scopePolicy) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.merchantGuard = new SqlMerchantGuard(Objects.requireNonNull(scopePolicy, "scopePolicy"));
    }

    @Override
    public Future<FinancialOverview> getFinancialOverview(MallScope scope, Instant from, Instant to, Long merchantId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            TimeWindow window = resolveWindow(from, to);
            return resolveEffectiveMerchantId(scope, merchantId).compose(effectiveMerchantId -> {
                String tenantId = scope.tenantId();
                LocalDateTime fromUtc = utc(window.from());
                LocalDateTime toUtc = utc(window.to());

                Future<Long> paidGmvFut = queryPaidGmvTotal(tenantId, effectiveMerchantId, fromUtc, toUtc);
                Future<Long> refundFut = queryRefundTotal(tenantId, effectiveMerchantId, fromUtc, toUtc);
                Future<Long> paidOrderCountFut = queryPaidOrderCount(tenantId, effectiveMerchantId, fromUtc, toUtc);
                Future<Long> itemPayableFut = queryItemPayableTotal(tenantId, effectiveMerchantId, fromUtc, toUtc);
                Future<Map<String, Long>> gmvTrendFut = queryPaidGmvTrend(tenantId, effectiveMerchantId, fromUtc, toUtc);
                Future<Map<String, Long>> refundTrendFut = queryRefundTrend(tenantId, effectiveMerchantId, fromUtc, toUtc);
                Future<Map<String, Long>> orderTrendFut = queryOrderCountTrend(tenantId, effectiveMerchantId, fromUtc, toUtc);

                return Future.all(paidGmvFut, refundFut, paidOrderCountFut, itemPayableFut,
                        gmvTrendFut, refundTrendFut, orderTrendFut).map(all -> {
                    long paidGmv = all.resultAt(0);
                    long refundTotal = all.resultAt(1);
                    long paidOrderCount = all.resultAt(2);
                    long itemPayable = all.resultAt(3);
                    Map<String, Long> gmvByDate = all.resultAt(4);
                    Map<String, Long> refundByDate = all.resultAt(5);
                    Map<String, Long> countByDate = all.resultAt(6);

                    var allDates = new TreeMap<String, TrendAccumulator>();
                    gmvByDate.forEach((d, v) -> allDates.computeIfAbsent(d, k -> new TrendAccumulator()).paidGmv = v);
                    refundByDate.forEach((d, v) -> allDates.computeIfAbsent(d, k -> new TrendAccumulator()).refundTotal = v);
                    countByDate.forEach((d, v) -> allDates.computeIfAbsent(d, k -> new TrendAccumulator()).orderCount = v);

                    var trend = new ArrayList<TrendPoint>(allDates.size());
                    allDates.forEach((date, acc) -> trend.add(new TrendPoint(
                            date,
                            acc.paidGmv,
                            acc.refundTotal,
                            acc.paidGmv - acc.refundTotal,
                            acc.orderCount)));

                    return new FinancialOverview(
                            window.from(),
                            window.to(),
                            effectiveMerchantId,
                            paidGmv,
                            refundTotal,
                            paidGmv - refundTotal,
                            paidOrderCount,
                            itemPayable,
                            trend);
                });
            });
        });
    }

    @Override
    public Future<RankResponse> listProductSalesRank(MallScope scope, Instant from, Instant to,
                                                     Long merchantId, int limit) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(limit >= 1 && limit <= 50, "limit", "limit must be between 1 and 50");
            TimeWindow window = resolveWindow(from, to);
            return resolveEffectiveMerchantId(scope, merchantId).compose(effectiveMerchantId -> {
                var args = new ArrayList<Object>();
                var sql = new StringBuilder("""
                        SELECT oi.spu_id,
                               MAX(oi.spu_title) AS spu_title,
                               COALESCE(SUM(oi.quantity), 0) AS sold_qty,
                               COALESCE(SUM(oi.refunded_qty), 0) AS refunded_qty,
                               COALESCE(SUM(oi.payable_amount_cents), 0) AS payable_amount_cents,
                               COALESCE(SUM(oi.refunded_amount_cents), 0) AS refunded_amount_cents
                        FROM mall_order_item oi
                        JOIN mall_order o ON o.tenant_id = oi.tenant_id AND o.id = oi.order_id
                        WHERE oi.tenant_id = ?
                        """);
                args.add(scope.tenantId());
                if (effectiveMerchantId != null) {
                    sql.append(" AND oi.merchant_id = ?");
                    args.add(effectiveMerchantId);
                }
                sql.append("""
                          AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                          AND o.paid_at IS NOT NULL
                          AND o.paid_at >= ?
                          AND o.paid_at < ?
                        GROUP BY oi.spu_id
                        ORDER BY payable_amount_cents DESC, oi.spu_id ASC
                        LIMIT ?
                        """);
                args.add(utc(window.from()));
                args.add(utc(window.to()));
                args.add(limit);

                return pool.preparedQuery(sql.toString()).execute(Tuple.from(args)).map(rs -> {
                    var items = rows(rs, row -> {
                        long payable = row.getLong("payable_amount_cents");
                        long refunded = row.getLong("refunded_amount_cents");
                        return new ProductSalesRankItem(
                                row.getLong("spu_id"),
                                row.getString("spu_title"),
                                row.getLong("sold_qty"),
                                row.getLong("refunded_qty"),
                                payable,
                                refunded,
                                payable - refunded);
                    });
                    return new RankResponse(window.from(), window.to(), effectiveMerchantId, items);
                });
            });
        });
    }

    @Override
    public Future<Void> exportOrderItemsCsv(MallScope scope, OrderStatus status, Long merchantId,
                                            Instant from, Instant to, boolean bom, HttpServerResponse response) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(response != null, "response", "response is required");
            if (from != null && to != null) {
                require(to.isAfter(from), "to", "to must be after from");
            }
            return resolveEffectiveMerchantId(scope, merchantId).compose(effectiveMerchantId -> {
                var args = new ArrayList<Object>();
                var sql = new StringBuilder("""
                        SELECT o.order_no, o.pay_order_no, o.merchant_id, o.member_id, o.status AS order_status,
                               o.paid_at, o.completed_at, o.created_at,
                               o.payable_amount_cents AS order_payable_cents,
                               o.shipping_amount_cents AS order_shipping_cents,
                               o.refunded_amount_cents AS order_refunded_cents,
                               o.receiver_name,
                               oi.spu_id, oi.sku_id, oi.spu_title, oi.sku_name, oi.item_type,
                               oi.quantity, oi.unit_price_cents, oi.line_subtotal_cents,
                               oi.total_discount_cents, oi.platform_discount_cents, oi.merchant_discount_cents,
                               oi.payable_amount_cents AS item_payable_cents,
                               oi.shipped_qty, oi.refunded_qty, oi.refunded_amount_cents AS item_refunded_cents
                        FROM mall_order_item oi
                        JOIN mall_order o ON o.tenant_id = oi.tenant_id AND o.id = oi.order_id
                        WHERE oi.tenant_id = ?
                        """);
                args.add(scope.tenantId());
                if (effectiveMerchantId != null) {
                    sql.append(" AND o.merchant_id = ?");
                    args.add(effectiveMerchantId);
                }
                if (status != null) {
                    sql.append(" AND o.status = ?");
                    args.add(status.name());
                }
                if (from != null) {
                    sql.append(" AND o.created_at >= ?");
                    args.add(utc(from));
                }
                if (to != null) {
                    sql.append(" AND o.created_at < ?");
                    args.add(utc(to));
                }
                sql.append(" ORDER BY o.id DESC, oi.id ASC");

                String scopeTag = effectiveMerchantId == null ? "all" : "m" + effectiveMerchantId;
                String filename = "mall-orders-" + scopeTag + "-" + MallCsvStream.todaySuffix() + ".csv";
                return MallCsvStream.stream(pool, sql.toString(), Tuple.from(args), filename, ORDER_CSV_HEADER, bom,
                        response, DefaultMallAnalyticsService::formatOrderCsvRow);
            });
        });
    }

    private static String formatOrderCsvRow(Row row) {
        long itemPayable = row.getLong("item_payable_cents");
        return MallCsvStream.row(
                MallCsvStream.text(row.getString("order_no")),
                MallCsvStream.text(row.getString("pay_order_no")),
                Long.toUnsignedString(row.getLong("merchant_id")),
                Long.toUnsignedString(row.getLong("member_id")),
                MallCsvStream.text(row.getString("order_status")),
                MallCsvStream.utcCell(row, "paid_at"),
                MallCsvStream.utcCell(row, "completed_at"),
                MallCsvStream.utcCell(row, "created_at"),
                MallCsvStream.cents(row.getLong("order_payable_cents")),
                MallCsvStream.cents(row.getLong("order_shipping_cents")),
                MallCsvStream.cents(row.getLong("order_refunded_cents")),
                Long.toUnsignedString(row.getLong("spu_id")),
                Long.toUnsignedString(row.getLong("sku_id")),
                MallCsvStream.text(row.getString("spu_title")),
                MallCsvStream.text(row.getString("sku_name")),
                MallCsvStream.text(row.getString("item_type")),
                Integer.toString(row.getInteger("quantity")),
                MallCsvStream.cents(row.getLong("unit_price_cents")),
                MallCsvStream.cents(row.getLong("line_subtotal_cents")),
                MallCsvStream.cents(row.getLong("total_discount_cents")),
                MallCsvStream.cents(row.getLong("platform_discount_cents")),
                MallCsvStream.cents(row.getLong("merchant_discount_cents")),
                MallCsvStream.cents(itemPayable),
                MallCsvStream.yuan(itemPayable),
                Integer.toString(row.getInteger("shipped_qty")),
                Integer.toString(row.getInteger("refunded_qty")),
                MallCsvStream.cents(row.getLong("item_refunded_cents")),
                MallCsvStream.text(row.getString("receiver_name")));
    }

    private Future<Long> resolveEffectiveMerchantId(MallScope scope, Long requestedMerchantId) {
        if (requestedMerchantId != null) {
            require(requestedMerchantId > 0L, "merchantId", "merchantId must be positive");
        }
        return merchantGuard.requireReadScope(scope).map(resolved -> {
            if (resolved.platformGlobalRead()) {
                return requestedMerchantId;
            }
            Long scopedId = resolved.scopedMerchantId();
            if (requestedMerchantId != null && !Objects.equals(scopedId, requestedMerchantId)) {
                throw new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED,
                        "Cannot query analytics for another merchant: " + requestedMerchantId);
            }
            return scopedId;
        });
    }

    private Future<Long> queryPaidGmvTotal(String tenantId, Long merchantId,
                                           LocalDateTime fromUtc, LocalDateTime toUtc) {
        if (merchantId == null) {
            return first(pool, """
                    SELECT COALESCE(SUM(p.pay_amount_cents), 0) AS total_cents
                    FROM mall_pay_order p
                    WHERE p.tenant_id = ?
                      AND p.status = 'PAID'
                      AND p.paid_at IS NOT NULL
                      AND p.paid_at >= ?
                      AND p.paid_at < ?
                    """, tenantId, fromUtc, toUtc)
                    .map(row -> row == null ? 0L : row.getLong("total_cents"));
        }
        return first(pool, """
                SELECT COALESCE(SUM(o.payable_amount_cents), 0) AS total_cents
                FROM mall_order o
                JOIN mall_pay_order p ON p.tenant_id = o.tenant_id AND p.id = o.pay_order_id
                WHERE o.tenant_id = ?
                  AND o.merchant_id = ?
                  AND p.status = 'PAID'
                  AND p.paid_at IS NOT NULL
                  AND p.paid_at >= ?
                  AND p.paid_at < ?
                """, tenantId, merchantId, fromUtc, toUtc)
                .map(row -> row == null ? 0L : row.getLong("total_cents"));
    }

    private Future<Long> queryRefundTotal(String tenantId, Long merchantId,
                                          LocalDateTime fromUtc, LocalDateTime toUtc) {
        if (merchantId == null) {
            return first(pool, """
                    SELECT COALESCE(SUM(a.refund_buyer_cents), 0) AS total_cents
                    FROM mall_after_sale a
                    WHERE a.tenant_id = ?
                      AND a.status = 'REFUNDED'
                      AND a.refunded_at IS NOT NULL
                      AND a.refunded_at >= ?
                      AND a.refunded_at < ?
                    """, tenantId, fromUtc, toUtc)
                    .map(row -> row == null ? 0L : row.getLong("total_cents"));
        }
        return first(pool, """
                SELECT COALESCE(SUM(a.refund_buyer_cents), 0) AS total_cents
                FROM mall_after_sale a
                WHERE a.tenant_id = ?
                  AND a.merchant_id = ?
                  AND a.status = 'REFUNDED'
                  AND a.refunded_at IS NOT NULL
                  AND a.refunded_at >= ?
                  AND a.refunded_at < ?
                """, tenantId, merchantId, fromUtc, toUtc)
                .map(row -> row == null ? 0L : row.getLong("total_cents"));
    }

    private Future<Long> queryPaidOrderCount(String tenantId, Long merchantId,
                                             LocalDateTime fromUtc, LocalDateTime toUtc) {
        if (merchantId == null) {
            return first(pool, """
                    SELECT COUNT(*) AS cnt
                    FROM mall_order o
                    WHERE o.tenant_id = ?
                      AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                      AND o.paid_at IS NOT NULL
                      AND o.paid_at >= ?
                      AND o.paid_at < ?
                    """, tenantId, fromUtc, toUtc)
                    .map(row -> row == null ? 0L : row.getLong("cnt"));
        }
        return first(pool, """
                SELECT COUNT(*) AS cnt
                FROM mall_order o
                WHERE o.tenant_id = ?
                  AND o.merchant_id = ?
                  AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                  AND o.paid_at IS NOT NULL
                  AND o.paid_at >= ?
                  AND o.paid_at < ?
                """, tenantId, merchantId, fromUtc, toUtc)
                .map(row -> row == null ? 0L : row.getLong("cnt"));
    }

    private Future<Long> queryItemPayableTotal(String tenantId, Long merchantId,
                                               LocalDateTime fromUtc, LocalDateTime toUtc) {
        if (merchantId == null) {
            return first(pool, """
                    SELECT COALESCE(SUM(oi.payable_amount_cents), 0) AS total_cents
                    FROM mall_order_item oi
                    JOIN mall_order o ON o.tenant_id = oi.tenant_id AND o.id = oi.order_id
                    WHERE oi.tenant_id = ?
                      AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                      AND o.paid_at IS NOT NULL
                      AND o.paid_at >= ?
                      AND o.paid_at < ?
                    """, tenantId, fromUtc, toUtc)
                    .map(row -> row == null ? 0L : row.getLong("total_cents"));
        }
        return first(pool, """
                SELECT COALESCE(SUM(oi.payable_amount_cents), 0) AS total_cents
                FROM mall_order_item oi
                JOIN mall_order o ON o.tenant_id = oi.tenant_id AND o.id = oi.order_id
                WHERE oi.tenant_id = ?
                  AND oi.merchant_id = ?
                  AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                  AND o.paid_at IS NOT NULL
                  AND o.paid_at >= ?
                  AND o.paid_at < ?
                """, tenantId, merchantId, fromUtc, toUtc)
                .map(row -> row == null ? 0L : row.getLong("total_cents"));
    }

    private Future<Map<String, Long>> queryPaidGmvTrend(String tenantId, Long merchantId,
                                                        LocalDateTime fromUtc, LocalDateTime toUtc) {
        String sql;
        Tuple args;
        if (merchantId == null) {
            sql = """
                    SELECT DATE_FORMAT(p.paid_at, '%Y-%m-%d') AS stat_date,
                           COALESCE(SUM(p.pay_amount_cents), 0) AS val
                    FROM mall_pay_order p
                    WHERE p.tenant_id = ?
                      AND p.status = 'PAID'
                      AND p.paid_at IS NOT NULL
                      AND p.paid_at >= ?
                      AND p.paid_at < ?
                    GROUP BY stat_date
                    ORDER BY stat_date ASC
                    """;
            args = Tuple.of(tenantId, fromUtc, toUtc);
        } else {
            sql = """
                    SELECT DATE_FORMAT(p.paid_at, '%Y-%m-%d') AS stat_date,
                           COALESCE(SUM(o.payable_amount_cents), 0) AS val
                    FROM mall_order o
                    JOIN mall_pay_order p ON p.tenant_id = o.tenant_id AND p.id = o.pay_order_id
                    WHERE o.tenant_id = ?
                      AND o.merchant_id = ?
                      AND p.status = 'PAID'
                      AND p.paid_at IS NOT NULL
                      AND p.paid_at >= ?
                      AND p.paid_at < ?
                    GROUP BY stat_date
                    ORDER BY stat_date ASC
                    """;
            args = Tuple.of(tenantId, merchantId, fromUtc, toUtc);
        }
        return pool.preparedQuery(sql).execute(args).map(DefaultMallAnalyticsService::toDateMap);
    }

    private Future<Map<String, Long>> queryRefundTrend(String tenantId, Long merchantId,
                                                       LocalDateTime fromUtc, LocalDateTime toUtc) {
        String sql = merchantId == null
                ? """
                    SELECT DATE_FORMAT(a.refunded_at, '%Y-%m-%d') AS stat_date,
                           COALESCE(SUM(a.refund_buyer_cents), 0) AS val
                    FROM mall_after_sale a
                    WHERE a.tenant_id = ?
                      AND a.status = 'REFUNDED'
                      AND a.refunded_at IS NOT NULL
                      AND a.refunded_at >= ?
                      AND a.refunded_at < ?
                    GROUP BY stat_date
                    ORDER BY stat_date ASC
                    """
                : """
                    SELECT DATE_FORMAT(a.refunded_at, '%Y-%m-%d') AS stat_date,
                           COALESCE(SUM(a.refund_buyer_cents), 0) AS val
                    FROM mall_after_sale a
                    WHERE a.tenant_id = ?
                      AND a.merchant_id = ?
                      AND a.status = 'REFUNDED'
                      AND a.refunded_at IS NOT NULL
                      AND a.refunded_at >= ?
                      AND a.refunded_at < ?
                    GROUP BY stat_date
                    ORDER BY stat_date ASC
                    """;
        Tuple args = merchantId == null
                ? Tuple.of(tenantId, fromUtc, toUtc)
                : Tuple.of(tenantId, merchantId, fromUtc, toUtc);
        return pool.preparedQuery(sql).execute(args).map(DefaultMallAnalyticsService::toDateMap);
    }

    private Future<Map<String, Long>> queryOrderCountTrend(String tenantId, Long merchantId,
                                                           LocalDateTime fromUtc, LocalDateTime toUtc) {
        String sql = merchantId == null
                ? """
                    SELECT DATE_FORMAT(o.paid_at, '%Y-%m-%d') AS stat_date,
                           COUNT(*) AS val
                    FROM mall_order o
                    WHERE o.tenant_id = ?
                      AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                      AND o.paid_at IS NOT NULL
                      AND o.paid_at >= ?
                      AND o.paid_at < ?
                    GROUP BY stat_date
                    ORDER BY stat_date ASC
                    """
                : """
                    SELECT DATE_FORMAT(o.paid_at, '%Y-%m-%d') AS stat_date,
                           COUNT(*) AS val
                    FROM mall_order o
                    WHERE o.tenant_id = ?
                      AND o.merchant_id = ?
                      AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                      AND o.paid_at IS NOT NULL
                      AND o.paid_at >= ?
                      AND o.paid_at < ?
                    GROUP BY stat_date
                    ORDER BY stat_date ASC
                    """;
        Tuple args = merchantId == null
                ? Tuple.of(tenantId, fromUtc, toUtc)
                : Tuple.of(tenantId, merchantId, fromUtc, toUtc);
        return pool.preparedQuery(sql).execute(args).map(DefaultMallAnalyticsService::toDateMap);
    }

    private static Map<String, Long> toDateMap(io.vertx.sqlclient.RowSet<Row> rs) {
        var map = new TreeMap<String, Long>();
        for (Row row : rs) {
            String date = row.getString("stat_date");
            if (date != null) {
                map.put(date, row.getLong("val"));
            }
        }
        return map;
    }

    private static TimeWindow resolveWindow(Instant from, Instant to) {
        Instant effectiveTo = (to == null ? Instant.now() : to).truncatedTo(ChronoUnit.MILLIS);
        Instant effectiveFrom = (from == null ? effectiveTo.minus(DEFAULT_WINDOW_DAYS, ChronoUnit.DAYS) : from)
                .truncatedTo(ChronoUnit.MILLIS);
        require(effectiveTo.isAfter(effectiveFrom), "to", "to must be after from");
        require(ChronoUnit.DAYS.between(effectiveFrom, effectiveTo) <= MAX_WINDOW_DAYS,
                "from", "Analytics window cannot exceed " + MAX_WINDOW_DAYS + " days");
        return new TimeWindow(effectiveFrom, effectiveTo);
    }

    private record TimeWindow(Instant from, Instant to) {}

    private static final class TrendAccumulator {
        long paidGmv;
        long refundTotal;
        long orderCount;
    }
}
