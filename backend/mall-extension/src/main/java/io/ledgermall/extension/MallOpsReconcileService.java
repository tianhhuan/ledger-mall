package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.infra.BizIdGenerator;
import io.adminplatform.infra.RedisDistributedLock;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountMismatchSummary;
import io.ledgermall.core.spi.MallLedgerPort.LedgerReconcileSummary;
import io.ledgermall.core.spi.MallLedgerPort.TrialBalanceSummary;
import io.ledgermall.core.spi.MallOutboxPort;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.mysqlclient.MySQLClient;
import io.vertx.redis.client.Redis;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Operational ledger reconciliation patrol service with Redis distributed lock mutual exclusion
 * and persistent audit logging into {@code mall_ops_reconcile_log}.
 */
public final class MallOpsReconcileService {
    private static final Logger LOG = LoggerFactory.getLogger(MallOpsReconcileService.class);
    public static final String LOCK_NAME = "mall:lock:reconcile_patrol";
    private static final long LOCK_TTL_MS = 60_000L;

    private final Vertx vertx;
    private final Pool pool;
    private final RedisDistributedLock distributedLock;
    private final String lockKey;
    private final MallLedgerPort ledgerPort;
    private final MallOutboxPort outboxPort;
    private final BizIdGenerator idGenerator;
    private final String ledgerCode;
    private final boolean scheduleEnabled;
    private final long intervalSeconds;

    private long timerId = -1L;
    private volatile boolean stopped;

    public MallOpsReconcileService(Vertx vertx,
                                   Pool pool,
                                   Redis redis,
                                   MallLedgerPort ledgerPort,
                                   BizIdGenerator idGenerator,
                                   String ledgerCode,
                                   boolean scheduleEnabled,
                                   long intervalSeconds) {
        this(vertx, pool, redis, "admin-platform:", ledgerPort, idGenerator,
                ledgerCode, scheduleEnabled, intervalSeconds);
    }

    public MallOpsReconcileService(Vertx vertx,
                                   Pool pool,
                                   Redis redis,
                                   String redisPrefix,
                                   MallLedgerPort ledgerPort,
                                   BizIdGenerator idGenerator,
                                   String ledgerCode,
                                   boolean scheduleEnabled,
                                   long intervalSeconds) {
        this(vertx, pool, redis, redisPrefix, ledgerPort, null, idGenerator,
                ledgerCode, scheduleEnabled, intervalSeconds);
    }

    public MallOpsReconcileService(Vertx vertx,
                                   Pool pool,
                                   Redis redis,
                                   String redisPrefix,
                                   MallLedgerPort ledgerPort,
                                   MallOutboxPort outboxPort,
                                   BizIdGenerator idGenerator,
                                   String ledgerCode,
                                   boolean scheduleEnabled,
                                   long intervalSeconds) {
        this.vertx = Objects.requireNonNull(vertx, "vertx");
        this.pool = Objects.requireNonNull(pool, "pool");
        this.distributedLock = new RedisDistributedLock(Objects.requireNonNull(redis, "redis"));
        this.lockKey = normalizePrefix(redisPrefix) + LOCK_NAME;
        this.ledgerPort = Objects.requireNonNull(ledgerPort, "ledgerPort");
        this.outboxPort = outboxPort;
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
        this.ledgerCode = (ledgerCode == null || ledgerCode.isBlank()) ? "mall-default" : ledgerCode.strip();
        this.scheduleEnabled = scheduleEnabled;
        if (intervalSeconds <= 0L) {
            throw new IllegalArgumentException("intervalSeconds must be positive");
        }
        this.intervalSeconds = intervalSeconds;
    }

    public synchronized void start() {
        stopped = false;
        if (scheduleEnabled && timerId == -1L) {
            long intervalMs = Math.multiplyExact(intervalSeconds, 1_000L);
            timerId = vertx.setPeriodic(intervalMs, ignored -> runScheduled());
            LOG.info("MallOpsReconcileService scheduler started: ledgerCode={}, intervalSeconds={}",
                    ledgerCode, intervalSeconds);
        }
    }

    public synchronized void stop() {
        stopped = true;
        if (timerId != -1L) {
            vertx.cancelTimer(timerId);
            timerId = -1L;
        }
    }

    public Future<ReconcileLogRecord> triggerManual() {
        return executeWithLock("MANUAL", true);
    }

    public Future<ReconcileLogRecord> runScheduled() {
        if (stopped) {
            return Future.succeededFuture(null);
        }
        return executeWithLock("SCHEDULED", false).onFailure(failure -> {
            if (!stopped) {
                LOG.warn("Scheduled mall reconciliation patrol failed for ledgerCode={}", ledgerCode, failure);
            }
        });
    }

    public Future<PageResult<ReconcileLogRecord>> listLogs(int page, int pageSize) {
        if (page < 1) {
            return Future.failedFuture(ApiException.invalid("page", "page must be >= 1"));
        }
        if (pageSize < 1 || pageSize > 100) {
            return Future.failedFuture(ApiException.invalid("pageSize", "pageSize must be between 1 and 100"));
        }
        int offset = (page - 1) * pageSize;
        return pool.preparedQuery("SELECT COUNT(*) AS cnt FROM mall_ops_reconcile_log")
                .execute()
                .compose(countRs -> {
                    long total = countRs.iterator().next().getLong("cnt");
                    if (total == 0L) {
                        return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                    }
                    return pool.preparedQuery("""
                                    SELECT id, run_no, trigger_type, ledger_code, balanced,
                                           account_count, discrepancy_count, detail_json,
                                           started_at, finished_at, created_at
                                    FROM mall_ops_reconcile_log
                                    ORDER BY created_at DESC, id DESC
                                    LIMIT ? OFFSET ?
                                    """)
                            .execute(Tuple.of(pageSize, offset))
                            .map(rs -> {
                                var items = new ArrayList<ReconcileLogRecord>(rs.size());
                                for (Row row : rs) {
                                    items.add(mapRow(row));
                                }
                                return new PageResult<>(items, total, page, pageSize);
                            });
                });
    }

    private Future<ReconcileLogRecord> executeWithLock(String triggerType, boolean manual) {
        if (stopped) {
            return Future.succeededFuture(null);
        }
        return distributedLock.tryAcquire(lockKey, LOCK_TTL_MS).compose(maybeLease -> {
            if (maybeLease.isEmpty()) {
                if (manual) {
                    return Future.failedFuture(new ApiException(
                            409, "MALL_OPS_JOB_RUNNING", "Reconciliation patrol job is already running"));
                }
                LOG.debug("Skipping scheduled reconciliation patrol; lock {} is held", lockKey);
                return Future.succeededFuture(null);
            }
            RedisDistributedLock.LockLease lease = maybeLease.get();
            Instant startedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            String runNo = idGenerator.nextId("REC");
            return ledgerPort.reconcile(ledgerCode)
                    .compose(summary -> persistLog(runNo, triggerType, summary, startedAt))
                    .transform(outcome -> lease.release()
                            .recover(ignored -> Future.succeededFuture())
                            .transform(ignored -> outcome.succeeded()
                                    ? Future.succeededFuture(outcome.result())
                                    : Future.failedFuture(outcome.cause())));
        });
    }

    private Future<ReconcileLogRecord> persistLog(String runNo, String triggerType,
                                                  LedgerReconcileSummary summary, Instant startedAt) {
        Instant finishedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        JsonObject detailJson = buildDetailJson(summary);
        return pool.withTransaction(conn -> conn.preparedQuery("""
                        INSERT INTO mall_ops_reconcile_log
                            (run_no, trigger_type, ledger_code, balanced, account_count, discrepancy_count,
                             detail_json, started_at, finished_at, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3))
                        """)
                .execute(Tuple.of(
                        runNo,
                        triggerType,
                        summary.ledgerCode(),
                        summary.balanced() ? 1 : 0,
                        summary.accountCount(),
                        summary.discrepancyCount(),
                        detailJson.encode(),
                        utc(startedAt),
                        utc(finishedAt)))
                .compose(res -> {
                    long id = res.property(MySQLClient.LAST_INSERTED_ID);
                    Future<Void> alertFuture = (!summary.balanced() || summary.discrepancyCount() > 0)
                            && outboxPort != null
                            ? outboxPort.publish(
                                    conn,
                                    MallNotificationOutboxHandler.TOPIC_OPS_RECONCILE_ALERT,
                                    "RECONCILE_ALERT:" + runNo,
                                    new JsonObject()
                                            .put("tenantId", "default")
                                            .put("runNo", runNo)
                                            .put("ledgerCode", summary.ledgerCode())
                                            .put("discrepancyCount", summary.discrepancyCount())
                                            .put("triggerType", triggerType)
                                            .encode(),
                                    Instant.now()).mapEmpty()
                            : Future.succeededFuture();
                    return alertFuture.compose(ignored -> conn.preparedQuery("""
                                    SELECT id, run_no, trigger_type, ledger_code, balanced,
                                           account_count, discrepancy_count, detail_json,
                                           started_at, finished_at, created_at
                                    FROM mall_ops_reconcile_log
                                    WHERE id = ?
                                    """)
                            .execute(Tuple.of(id))
                            .map(rs -> mapRow(rs.iterator().next())));
                }));
    }

    private static JsonObject buildDetailJson(LedgerReconcileSummary summary) {
        JsonArray trials = new JsonArray();
        for (TrialBalanceSummary tb : summary.trialBalances()) {
            trials.add(new JsonObject()
                    .put("assetCode", tb.assetCode())
                    .put("debit", tb.debit())
                    .put("credit", tb.credit())
                    .put("balanced", tb.balanced()));
        }
        JsonArray balances = new JsonArray();
        for (AccountMismatchSummary m : summary.balanceMismatches()) {
            balances.add(new JsonObject()
                    .put("accountId", Long.toUnsignedString(m.accountId()))
                    .put("assetCode", m.assetCode())
                    .put("actual", m.actual())
                    .put("expected", m.expected()));
        }
        JsonArray frozen = new JsonArray();
        for (AccountMismatchSummary m : summary.frozenMismatches()) {
            frozen.add(new JsonObject()
                    .put("accountId", Long.toUnsignedString(m.accountId()))
                    .put("assetCode", m.assetCode())
                    .put("actual", m.actual())
                    .put("expected", m.expected()));
        }
        return new JsonObject()
                .put("ledgerCode", summary.ledgerCode())
                .put("balanced", summary.balanced())
                .put("accountCount", summary.accountCount())
                .put("discrepancyCount", summary.discrepancyCount())
                .put("trialBalances", trials)
                .put("balanceMismatches", balances)
                .put("frozenMismatches", frozen);
    }

    private static ReconcileLogRecord mapRow(Row row) {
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
        Object balVal = row.getValue("balanced");
        boolean balanced = balVal instanceof Boolean b ? b : ((Number) balVal).intValue() != 0;
        return new ReconcileLogRecord(
                row.getLong("id"),
                row.getString("run_no"),
                row.getString("trigger_type"),
                row.getString("ledger_code"),
                balanced,
                row.getInteger("account_count"),
                row.getInteger("discrepancy_count"),
                detail,
                instant(row, "started_at"),
                instant(row, "finished_at"),
                instant(row, "created_at"));
    }

    private static Instant instant(Row row, String col) {
        LocalDateTime dt = row.getLocalDateTime(col);
        return dt == null ? null : dt.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
    }

    private static String normalizePrefix(String rawPrefix) {
        String prefix = rawPrefix == null || rawPrefix.isBlank() ? "admin-platform:" : rawPrefix.strip();
        return prefix.endsWith(":") ? prefix : prefix + ":";
    }

    public record ReconcileLogRecord(
            long id,
            String runNo,
            String triggerType,
            String ledgerCode,
            boolean balanced,
            int accountCount,
            int discrepancyCount,
            JsonObject detailJson,
            Instant startedAt,
            Instant finishedAt,
            Instant createdAt) {}
}
