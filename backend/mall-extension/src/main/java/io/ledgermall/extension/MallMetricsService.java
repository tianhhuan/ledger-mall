package io.ledgermall.extension;

import io.ledgermall.core.spi.MallMetricsPort;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Non-blocking Prometheus metrics registry, {@code /metrics} HTTP endpoint, and Admin health summary provider.
 */
public final class MallMetricsService implements MallMetricsPort {
    private static final Logger LOG = LoggerFactory.getLogger(MallMetricsService.class);
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);
    private static final double[] BUCKETS_SECONDS = {
            0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0
    };

    public record MetricsConfig(
            boolean enabled,
            String bearerToken,
            String basicAuth,
            boolean allowInternal
    ) {
        public static MetricsConfig defaults() {
            return new MetricsConfig(true, null, null, true);
        }

        public boolean hasAuthConfigured() {
            return (bearerToken != null && !bearerToken.isBlank())
                    || (basicAuth != null && !basicAuth.isBlank());
        }
    }

    public record DbHealthGauges(
            long outboxPendingCount,
            long outboxRetryingCount,
            long outboxDeadCount,
            long reconcileLastDiscrepancyCount,
            long paymentCompensatePendingCount
    ) {
        public static final DbHealthGauges ZERO = new DbHealthGauges(0L, 0L, 0L, 0L, 0L);
    }

    private record RequestKey(String operationId, int statusCode) {}

    private static final class Histogram {
        private final LongAdder[] buckets = new LongAdder[BUCKETS_SECONDS.length + 1];
        private final LongAdder count = new LongAdder();
        private final LongAdder sumNanos = new LongAdder();

        Histogram() {
            for (int i = 0; i < buckets.length; i++) {
                buckets[i] = new LongAdder();
            }
        }

        void record(long nanos) {
            long clampedNanos = Math.max(0L, nanos);
            double seconds = clampedNanos / 1_000_000_000.0;
            for (int i = 0; i < BUCKETS_SECONDS.length; i++) {
                if (seconds <= BUCKETS_SECONDS[i]) {
                    buckets[i].increment();
                }
            }
            buckets[BUCKETS_SECONDS.length].increment();
            count.increment();
            sumNanos.add(clampedNanos);
        }

        double estimateQuantileMs(double quantile) {
            long total = count.sum();
            if (total <= 0L) {
                return 0.0;
            }
            double target = total * quantile;
            long prevCumulative = 0L;
            double prevBound = 0.0;
            for (int i = 0; i < BUCKETS_SECONDS.length; i++) {
                long cumulative = buckets[i].sum();
                double bound = BUCKETS_SECONDS[i];
                if (cumulative >= target) {
                    long bucketCount = cumulative - prevCumulative;
                    if (bucketCount <= 0L) {
                        return bound * 1000.0;
                    }
                    double fraction = (target - prevCumulative) / (double) bucketCount;
                    return (prevBound + (bound - prevBound) * fraction) * 1000.0;
                }
                prevCumulative = cumulative;
                prevBound = bound;
            }
            return BUCKETS_SECONDS[BUCKETS_SECONDS.length - 1] * 1000.0;
        }
    }

    private final Pool pool;
    private final MetricsConfig config;
    private final ConcurrentHashMap<RequestKey, LongAdder> httpRequests = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Histogram> operationLatencies = new ConcurrentHashMap<>();
    private final Histogram globalLatency = new Histogram();

    private final LongAdder ordersCreatedTotal = new LongAdder();
    private final LongAdder paymentSuccessTotal = new LongAdder();
    private final LongAdder paymentFailedTotal = new LongAdder();
    private final LongAdder seckillHitTotal = new LongAdder();
    private final LongAdder seckillRateLimitedTotal = new LongAdder();
    private final LongAdder afterSalesCreatedTotal = new LongAdder();
    private final LongAdder afterSalesArbitrationAdvanceTotal = new LongAdder();

    public MallMetricsService(Pool pool, MetricsConfig config) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.config = config == null ? MetricsConfig.defaults() : config;
    }

    public void recordHttpRequest(String operationId, int statusCode, long durationNanos) {
        String op = (operationId == null || operationId.isBlank()) ? "unknown" : operationId;
        int normalizedStatus = statusCode > 0 ? statusCode : 500;
        httpRequests.computeIfAbsent(new RequestKey(op, normalizedStatus), ignored -> new LongAdder()).increment();
        operationLatencies.computeIfAbsent(op, ignored -> new Histogram()).record(durationNanos);
        globalLatency.record(durationNanos);
    }

    @Override
    public void recordOrderCreated() {
        ordersCreatedTotal.increment();
    }

    @Override
    public void recordPaymentResult(boolean success) {
        if (success) {
            paymentSuccessTotal.increment();
        } else {
            paymentFailedTotal.increment();
        }
    }

    @Override
    public void recordSeckillHit() {
        seckillHitTotal.increment();
    }

    @Override
    public void recordSeckillRateLimited() {
        seckillRateLimitedTotal.increment();
    }

    @Override
    public void recordAfterSaleCreated() {
        afterSalesCreatedTotal.increment();
    }

    @Override
    public void recordAfterSaleArbitrationAdvance() {
        afterSalesArbitrationAdvanceTotal.increment();
    }

    public void serve(RoutingContext ctx) {
        ctx.response().putHeader("Cache-Control", "no-store");
        if (!config.enabled()) {
            ctx.response().setStatusCode(404).end();
            return;
        }
        int authStatus = checkAuthorization(ctx);
        if (authStatus == 401) {
            String challenge = (config.bearerToken() != null && !config.bearerToken().isBlank())
                    ? "Bearer"
                    : "Basic realm=\"mall-metrics\"";
            ctx.response().setStatusCode(401).putHeader("WWW-Authenticate", challenge).end();
            return;
        }
        if (authStatus == 403) {
            ctx.response().setStatusCode(403).end("Forbidden: metrics endpoint restricted to internal network");
            return;
        }
        queryDbGauges()
                .recover(err -> {
                    LOG.warn("Failed to query DB gauges for /metrics: {}", err.getMessage());
                    return Future.succeededFuture(DbHealthGauges.ZERO);
                })
                .onSuccess(gauges -> ctx.response()
                        .putHeader("Content-Type", "text/plain; version=0.0.4; charset=utf-8")
                        .end(renderPrometheus(gauges)));
    }

    public Future<JsonObject> healthSummaryJson() {
        return queryDbGauges().map(gauges -> new JsonObject()
                .put("httpRequestsTotal", globalLatency.count.sum())
                .put("httpLatencyP95Ms", roundTwoDecimals(globalLatency.estimateQuantileMs(0.95)))
                .put("httpLatencyP99Ms", roundTwoDecimals(globalLatency.estimateQuantileMs(0.99)))
                .put("ordersCreatedTotal", ordersCreatedTotal.sum())
                .put("paymentSuccessTotal", paymentSuccessTotal.sum())
                .put("paymentFailedTotal", paymentFailedTotal.sum())
                .put("seckillHitTotal", seckillHitTotal.sum())
                .put("seckillRateLimitedTotal", seckillRateLimitedTotal.sum())
                .put("afterSalesCreatedTotal", afterSalesCreatedTotal.sum())
                .put("afterSalesArbitrationAdvanceTotal", afterSalesArbitrationAdvanceTotal.sum())
                .put("outboxPendingCount", gauges.outboxPendingCount())
                .put("outboxRetryingCount", gauges.outboxRetryingCount())
                .put("outboxDeadCount", gauges.outboxDeadCount())
                .put("reconcileLastDiscrepancyCount", gauges.reconcileLastDiscrepancyCount())
                .put("paymentCompensatePendingCount", gauges.paymentCompensatePendingCount())
                .put("capturedAt", UTC_MILLIS.format(Instant.now())));
    }

    public Future<DbHealthGauges> queryDbGauges() {
        Future<long[]> outboxFuture = pool.query("""
                SELECT
                  COALESCE(SUM(CASE WHEN status = 'PENDING' THEN 1 ELSE 0 END), 0) AS pending_count,
                  COALESCE(SUM(CASE WHEN status = 'PENDING' AND (retry_count > 0 OR last_error IS NOT NULL) THEN 1 ELSE 0 END), 0) AS retrying_count,
                  COALESCE(SUM(CASE WHEN status = 'DEAD' THEN 1 ELSE 0 END), 0) AS dead_count
                FROM sys_outbox_event
                """).execute().map(rows -> {
            if (rows.size() == 0) {
                return new long[]{0L, 0L, 0L};
            }
            Row row = rows.iterator().next();
            return new long[]{
                    row.getLong("pending_count"),
                    row.getLong("retrying_count"),
                    row.getLong("dead_count")
            };
        });

        Future<Long> reconcileFuture = pool.query("""
                SELECT COALESCE(
                  (SELECT discrepancy_count FROM mall_ops_reconcile_log ORDER BY created_at DESC, id DESC LIMIT 1),
                  0
                ) AS last_discrepancy_count
                """).execute().map(rows -> rows.size() == 0 ? 0L : rows.iterator().next().getLong("last_discrepancy_count"));

        Future<Long> compensateFuture = pool.query("""
                SELECT
                  (SELECT COUNT(*) FROM mall_pay_order WHERE status = 'UNPAID' AND expires_at < UTC_TIMESTAMP(3))
                  + (SELECT COUNT(*) FROM mall_after_sale WHERE status = 'REFUNDING') AS compensate_pending_count
                """).execute().map(rows -> rows.size() == 0 ? 0L : rows.iterator().next().getLong("compensate_pending_count"));

        return Future.all(outboxFuture, reconcileFuture, compensateFuture)
                .map(all -> {
                    long[] outbox = all.resultAt(0);
                    long reconcile = all.resultAt(1);
                    long compensate = all.resultAt(2);
                    return new DbHealthGauges(outbox[0], outbox[1], outbox[2], reconcile, compensate);
                });
    }

    String renderPrometheus(DbHealthGauges gauges) {
        DbHealthGauges g = gauges == null ? DbHealthGauges.ZERO : gauges;
        var out = new StringBuilder(8192);

        // 1. HTTP requests counter
        appendHeader(out, "mall_http_requests_total", "Total HTTP requests handled by mall-extension.", "counter");
        httpRequests.entrySet().stream()
                .sorted(Comparator.comparing((Map.Entry<RequestKey, LongAdder> e) -> e.getKey().operationId())
                        .thenComparingInt(e -> e.getKey().statusCode()))
                .forEach(entry -> out.append("mall_http_requests_total{operation_id=\"")
                        .append(escapeLabel(entry.getKey().operationId()))
                        .append("\",status=\"")
                        .append(entry.getKey().statusCode())
                        .append("\"} ")
                        .append(entry.getValue().sum())
                        .append('\n'));

        // 2. HTTP request duration histogram + P95/P99 gauges
        appendHeader(out, "mall_http_request_duration_seconds",
                "HTTP request latency in seconds by operationId.", "histogram");
        operationLatencies.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    String op = escapeLabel(entry.getKey());
                    Histogram h = entry.getValue();
                    for (int i = 0; i < BUCKETS_SECONDS.length; i++) {
                        out.append("mall_http_request_duration_seconds_bucket{operation_id=\"")
                                .append(op)
                                .append("\",le=\"")
                                .append(BUCKETS_SECONDS[i])
                                .append("\"} ")
                                .append(h.buckets[i].sum())
                                .append('\n');
                    }
                    out.append("mall_http_request_duration_seconds_bucket{operation_id=\"")
                            .append(op)
                            .append("\",le=\"+Inf\"} ")
                            .append(h.buckets[BUCKETS_SECONDS.length].sum())
                            .append('\n');
                    out.append("mall_http_request_duration_seconds_sum{operation_id=\"")
                            .append(op)
                            .append("\"} ")
                            .append(h.sumNanos.sum() / 1_000_000_000.0)
                            .append('\n');
                    out.append("mall_http_request_duration_seconds_count{operation_id=\"")
                            .append(op)
                            .append("\"} ")
                            .append(h.count.sum())
                            .append('\n');
                });

        appendHeader(out, "mall_http_request_duration_p95_seconds",
                "Estimated HTTP request P95 latency in seconds by operationId.", "gauge");
        operationLatencies.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> out.append("mall_http_request_duration_p95_seconds{operation_id=\"")
                        .append(escapeLabel(entry.getKey()))
                        .append("\"} ")
                        .append(entry.getValue().estimateQuantileMs(0.95) / 1000.0)
                        .append('\n'));

        appendHeader(out, "mall_http_request_duration_p99_seconds",
                "Estimated HTTP request P99 latency in seconds by operationId.", "gauge");
        operationLatencies.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> out.append("mall_http_request_duration_p99_seconds{operation_id=\"")
                        .append(escapeLabel(entry.getKey()))
                        .append("\"} ")
                        .append(entry.getValue().estimateQuantileMs(0.99) / 1000.0)
                        .append('\n'));

        // 3. Core trade counters
        appendHeader(out, "mall_orders_created_total", "Total orders created.", "counter");
        out.append("mall_orders_created_total ").append(ordersCreatedTotal.sum()).append('\n');

        appendHeader(out, "mall_payments_total", "Total payment outcomes.", "counter");
        out.append("mall_payments_total{result=\"success\"} ").append(paymentSuccessTotal.sum()).append('\n');
        out.append("mall_payments_total{result=\"failed\"} ").append(paymentFailedTotal.sum()).append('\n');

        appendHeader(out, "mall_seckill_requests_total", "Total seckill order attempts.", "counter");
        out.append("mall_seckill_requests_total{result=\"hit\"} ").append(seckillHitTotal.sum()).append('\n');
        out.append("mall_seckill_requests_total{result=\"rate_limited\"} ")
                .append(seckillRateLimitedTotal.sum()).append('\n');

        appendHeader(out, "mall_after_sales_created_total", "Total after-sale requests created.", "counter");
        out.append("mall_after_sales_created_total ").append(afterSalesCreatedTotal.sum()).append('\n');

        appendHeader(out, "mall_after_sales_arbitration_advance_total",
                "Total after-sale arbitrations triggering platform receivable advance.", "counter");
        out.append("mall_after_sales_arbitration_advance_total ")
                .append(afterSalesArbitrationAdvanceTotal.sum()).append('\n');

        // 4. Async & ledger health gauges
        appendHeader(out, "mall_outbox_pending_count",
                "Number of sys_outbox_event rows currently in PENDING status.", "gauge");
        out.append("mall_outbox_pending_count ").append(g.outboxPendingCount()).append('\n');

        appendHeader(out, "mall_outbox_retrying_count",
                "Number of sys_outbox_event PENDING rows with prior failures/retries.", "gauge");
        out.append("mall_outbox_retrying_count ").append(g.outboxRetryingCount()).append('\n');

        appendHeader(out, "mall_outbox_dead_count",
                "Number of sys_outbox_event rows currently in DEAD status.", "gauge");
        out.append("mall_outbox_dead_count ").append(g.outboxDeadCount()).append('\n');

        appendHeader(out, "mall_reconcile_last_discrepancy_count",
                "Discrepancy count from the most recent ledger reconciliation patrol.", "gauge");
        out.append("mall_reconcile_last_discrepancy_count ")
                .append(g.reconcileLastDiscrepancyCount()).append('\n');

        appendHeader(out, "mall_payment_compensate_pending_count",
                "Pending expired UNPAID pay orders and REFUNDING after-sales awaiting compensation.", "gauge");
        out.append("mall_payment_compensate_pending_count ")
                .append(g.paymentCompensatePendingCount()).append('\n');

        return out.toString();
    }

    int checkAuthorization(RoutingContext ctx) {
        if (config.hasAuthConfigured()) {
            String auth = ctx.request().getHeader("Authorization");
            if (auth == null) {
                return 401;
            }
            if (config.bearerToken() != null && !config.bearerToken().isBlank()
                    && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                byte[] expected = config.bearerToken().getBytes(StandardCharsets.UTF_8);
                byte[] actual = auth.substring(7).getBytes(StandardCharsets.UTF_8);
                if (MessageDigest.isEqual(expected, actual)) {
                    return 200;
                }
            }
            if (config.basicAuth() != null && !config.basicAuth().isBlank()
                    && auth.regionMatches(true, 0, "Basic ", 0, 6)) {
                try {
                    byte[] expected = config.basicAuth().getBytes(StandardCharsets.UTF_8);
                    byte[] actual = Base64.getDecoder().decode(auth.substring(6).strip());
                    if (MessageDigest.isEqual(expected, actual)) {
                        return 200;
                    }
                } catch (IllegalArgumentException ignored) {
                    return 401;
                }
            }
            return 401;
        }
        if (config.allowInternal() && ctx.request().remoteAddress() != null
                && isInternalAddress(ctx.request().remoteAddress().hostAddress())) {
            return 200;
        }
        return 403;
    }

    static boolean isInternalAddress(String hostAddress) {
        if (hostAddress == null || hostAddress.isBlank()) {
            return false;
        }
        try {
            InetAddress addr = InetAddress.getByName(hostAddress);
            return addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isLinkLocalAddress();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void appendHeader(StringBuilder out, String name, String help, String type) {
        out.append("# HELP ").append(name).append(' ').append(help).append('\n');
        out.append("# TYPE ").append(name).append(' ').append(type).append('\n');
    }

    private static String escapeLabel(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }

    private static double roundTwoDecimals(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
