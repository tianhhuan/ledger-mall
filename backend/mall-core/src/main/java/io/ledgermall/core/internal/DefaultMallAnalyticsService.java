package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.model.AnalyticsModels;
import io.ledgermall.core.model.AnalyticsModels.CouponRankItem;
import io.ledgermall.core.model.AnalyticsModels.DailyPoint;
import io.ledgermall.core.model.AnalyticsModels.Funnel;
import io.ledgermall.core.model.AnalyticsModels.GroupBuyRankItem;
import io.ledgermall.core.model.AnalyticsModels.MemberRankItem;
import io.ledgermall.core.model.AnalyticsModels.RecordEventCommand;
import io.ledgermall.core.model.AnalyticsModels.RecordEventResult;
import io.ledgermall.core.model.AnalyticsModels.RecomputeResult;
import io.ledgermall.core.model.AnalyticsModels.Report;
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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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


    @Override
    public Future<RecordEventResult> recordAnalyticsEvent(MallScope scope, Long memberId,
                                                          RecordEventCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            String eventId = requireNonBlank(command.eventId(), "eventId", 128);
            require(command.eventType() != null, "eventType", "eventType is required");
            if (memberId != null) {
                require(memberId > 0L, "memberId", "memberId must be positive");
            }
            Long spuId = command.spuId();
            if (spuId != null) {
                require(spuId > 0L, "spuId", "spuId must be positive");
            }
            Long skuId = command.skuId();
            if (skuId != null) {
                require(skuId > 0L, "skuId", "skuId must be positive");
            }
            String rawVisitor = command.visitorId() == null ? null : command.visitorId().strip();
            if (rawVisitor != null) {
                require(!rawVisitor.isEmpty() && rawVisitor.length() <= 64,
                        "visitorId", "visitorId must contain 1 to 64 characters");
            }
            boolean authenticatedMember = memberId != null && memberId > 0L;
            require(authenticatedMember || (rawVisitor != null && !rawVisitor.isEmpty()),
                    "visitorId", "visitorId is required for anonymous analytics events");
            Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            Instant occurredAt = command.occurredAt() == null
                    ? now : command.occurredAt().truncatedTo(ChronoUnit.MILLIS);
            require(!occurredAt.isAfter(now.plus(5, ChronoUnit.MINUTES)),
                    "occurredAt", "occurredAt cannot be more than 5 minutes in the future");
            String tenantId = scope.tenantId();
            return resolveEventProduct(tenantId, spuId, skuId).compose(resolved -> {
                long resolvedSpuId = spuId != null ? spuId : resolved.spuId();
                long resolvedSkuId = skuId != null ? skuId : 0L;
                String visitorId = authenticatedMember
                        ? (rawVisitor == null || rawVisitor.isEmpty() ? "member:" + memberId : rawVisitor)
                        : rawVisitor;
                return query(pool, """
                        INSERT IGNORE INTO mall_analytics_event
                            (tenant_id, event_id, event_type, member_id, visitor_id, merchant_id,
                             spu_id, sku_id, occurred_at, received_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, tenantId, eventId, command.eventType().name(),
                        authenticatedMember ? memberId : 0L, visitorId, resolved.merchantId(),
                        resolvedSpuId, resolvedSkuId, utc(occurredAt), utc(now))
                        .compose(inserted -> first(pool, """
                                SELECT occurred_at, received_at
                                FROM mall_analytics_event
                                WHERE tenant_id = ? AND event_id = ?
                                """, tenantId, eventId)
                                .map(row -> {
                                    boolean duplicate = inserted.rowCount() == 0L;
                                    Instant storedOccurred = row == null ? occurredAt : instant(row, "occurred_at");
                                    Instant storedReceived = row == null ? now : instant(row, "received_at");
                                    return new RecordEventResult(
                                            eventId,
                                            command.eventType(),
                                            duplicate,
                                            Long.toUnsignedString(resolved.merchantId()),
                                            storedOccurred,
                                            storedReceived);
                                }));
            });
        });
    }

    @Override
    public Future<Report> getAnalyticsReport(MallScope scope, Instant from, Instant to, Long merchantId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            TimeWindow window = resolveWindow(from, to);
            return resolveEffectiveMerchantId(scope, merchantId).compose(effectiveMerchantId -> {
                String tenantId = scope.tenantId();
                LocalDateTime fromUtc = utc(window.from());
                LocalDateTime toUtc = utc(window.to());
                Instant computedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
                return recomputeDailyRange(tenantId, effectiveMerchantId, fromUtc, toUtc, computedAt)
                        .compose(ignored -> {
                            Future<List<DailyPoint>> dailyFut = loadDailyPoints(
                                    tenantId, effectiveMerchantId, fromUtc, toUtc);
                            Future<long[]> memberSummaryFut = queryMemberSummary(
                                    tenantId, effectiveMerchantId, fromUtc, toUtc);
                            Future<List<ProductSalesRankItem>> productRankingFut = queryProductRanking(
                                    tenantId, effectiveMerchantId, window.from(), window.to(), 10);
                            Future<List<MemberRankItem>> memberRankingFut = queryMemberRanking(
                                    tenantId, effectiveMerchantId, fromUtc, toUtc, 10);
                            Future<List<CouponRankItem>> couponRankingFut = queryCouponRanking(
                                    tenantId, effectiveMerchantId, fromUtc, toUtc, 10);
                            Future<List<GroupBuyRankItem>> groupRankingFut = queryGroupBuyRanking(
                                    tenantId, effectiveMerchantId, fromUtc, toUtc, 10);
                            Future<Funnel> funnelFut = queryFunnel(
                                    tenantId, effectiveMerchantId, fromUtc, toUtc);
                            return Future.all(dailyFut, memberSummaryFut, productRankingFut,
                                    memberRankingFut, couponRankingFut, groupRankingFut, funnelFut)
                                    .map(all -> {
                                        List<DailyPoint> daily = all.resultAt(0);
                                        long[] memberSummary = all.resultAt(1);
                                        List<ProductSalesRankItem> productRanking = all.resultAt(2);
                                        List<MemberRankItem> memberRanking = all.resultAt(3);
                                        List<CouponRankItem> couponRanking = all.resultAt(4);
                                        List<GroupBuyRankItem> groupRanking = all.resultAt(5);
                                        Funnel funnel = all.resultAt(6);
                                        long paidGmv = 0L;
                                        long paidOrders = 0L;
                                        long itemPayable = 0L;
                                        long refundTotal = 0L;
                                        long refundCount = 0L;
                                        long netTurnover = 0L;
                                        long couponIssued = 0L;
                                        long couponUsed = 0L;
                                        long groupCreated = 0L;
                                        long groupSucceeded = 0L;
                                        long groupFailed = 0L;
                                        for (DailyPoint p : daily) {
                                            paidGmv += p.paidGmvCents();
                                            paidOrders += p.paidOrderCount();
                                            itemPayable += p.itemPayableCents();
                                            refundTotal += p.refundTotalCents();
                                            refundCount += p.refundCount();
                                            netTurnover += p.netTurnoverCents();
                                            couponIssued += p.couponIssuedCount();
                                            couponUsed += p.couponUsedCount();
                                            groupCreated += p.groupCreatedCount();
                                            groupSucceeded += p.groupSucceededCount();
                                            groupFailed += p.groupFailedCount();
                                        }
                                        long paidMembers = memberSummary[0];
                                        long repeatMembers = memberSummary[1];
                                        return new Report(
                                                window.from(),
                                                window.to(),
                                                effectiveMerchantId,
                                                computedAt,
                                                paidGmv,
                                                paidOrders,
                                                itemPayable,
                                                refundTotal,
                                                refundCount,
                                                netTurnover,
                                                paidMembers,
                                                repeatMembers,
                                                rateBps(repeatMembers, paidMembers),
                                                couponIssued,
                                                couponUsed,
                                                rateBps(couponUsed, couponIssued),
                                                groupCreated,
                                                groupSucceeded,
                                                groupFailed,
                                                rateBps(groupSucceeded, groupSucceeded + groupFailed),
                                                daily,
                                                productRanking,
                                                memberRanking,
                                                couponRanking,
                                                groupRanking,
                                                funnel);
                                    });
                        });
            });
        });
    }

    @Override
    public Future<RecomputeResult> recomputeAnalyticsDaily(MallScope scope, Instant from, Instant to,
                                                           Long merchantId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            TimeWindow window = resolveWindow(from, to);
            return resolveEffectiveMerchantId(scope, merchantId).compose(effectiveMerchantId -> {
                LocalDateTime fromUtc = utc(window.from());
                LocalDateTime toUtc = utc(window.to());
                Instant computedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
                return recomputeDailyRange(scope.tenantId(), effectiveMerchantId, fromUtc, toUtc, computedAt)
                        .map(rows -> new RecomputeResult(
                                window.from(), window.to(), effectiveMerchantId, rows, computedAt));
            });
        });
    }

    private record EventProduct(long merchantId, long spuId) {}

    private Future<EventProduct> resolveEventProduct(String tenantId, Long spuId, Long skuId) {
        if (skuId != null) {
            return first(pool, """
                    SELECT merchant_id, spu_id
                    FROM mall_sku
                    WHERE tenant_id = ? AND id = ?
                    """, tenantId, skuId).map(row -> {
                if (row == null) {
                    throw new MallException(MallErrorCode.SKU_NOT_FOUND, "skuId", "SKU not found: " + skuId);
                }
                return new EventProduct(row.getLong("merchant_id"), row.getLong("spu_id"));
            });
        }
        if (spuId != null) {
            return first(pool, """
                    SELECT merchant_id, id
                    FROM mall_spu
                    WHERE tenant_id = ? AND id = ?
                    """, tenantId, spuId).map(row -> {
                if (row == null) {
                    throw new MallException(MallErrorCode.SPU_NOT_FOUND, "spuId", "SPU not found: " + spuId);
                }
                return new EventProduct(row.getLong("merchant_id"), row.getLong("id"));
            });
        }
        return Future.succeededFuture(new EventProduct(0L, 0L));
    }

    private Future<Integer> recomputeDailyRange(String tenantId, Long effectiveMerchantId,
                                                LocalDateTime fromUtc, LocalDateTime toUtc,
                                                Instant computedAt) {
        return computeDailyPoints(tenantId, effectiveMerchantId, fromUtc, toUtc).compose(points -> {
            String startDate = fromUtc.toLocalDate().toString();
            String endDate = toUtc.minusNanos(1L).toLocalDate().toString();
            long merchantKey = effectiveMerchantId == null ? 0L : effectiveMerchantId;
            LocalDateTime computedUtc = utc(computedAt);
            return pool.withTransaction(conn -> query(conn, """
                    DELETE FROM mall_analytics_daily
                    WHERE tenant_id = ? AND merchant_id = ? AND stat_date >= ? AND stat_date <= ?
                    """, tenantId, merchantKey, startDate, endDate)
                    .compose(deleted -> {
                        if (points.isEmpty()) {
                            return Future.succeededFuture(0);
                        }
                        List<Tuple> batch = new ArrayList<>(points.size());
                        for (DailyPoint p : points) {
                            batch.add(Tuple.of(
                                    tenantId,
                                    merchantKey,
                                    p.date(),
                                    p.paidGmvCents(),
                                    p.paidOrderCount(),
                                    p.itemPayableCents(),
                                    p.paidMemberCount(),
                                    p.repeatMemberCount(),
                                    p.refundTotalCents(),
                                    p.refundCount(),
                                    p.netTurnoverCents(),
                                    p.couponIssuedCount(),
                                    p.couponUsedCount(),
                                    p.groupCreatedCount(),
                                    p.groupSucceededCount(),
                                    p.groupFailedCount(),
                                    p.productViewVisitors(),
                                    p.addToCartVisitors(),
                                    p.checkoutVisitors(),
                                    p.paidVisitors(),
                                    computedUtc));
                        }
                        return conn.preparedQuery("""
                                INSERT INTO mall_analytics_daily
                                    (tenant_id, merchant_id, stat_date,
                                     paid_gmv_cents, paid_order_count, item_payable_cents,
                                     paid_member_count, repeat_member_count,
                                     refund_total_cents, refund_count, net_turnover_cents,
                                     coupon_issued_count, coupon_used_count,
                                     group_created_count, group_succeeded_count, group_failed_count,
                                     product_view_visitors, add_to_cart_visitors,
                                     checkout_visitors, paid_visitors, computed_at)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                ON DUPLICATE KEY UPDATE
                                    paid_gmv_cents = VALUES(paid_gmv_cents),
                                    paid_order_count = VALUES(paid_order_count),
                                    item_payable_cents = VALUES(item_payable_cents),
                                    paid_member_count = VALUES(paid_member_count),
                                    repeat_member_count = VALUES(repeat_member_count),
                                    refund_total_cents = VALUES(refund_total_cents),
                                    refund_count = VALUES(refund_count),
                                    net_turnover_cents = VALUES(net_turnover_cents),
                                    coupon_issued_count = VALUES(coupon_issued_count),
                                    coupon_used_count = VALUES(coupon_used_count),
                                    group_created_count = VALUES(group_created_count),
                                    group_succeeded_count = VALUES(group_succeeded_count),
                                    group_failed_count = VALUES(group_failed_count),
                                    product_view_visitors = VALUES(product_view_visitors),
                                    add_to_cart_visitors = VALUES(add_to_cart_visitors),
                                    checkout_visitors = VALUES(checkout_visitors),
                                    paid_visitors = VALUES(paid_visitors),
                                    computed_at = VALUES(computed_at)
                                """).executeBatch(batch).map(rs -> points.size());
                    }));
        });
    }

    private Future<List<DailyPoint>> computeDailyPoints(String tenantId, Long merchantId,
                                                        LocalDateTime fromUtc, LocalDateTime toUtc) {
        String hOrder = merchantId == null ? "" : " AND o.merchant_id = ? ";
        String hItem = merchantId == null ? "" : " AND oi.merchant_id = ? ";
        String hAfterSale = merchantId == null ? "" : " AND a.merchant_id = ? ";
        String hCoupon = merchantId == null ? "" : " AND uc.merchant_id = ? ";
        String hGroup = merchantId == null ? "" : " AND g.merchant_id = ? ";
        String hEvent = merchantId == null ? "" : " AND e.merchant_id = ? ";

        List<Object> orderArgs = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);
        List<Object> itemArgs = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);
        List<Object> afterSaleArgs = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);
        List<Object> couponIssueArgs = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);
        List<Object> couponUsedArgs = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);
        List<Object> groupCreatedArgs = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);
        List<Object> groupSucceededArgs = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);
        List<Object> groupFailedArgs = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);
        List<Object> eventArgs = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);

        Future<Map<String, long[]>> paidFut = queryDatePairMap("""
                SELECT DATE_FORMAT(o.paid_at, '%Y-%m-%d') AS d,
                       COUNT(*) AS a,
                       COALESCE(SUM(o.payable_amount_cents), 0) AS b
                FROM mall_order o
                WHERE o.tenant_id = ?
                  AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                  AND o.paid_at IS NOT NULL
                  AND o.paid_at >= ? AND o.paid_at < ?
                """ + hOrder + " GROUP BY d", orderArgs.toArray());
        Future<Map<String, Long>> paidMembersFut = queryDateLongMap("""
                SELECT DATE_FORMAT(o.paid_at, '%Y-%m-%d') AS d,
                       COUNT(DISTINCT o.member_id) AS c
                FROM mall_order o
                WHERE o.tenant_id = ?
                  AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                  AND o.paid_at IS NOT NULL
                  AND o.paid_at >= ? AND o.paid_at < ?
                """ + hOrder + " GROUP BY d", orderArgs.toArray());
        Future<Map<String, Long>> repeatFut = queryDateLongMap("""
                SELECT t.d AS d, COUNT(*) AS c
                FROM (
                    SELECT DATE_FORMAT(o.paid_at, '%Y-%m-%d') AS d, o.member_id
                    FROM mall_order o
                    WHERE o.tenant_id = ?
                      AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                      AND o.paid_at IS NOT NULL
                      AND o.paid_at >= ? AND o.paid_at < ?
                    """ + hOrder + """
                    GROUP BY d, o.member_id
                    HAVING COUNT(*) >= 2
                ) t
                GROUP BY t.d
                """, orderArgs.toArray());
        Future<Map<String, Long>> itemFut = queryDateLongMap("""
                SELECT DATE_FORMAT(o.paid_at, '%Y-%m-%d') AS d,
                       COALESCE(SUM(oi.payable_amount_cents), 0) AS c
                FROM mall_order_item oi
                JOIN mall_order o ON o.tenant_id = oi.tenant_id AND o.id = oi.order_id
                WHERE oi.tenant_id = ?
                  AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                  AND o.paid_at IS NOT NULL
                  AND o.paid_at >= ? AND o.paid_at < ?
                """ + hItem + " GROUP BY d", itemArgs.toArray());
        Future<Map<String, long[]>> refundFut = queryDatePairMap("""
                SELECT DATE_FORMAT(a.refunded_at, '%Y-%m-%d') AS d,
                       COUNT(*) AS a,
                       COALESCE(SUM(a.refund_buyer_cents), 0) AS b
                FROM mall_after_sale a
                WHERE a.tenant_id = ?
                  AND a.status = 'REFUNDED'
                  AND a.refunded_at IS NOT NULL
                  AND a.refunded_at >= ? AND a.refunded_at < ?
                """ + hAfterSale + " GROUP BY d", afterSaleArgs.toArray());
        Future<Map<String, Long>> couponIssueFut = queryDateLongMap("""
                SELECT DATE_FORMAT(uc.created_at, '%Y-%m-%d') AS d, COUNT(*) AS c
                FROM mall_user_coupon uc
                WHERE uc.tenant_id = ?
                  AND uc.created_at >= ? AND uc.created_at < ?
                """ + hCoupon + " GROUP BY d", couponIssueArgs.toArray());
        Future<Map<String, Long>> couponUsedFut = queryDateLongMap("""
                SELECT DATE_FORMAT(uc.used_at, '%Y-%m-%d') AS d, COUNT(*) AS c
                FROM mall_user_coupon uc
                WHERE uc.tenant_id = ?
                  AND uc.status = 'USED'
                  AND uc.used_at IS NOT NULL
                  AND uc.used_at >= ? AND uc.used_at < ?
                """ + hCoupon + " GROUP BY d", couponUsedArgs.toArray());
        Future<Map<String, Long>> groupCreatedFut = queryDateLongMap("""
                SELECT DATE_FORMAT(g.created_at, '%Y-%m-%d') AS d, COUNT(*) AS c
                FROM mall_group_buy_group g
                WHERE g.tenant_id = ?
                  AND g.created_at >= ? AND g.created_at < ?
                """ + hGroup + " GROUP BY d", groupCreatedArgs.toArray());
        Future<Map<String, Long>> groupSucceededFut = queryDateLongMap("""
                SELECT DATE_FORMAT(g.succeeded_at, '%Y-%m-%d') AS d, COUNT(*) AS c
                FROM mall_group_buy_group g
                WHERE g.tenant_id = ?
                  AND g.status = 'SUCCESS'
                  AND g.succeeded_at IS NOT NULL
                  AND g.succeeded_at >= ? AND g.succeeded_at < ?
                """ + hGroup + " GROUP BY d", groupSucceededArgs.toArray());
        Future<Map<String, Long>> groupFailedFut = queryDateLongMap("""
                SELECT DATE_FORMAT(g.failed_at, '%Y-%m-%d') AS d, COUNT(*) AS c
                FROM mall_group_buy_group g
                WHERE g.tenant_id = ?
                  AND g.status = 'FAILED'
                  AND g.failed_at IS NOT NULL
                  AND g.failed_at >= ? AND g.failed_at < ?
                """ + hGroup + " GROUP BY d", groupFailedArgs.toArray());
        Future<Map<String, Map<String, Long>>> funnelFut = queryDailyFunnel(
                hEvent, eventArgs.toArray());

        return Future.all(paidFut, paidMembersFut, repeatFut, itemFut, refundFut,
                couponIssueFut, couponUsedFut, groupCreatedFut, groupSucceededFut,
                groupFailedFut, funnelFut).map(all -> {
            Map<String, long[]> paid = all.resultAt(0);
            Map<String, Long> paidMembersByDay = all.resultAt(1);
            Map<String, Long> repeat = all.resultAt(2);
            Map<String, Long> item = all.resultAt(3);
            Map<String, long[]> refund = all.resultAt(4);
            Map<String, Long> couponIssue = all.resultAt(5);
            Map<String, Long> couponUsedMap = all.resultAt(6);
            Map<String, Long> groupCreated = all.resultAt(7);
            Map<String, Long> groupSucceeded = all.resultAt(8);
            Map<String, Long> groupFailed = all.resultAt(9);
            Map<String, Map<String, Long>> funnel = all.resultAt(10);

            LinkedHashSet<String> dates = new LinkedHashSet<>();
            dates.addAll(paid.keySet());
            dates.addAll(refund.keySet());
            dates.addAll(couponIssue.keySet());
            dates.addAll(couponUsedMap.keySet());
            dates.addAll(paidMembersByDay.keySet());
            dates.addAll(groupCreated.keySet());
            dates.addAll(groupSucceeded.keySet());
            dates.addAll(groupFailed.keySet());
            dates.addAll(funnel.keySet());
            List<String> sortedDates = new ArrayList<>(dates);
            sortedDates.sort(String::compareTo);
            List<DailyPoint> points = new ArrayList<>(sortedDates.size());
            for (String date : sortedDates) {
                long[] paidPair = paid.getOrDefault(date, new long[]{0L, 0L});
                long paidOrders = paidPair[0];
                long paidGmv = paidPair[1];
                long[] refundPair = refund.getOrDefault(date, new long[]{0L, 0L});
                long refundCount = refundPair[0];
                long refundTotal = refundPair[1];
                long itemPayable = item.getOrDefault(date, 0L);
                long paidMembers = paidMembersByDay.getOrDefault(date, 0L);
                long repeatMembers = repeat.getOrDefault(date, 0L);
                long couponIssued = couponIssue.getOrDefault(date, 0L);
                long couponUsed = couponUsedMap.getOrDefault(date, 0L);
                long gCreated = groupCreated.getOrDefault(date, 0L);
                long gSucceeded = groupSucceeded.getOrDefault(date, 0L);
                long gFailed = groupFailed.getOrDefault(date, 0L);
                Map<String, Long> f = funnel.getOrDefault(date, Map.of());
                long pv = f.getOrDefault("PRODUCT_VIEW", 0L);
                long atc = f.getOrDefault("ADD_TO_CART", 0L);
                long co = f.getOrDefault("CHECKOUT_START", 0L);
                long paidVisitors = f.getOrDefault("ORDER_PAID", 0L);
                if (paidGmv != 0L || paidOrders != 0L || itemPayable != 0L
                        || refundTotal != 0L || refundCount != 0L
                        || repeatMembers != 0L || couponIssued != 0L || couponUsed != 0L
                        || gCreated != 0L || gSucceeded != 0L || gFailed != 0L
                        || pv != 0L || atc != 0L || co != 0L || paidVisitors != 0L) {
                    points.add(new DailyPoint(date, paidGmv, paidOrders, itemPayable,
                            paidMembers, repeatMembers, refundTotal, refundCount,
                            paidGmv - refundTotal, couponIssued, couponUsed,
                            gCreated, gSucceeded, gFailed, pv, atc, co, paidVisitors));
                }
            }
            return points;
        });
    }

    private Future<Map<String, Long>> queryDateLongMap(String sql, Object[] args) {
        return query(pool, sql, args).map(rs -> {
            Map<String, Long> map = new TreeMap<>();
            for (Row row : rs) {
                String date = row.getString("d");
                if (date != null) {
                    map.put(date, row.getLong("c"));
                }
            }
            return map;
        });
    }

    private Future<Map<String, long[]>> queryDatePairMap(String sql, Object[] args) {
        return query(pool, sql, args).map(rs -> {
            Map<String, long[]> map = new TreeMap<>();
            for (Row row : rs) {
                String date = row.getString("d");
                if (date != null) {
                    map.put(date, new long[]{row.getLong("a"), row.getLong("b")});
                }
            }
            return map;
        });
    }

    private Future<Map<String, Map<String, Long>>> queryDailyFunnel(String merchantClause, Object[] args) {
        String sql = """
                SELECT DATE_FORMAT(e.occurred_at, '%Y-%m-%d') AS d, e.event_type,
                       COUNT(DISTINCT CASE WHEN e.member_id > 0
                           THEN CONCAT('M:', e.member_id) ELSE CONCAT('V:', e.visitor_id) END) AS visitors
                FROM mall_analytics_event e
                WHERE e.tenant_id = ?
                  AND e.occurred_at >= ? AND e.occurred_at < ?
                """ + merchantClause + " GROUP BY d, e.event_type";
        return query(pool, sql, args).map(rs -> {
            Map<String, Map<String, Long>> out = new TreeMap<>();
            for (Row row : rs) {
                String date = row.getString("d");
                if (date == null) {
                    continue;
                }
                Map<String, Long> byType = out.computeIfAbsent(date, k -> new HashMap<>());
                byType.put(row.getString("event_type"), row.getLong("visitors"));
            }
            return out;
        });
    }

    private Future<List<DailyPoint>> loadDailyPoints(String tenantId, Long merchantId,
                                                     LocalDateTime fromUtc, LocalDateTime toUtc) {
        long merchantKey = merchantId == null ? 0L : merchantId;
        String startDate = fromUtc.toLocalDate().toString();
        String endDate = toUtc.minusNanos(1L).toLocalDate().toString();
        return query(pool, """
                SELECT DATE_FORMAT(stat_date, '%Y-%m-%d') AS d,
                       paid_gmv_cents, paid_order_count, item_payable_cents,
                       paid_member_count, repeat_member_count, refund_total_cents, refund_count,
                       net_turnover_cents, coupon_issued_count, coupon_used_count,
                       group_created_count, group_succeeded_count, group_failed_count,
                       product_view_visitors, add_to_cart_visitors,
                       checkout_visitors, paid_visitors
                FROM mall_analytics_daily
                WHERE tenant_id = ? AND merchant_id = ? AND stat_date >= ? AND stat_date <= ?
                ORDER BY stat_date ASC
                """, tenantId, merchantKey, startDate, endDate)
                .map(rs -> rows(rs, row -> new DailyPoint(
                        row.getString("d"),
                        row.getLong("paid_gmv_cents"),
                        row.getLong("paid_order_count"),
                        row.getLong("item_payable_cents"),
                        row.getLong("paid_member_count"),
                        row.getLong("repeat_member_count"),
                        row.getLong("refund_total_cents"),
                        row.getLong("refund_count"),
                        row.getLong("net_turnover_cents"),
                        row.getLong("coupon_issued_count"),
                        row.getLong("coupon_used_count"),
                        row.getLong("group_created_count"),
                        row.getLong("group_succeeded_count"),
                        row.getLong("group_failed_count"),
                        row.getLong("product_view_visitors"),
                        row.getLong("add_to_cart_visitors"),
                        row.getLong("checkout_visitors"),
                        row.getLong("paid_visitors"))));
    }

    private Future<long[]> queryMemberSummary(String tenantId, Long merchantId,
                                              LocalDateTime fromUtc, LocalDateTime toUtc) {
        String filter = merchantId == null ? "" : " AND o.merchant_id = ? ";
        List<Object> args = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);
        Future<Long> paid = first(pool, """
                SELECT COUNT(DISTINCT o.member_id) AS v
                FROM mall_order o
                WHERE o.tenant_id = ?
                  AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                  AND o.paid_at IS NOT NULL
                  AND o.paid_at >= ? AND o.paid_at < ?
                """ + filter, args.toArray()).map(row -> row == null ? 0L : row.getLong("v"));
        Future<Long> repeat = first(pool, """
                SELECT COUNT(*) AS v
                FROM (
                    SELECT o.member_id
                    FROM mall_order o
                    WHERE o.tenant_id = ?
                      AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                      AND o.paid_at IS NOT NULL
                      AND o.paid_at >= ? AND o.paid_at < ?
                    """ + filter + """
                    GROUP BY o.member_id
                    HAVING COUNT(*) >= 2
                ) t
                """, args.toArray()).map(row -> row == null ? 0L : row.getLong("v"));
        return Future.all(paid, repeat).map(all -> new long[]{
                ((Number) all.resultAt(0)).longValue(),
                ((Number) all.resultAt(1)).longValue()});
    }

    private Future<List<ProductSalesRankItem>> queryProductRanking(String tenantId, Long merchantId,
                                                                   Instant from, Instant to, int limit) {
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        StringBuilder sql = new StringBuilder("""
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
        if (merchantId != null) {
            sql.append(" AND oi.merchant_id = ?");
            args.add(merchantId);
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
        args.add(utc(from));
        args.add(utc(to));
        args.add(limit);
        return query(pool, sql.toString(), args.toArray()).map(rs -> rows(rs, row -> {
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
        }));
    }

    private Future<List<MemberRankItem>> queryMemberRanking(String tenantId, Long merchantId,
                                                             LocalDateTime fromUtc, LocalDateTime toUtc,
                                                             int limit) {
        String filter = merchantId == null ? "" : " AND o.merchant_id = ? ";
        List<Object> args = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);
        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(limit);
        Future<Map<Long, Long>> refundsFut = query(pool, """
                SELECT a.member_id, COALESCE(SUM(a.refund_buyer_cents), 0) AS refunded
                FROM mall_after_sale a
                WHERE a.tenant_id = ?
                  AND a.status = 'REFUNDED'
                  AND a.refunded_at IS NOT NULL
                  AND a.refunded_at >= ? AND a.refunded_at < ?
                """ + (merchantId == null ? "" : " AND a.merchant_id = ? ") + " GROUP BY a.member_id",
                args.toArray()).map(rs -> {
            Map<Long, Long> map = new HashMap<>();
            for (Row row : rs) {
                map.put(row.getLong("member_id"), row.getLong("refunded"));
            }
            return map;
        });
        Future<List<MemberRankItem>> rankingFut = query(pool, """
                SELECT o.member_id,
                       COALESCE(MAX(m.nickname), CONCAT('会员#', o.member_id)) AS nickname,
                       COUNT(*) AS paid_order_count,
                       COALESCE(SUM(o.payable_amount_cents), 0) AS paid_gmv_cents
                FROM mall_order o
                LEFT JOIN mall_member m ON m.tenant_id = o.tenant_id AND m.id = o.member_id
                WHERE o.tenant_id = ?
                  AND o.status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                  AND o.paid_at IS NOT NULL
                  AND o.paid_at >= ? AND o.paid_at < ?
                """ + filter + """
                GROUP BY o.member_id
                ORDER BY paid_gmv_cents DESC, o.member_id ASC
                LIMIT ?
                """, queryArgs.toArray()).map(rs -> rows(rs, row -> new MemberRankItem(
                row.getLong("member_id"),
                row.getString("nickname"),
                row.getLong("paid_order_count"),
                row.getLong("paid_gmv_cents"),
                0L,
                row.getLong("paid_gmv_cents"),
                row.getLong("paid_order_count") >= 2L)));
        return Future.all(rankingFut, refundsFut).map(all -> {
            List<MemberRankItem> ranking = all.resultAt(0);
            Map<Long, Long> refunds = all.resultAt(1);
            List<MemberRankItem> out = new ArrayList<>(ranking.size());
            for (MemberRankItem item : ranking) {
                long refunded = refunds.getOrDefault(item.memberId(), 0L);
                out.add(new MemberRankItem(
                        item.memberId(),
                        item.nickname(),
                        item.paidOrderCount(),
                        item.paidGmvCents(),
                        refunded,
                        item.paidGmvCents() - refunded,
                        item.repeatPurchaser()));
            }
            return out;
        });
    }

    private Future<List<CouponRankItem>> queryCouponRanking(String tenantId, Long merchantId,
                                                            LocalDateTime fromUtc, LocalDateTime toUtc,
                                                            int limit) {
        String filter = merchantId == null ? "" : " AND uc.merchant_id = ? ";
        List<Object> args = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);
        args.add(limit);
        return query(pool, """
                SELECT uc.template_id,
                       COALESCE(MAX(ct.name), CONCAT('券模板#', uc.template_id)) AS template_name,
                       COUNT(*) AS issued_count,
                       COALESCE(SUM(CASE WHEN uc.status = 'USED' THEN 1 ELSE 0 END), 0) AS used_count
                FROM mall_user_coupon uc
                LEFT JOIN mall_coupon_template ct ON ct.tenant_id = uc.tenant_id AND ct.id = uc.template_id
                WHERE uc.tenant_id = ?
                  AND uc.created_at >= ? AND uc.created_at < ?
                """ + filter + """
                GROUP BY uc.template_id
                ORDER BY issued_count DESC, uc.template_id ASC
                LIMIT ?
                """, args.toArray()).map(rs -> rows(rs, row -> {
            long issued = row.getLong("issued_count");
            long used = row.getLong("used_count");
            return new CouponRankItem(
                    row.getLong("template_id"),
                    row.getString("template_name"),
                    issued,
                    used,
                    rateBps(used, issued));
        }));
    }

    private Future<List<GroupBuyRankItem>> queryGroupBuyRanking(String tenantId, Long merchantId,
                                                                LocalDateTime fromUtc, LocalDateTime toUtc,
                                                                int limit) {
        String filter = merchantId == null ? "" : " AND g.merchant_id = ? ";
        List<Object> args = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);
        args.add(limit);
        return query(pool, """
                SELECT g.activity_id,
                       COALESCE(MAX(a.title), CONCAT('拼团活动#', g.activity_id)) AS activity_title,
                       COUNT(*) AS created_groups,
                       COALESCE(SUM(CASE WHEN g.status = 'SUCCESS' THEN 1 ELSE 0 END), 0) AS succeeded_groups,
                       COALESCE(SUM(CASE WHEN g.status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failed_groups
                FROM mall_group_buy_group g
                LEFT JOIN mall_group_buy_activity a ON a.tenant_id = g.tenant_id AND a.id = g.activity_id
                WHERE g.tenant_id = ?
                  AND g.created_at >= ? AND g.created_at < ?
                """ + filter + """
                GROUP BY g.activity_id
                ORDER BY created_groups DESC, g.activity_id ASC
                LIMIT ?
                """, args.toArray()).map(rs -> rows(rs, row -> {
            long succeeded = row.getLong("succeeded_groups");
            long failed = row.getLong("failed_groups");
            return new GroupBuyRankItem(
                    row.getLong("activity_id"),
                    row.getString("activity_title"),
                    row.getLong("created_groups"),
                    succeeded,
                    failed,
                    rateBps(succeeded, succeeded + failed));
        }));
    }

    private Future<Funnel> queryFunnel(String tenantId, Long merchantId,
                                       LocalDateTime fromUtc, LocalDateTime toUtc) {
        String filter = merchantId == null ? "" : " AND e.merchant_id = ? ";
        List<Object> args = listWithMerchant(List.of(tenantId, fromUtc, toUtc), merchantId);
        return query(pool, """
                SELECT e.event_type,
                       COUNT(DISTINCT CASE WHEN e.member_id > 0
                           THEN CONCAT('M:', e.member_id) ELSE CONCAT('V:', e.visitor_id) END) AS visitors
                FROM mall_analytics_event e
                WHERE e.tenant_id = ?
                  AND e.occurred_at >= ? AND e.occurred_at < ?
                """ + filter + " GROUP BY e.event_type", args.toArray())
                .map(rs -> {
                    Map<String, Long> counts = new HashMap<>();
                    for (Row row : rs) {
                        counts.put(row.getString("event_type"), row.getLong("visitors"));
                    }
                    long views = counts.getOrDefault("PRODUCT_VIEW", 0L);
                    long carts = counts.getOrDefault("ADD_TO_CART", 0L);
                    long checkouts = counts.getOrDefault("CHECKOUT_START", 0L);
                    long paid = counts.getOrDefault("ORDER_PAID", 0L);
                    return new Funnel(
                            views, carts, checkouts, paid,
                            rateBps(carts, views),
                            rateBps(checkouts, carts),
                            rateBps(paid, checkouts),
                            rateBps(paid, views));
                });
    }

    private static List<Object> listWithMerchant(List<Object> base, Long merchantId) {
        List<Object> out = new ArrayList<>(base);
        if (merchantId != null) {
            out.add(merchantId);
        }
        return out;
    }

    private static long rateBps(long numerator, long denominator) {
        if (denominator <= 0L) {
            return 0L;
        }
        return numerator * 10_000L / denominator;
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
