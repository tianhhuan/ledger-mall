package io.ledgermall.b2b2c;

import io.adminplatform.infra.BizIdGenerator;
import io.adminplatform.infra.RedisDistributedLock;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.redis.client.Redis;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.ledgermall.b2b2c.B2b2cSql.*;

/**
 * Periodic and manually triggered batch settlement generator across all ACTIVE third-party merchants,
 * guarded by Redis distributed lock {@code mall:lock:b2b2c_auto_settle} and audited in {@code mall_settlement_job_run}.
 */
public final class B2b2cSettlementBatchService {
    private static final Logger LOG = LoggerFactory.getLogger(B2b2cSettlementBatchService.class);
    public static final String LOCK_KEY = "mall:lock:b2b2c_auto_settle";
    private static final long LOCK_TTL_MS = 120_000L;

    private final Vertx vertx;
    private final Pool pool;
    private final RedisDistributedLock distributedLock;
    private final String lockKey;
    private final MerchantSettlementService settlementService;
    private final BizIdGenerator idGenerator;
    private final boolean scheduleEnabled;
    private final long intervalSeconds;
    private final long windowHours;

    private long timerId = -1L;
    private volatile boolean stopped;

    public B2b2cSettlementBatchService(Vertx vertx,
                                       Pool pool,
                                       Redis redis,
                                       MerchantSettlementService settlementService,
                                       BizIdGenerator idGenerator,
                                       boolean scheduleEnabled,
                                       long intervalSeconds,
                                       long windowHours) {
        this(vertx, pool, redis, "admin-platform:", settlementService, idGenerator,
                scheduleEnabled, intervalSeconds, windowHours);
    }

    public B2b2cSettlementBatchService(Vertx vertx,
                                       Pool pool,
                                       Redis redis,
                                       String redisPrefix,
                                       MerchantSettlementService settlementService,
                                       BizIdGenerator idGenerator,
                                       boolean scheduleEnabled,
                                       long intervalSeconds,
                                       long windowHours) {
        this.vertx = Objects.requireNonNull(vertx, "vertx");
        this.pool = Objects.requireNonNull(pool, "pool");
        this.distributedLock = new RedisDistributedLock(Objects.requireNonNull(redis, "redis"));
        this.lockKey = normalizePrefix(redisPrefix) + LOCK_KEY;
        this.settlementService = Objects.requireNonNull(settlementService, "settlementService");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
        this.scheduleEnabled = scheduleEnabled;
        if (intervalSeconds <= 0L) {
            throw new IllegalArgumentException("intervalSeconds must be positive");
        }
        if (windowHours <= 0L) {
            throw new IllegalArgumentException("windowHours must be positive");
        }
        this.intervalSeconds = intervalSeconds;
        this.windowHours = windowHours;
    }

    public synchronized void start() {
        stopped = false;
        if (scheduleEnabled && timerId == -1L) {
            long intervalMs = Math.multiplyExact(intervalSeconds, 1_000L);
            timerId = vertx.setPeriodic(intervalMs, ignored -> runScheduled());
            LOG.info("B2b2cSettlementBatchService scheduler started: intervalSeconds={}, windowHours={}",
                    intervalSeconds, windowHours);
        }
    }

    public synchronized void stop() {
        stopped = true;
        if (timerId != -1L) {
            vertx.cancelTimer(timerId);
            timerId = -1L;
        }
    }

    public Future<SettlementJobRun> runManual(MallScope scope, Instant optionalStart, Instant optionalEnd) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            Instant end = optionalEnd != null ? optionalEnd : Instant.now().truncatedTo(ChronoUnit.MILLIS);
            Instant start = optionalStart != null ? optionalStart : end.minus(windowHours, ChronoUnit.HOURS);
            require(end.isAfter(start), "periodEnd", "periodEnd must be after periodStart");
            return executeBatch(scope, "MANUAL", start, end, true);
        });
    }

    public Future<SettlementJobRun> runScheduled() {
        if (stopped) {
            return Future.succeededFuture(null);
        }
        Instant end = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant start = end.minus(windowHours, ChronoUnit.HOURS);
        return executeBatch(MallScope.adminPlatform(MallScope.DEFAULT_TENANT, 0L), "SCHEDULED", start, end, false)
                .onFailure(failure -> {
                    if (!stopped) {
                        LOG.warn("Scheduled B2B2C auto-settlement batch failed", failure);
                    }
                });
    }

    public Future<PageResult<SettlementJobRun>> listJobRuns(MallScope scope, int page, int pageSize) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            int offset = (page - 1) * pageSize;
            String tenantId = scope.tenantId();
            return first(pool, "SELECT COUNT(*) AS cnt FROM mall_settlement_job_run WHERE tenant_id = ?", tenantId)
                    .compose(countRow -> {
                        long total = countRow == null ? 0L : countRow.getLong("cnt");
                        if (total == 0L) {
                            return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                        }
                        return query(pool, """
                                        SELECT id, tenant_id, run_no, trigger_type, period_start, period_end,
                                               total_merchants, generated_count, skipped_empty_count, failed_count,
                                               detail_json, started_at, finished_at, created_at
                                        FROM mall_settlement_job_run
                                        WHERE tenant_id = ?
                                        ORDER BY created_at DESC, id DESC
                                        LIMIT ? OFFSET ?
                                        """, tenantId, pageSize, offset)
                                .map(rs -> new PageResult<>(
                                        rows(rs, B2b2cSettlementBatchService::mapJobRun), total, page, pageSize));
                    });
        });
    }

    private Future<SettlementJobRun> executeBatch(MallScope scope, String triggerType,
                                                  Instant periodStart, Instant periodEnd, boolean manual) {
        if (stopped) {
            return Future.succeededFuture(null);
        }
        return distributedLock.tryAcquire(lockKey, LOCK_TTL_MS).compose(maybeLease -> {
            if (maybeLease.isEmpty()) {
                if (manual) {
                    return Future.failedFuture(new B2b2cException(
                            B2b2cErrorCode.SETTLEMENT_JOB_RUNNING, "job",
                            "Settlement batch job is already running"));
                }
                LOG.debug("Skipping scheduled B2B2C auto-settlement; lock {} is held", lockKey);
                return Future.succeededFuture(null);
            }
            RedisDistributedLock.LockLease lease = maybeLease.get();
            Instant startedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            String runNo = idGenerator.nextId("STLJOB");

            return processMerchants(scope, runNo, triggerType, periodStart, periodEnd, startedAt)
                    .transform(outcome -> lease.release()
                            .recover(ignored -> Future.succeededFuture())
                            .transform(ignored -> outcome.succeeded()
                                    ? Future.succeededFuture(outcome.result())
                                    : Future.failedFuture(outcome.cause())));
        });
    }

    private Future<SettlementJobRun> processMerchants(MallScope scope, String runNo, String triggerType,
                                                      Instant periodStart, Instant periodEnd, Instant startedAt) {
        String tenantId = scope.tenantId();
        return query(pool, """
                        SELECT id
                        FROM mall_merchant
                        WHERE tenant_id = ?
                          AND merchant_type <> 'SELF_OPERATED'
                          AND status = 'ACTIVE'
                        ORDER BY id ASC
                        """, tenantId)
                .compose(rs -> {
                    var merchantIds = new ArrayList<Long>(rs.size());
                    for (Row row : rs) {
                        merchantIds.add(row.getLong("id"));
                    }
                    var stats = new BatchAccumulator();
                    Future<Void> chain = Future.succeededFuture();
                    for (Long merchantId : merchantIds) {
                        chain = chain.compose(ignored -> settlementService
                                .generateSettlement(scope, merchantId, periodStart, periodEnd)
                                .map(detail -> {
                                    stats.generatedCount++;
                                    stats.generated.add(new JsonObject()
                                            .put("merchantId", Long.toUnsignedString(merchantId))
                                            .put("settlementNo", detail.settlement().settlementNo())
                                            .put("netSettlementCents", detail.settlement().netSettlementCents()));
                                    return (Void) null;
                                })
                                .recover(cause -> {
                                    if (cause instanceof B2b2cException b2b
                                            && b2b.code() == B2b2cErrorCode.SETTLEMENT_EMPTY_PERIOD) {
                                        stats.skippedEmptyCount++;
                                        return Future.succeededFuture();
                                    }
                                    stats.failedCount++;
                                    stats.errors.add(new JsonObject()
                                            .put("merchantId", Long.toUnsignedString(merchantId))
                                            .put("error", cause == null ? "Unknown error" : cause.getMessage()));
                                    LOG.warn("Settlement generation failed for merchant {} in batch {}",
                                            merchantId, runNo, cause);
                                    return Future.succeededFuture();
                                }));
                    }
                    return chain.compose(ignored -> {
                        Instant finishedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
                        JsonObject detailJson = new JsonObject()
                                .put("generated", stats.generated)
                                .put("errors", stats.errors);
                        return query(pool, """
                                        INSERT INTO mall_settlement_job_run
                                            (tenant_id, run_no, trigger_type, period_start, period_end,
                                             total_merchants, generated_count, skipped_empty_count, failed_count,
                                             detail_json, started_at, finished_at, created_at)
                                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3))
                                        """,
                                        tenantId, runNo, triggerType, utc(periodStart), utc(periodEnd),
                                        merchantIds.size(), stats.generatedCount, stats.skippedEmptyCount,
                                        stats.failedCount, detailJson.encode(), utc(startedAt), utc(finishedAt))
                                .compose(res -> first(pool, """
                                        SELECT id, tenant_id, run_no, trigger_type, period_start, period_end,
                                               total_merchants, generated_count, skipped_empty_count, failed_count,
                                               detail_json, started_at, finished_at, created_at
                                        FROM mall_settlement_job_run
                                        WHERE id = ?
                                        """, insertedId(res)))
                                .map(B2b2cSettlementBatchService::mapJobRun);
                    });
                });
    }

    private static SettlementJobRun mapJobRun(Row row) {
        Object detailVal = row.getValue("detail_json");
        JsonObject detail;
        if (detailVal == null) {
            detail = null;
        } else if (detailVal instanceof JsonObject jo) {
            detail = jo;
        } else if (detailVal instanceof String str) {
            detail = str.isBlank() ? null : new JsonObject(str);
        } else {
            detail = JsonObject.mapFrom(detailVal);
        }
        return new SettlementJobRun(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("run_no"),
                row.getString("trigger_type"),
                instant(row, "period_start"),
                instant(row, "period_end"),
                row.getInteger("total_merchants"),
                row.getInteger("generated_count"),
                row.getInteger("skipped_empty_count"),
                row.getInteger("failed_count"),
                detail,
                instant(row, "started_at"),
                instant(row, "finished_at"),
                instant(row, "created_at"));
    }

    private static String normalizePrefix(String rawPrefix) {
        String prefix = rawPrefix == null || rawPrefix.isBlank() ? "admin-platform:" : rawPrefix.strip();
        return prefix.endsWith(":") ? prefix : prefix + ":";
    }

    private static final class BatchAccumulator {
        int generatedCount;
        int skippedEmptyCount;
        int failedCount;
        final JsonArray generated = new JsonArray();
        final JsonArray errors = new JsonArray();
    }

    public record SettlementJobRun(
            long id,
            String tenantId,
            String runNo,
            String triggerType,
            Instant periodStart,
            Instant periodEnd,
            int totalMerchants,
            int generatedCount,
            int skippedEmptyCount,
            int failedCount,
            JsonObject detailJson,
            Instant startedAt,
            Instant finishedAt,
            Instant createdAt) {}
}
