package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.internal.ProductSearchSupport;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ProductSearchModels.SearchRebuildJob;
import io.ledgermall.core.model.SearchProductDocument;
import io.ledgermall.core.spi.ProductSearchPort;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Admin service for idempotently triggering and tracking full product search index rebuilds.
 */
public final class MallSearchRebuildService {
    private static final Logger LOG = LoggerFactory.getLogger(MallSearchRebuildService.class);
    private static final int BATCH_SIZE = 100;
    private static final String SELECT_COLS = """
            job_no, tenant_id, idempotency_key, engine, status,
            total_count, processed_count, synced_count, deleted_count, failed_count,
            last_error, started_at, finished_at, created_at, updated_at
            """;

    private final Vertx vertx;
    private final Pool pool;
    private final ProductSearchSupport searchSupport;
    private final ProductSearchPort searchPort;
    private final BizIdGenerator idGenerator;

    public MallSearchRebuildService(
            Vertx vertx,
            Pool pool,
            ProductSearchSupport searchSupport,
            ProductSearchPort searchPort,
            BizIdGenerator idGenerator) {
        this.vertx = Objects.requireNonNull(vertx, "vertx");
        this.pool = Objects.requireNonNull(pool, "pool");
        this.searchSupport = Objects.requireNonNull(searchSupport, "searchSupport");
        this.searchPort = Objects.requireNonNull(searchPort, "searchPort");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
    }

    public String currentEngine() {
        return searchPort.engineName();
    }

    public Future<SearchRebuildJob> triggerRebuild(MallScope scope, String rawIdempotencyKey) {
        if (scope == null || !scope.isAdminPlatform()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.MERCHANT_SCOPE_DENIED, "Admin scope is required"));
        }
        String tenantId = scope.tenantId();
        String idempotencyKey = normalizeKey(rawIdempotencyKey);

        record TriggerResult(SearchRebuildJob job, boolean shouldLaunch) {}

        return pool.withTransaction(conn -> {
            Future<SearchRebuildJob> idemCheck = idempotencyKey == null
                    ? Future.succeededFuture(null)
                    : conn.preparedQuery("SELECT " + SELECT_COLS
                                    + " FROM mall_search_rebuild_job WHERE tenant_id = ? AND idempotency_key = ? FOR UPDATE")
                            .execute(Tuple.of(tenantId, idempotencyKey))
                            .map(rs -> rs.size() == 0 ? null : mapRow(rs.iterator().next()));

            return idemCheck.compose(existingByIdem -> {
                if (existingByIdem != null) {
                    return Future.succeededFuture(new TriggerResult(existingByIdem, false));
                }
                return conn.preparedQuery("SELECT " + SELECT_COLS
                                + " FROM mall_search_rebuild_job WHERE tenant_id = ? AND status IN ('PENDING', 'RUNNING')"
                                + " ORDER BY id DESC LIMIT 1 FOR UPDATE")
                        .execute(Tuple.of(tenantId))
                        .compose(activeRows -> {
                            if (activeRows.size() > 0) {
                                return Future.succeededFuture(
                                        new TriggerResult(mapRow(activeRows.iterator().next()), false));
                            }
                            return conn.preparedQuery("SELECT COUNT(*) AS cnt FROM mall_spu WHERE tenant_id = ?")
                                    .execute(Tuple.of(tenantId))
                                    .compose(cntRows -> {
                                        long total = cntRows.size() == 0 ? 0L : cntRows.iterator().next().getLong("cnt");
                                        String jobNo = idGenerator.nextId("SRB");
                                        return conn.preparedQuery("""
                                                INSERT INTO mall_search_rebuild_job
                                                    (tenant_id, job_no, idempotency_key, engine, status,
                                                     total_count, triggered_by, started_at)
                                                VALUES (?, ?, ?, ?, 'RUNNING', ?, ?, UTC_TIMESTAMP(3))
                                                """)
                                                .execute(Tuple.of(
                                                        tenantId,
                                                        jobNo,
                                                        idempotencyKey,
                                                        searchPort.engineName(),
                                                        total,
                                                        scope.operatorId()))
                                                .compose(ignored -> conn.preparedQuery(
                                                                "SELECT " + SELECT_COLS
                                                                + " FROM mall_search_rebuild_job WHERE tenant_id = ? AND job_no = ?")
                                                        .execute(Tuple.of(tenantId, jobNo)))
                                                .map(rows -> new TriggerResult(
                                                        mapRow(rows.iterator().next()), true));
                                    });
                        });
            });
        }).map(res -> {
            if (res.shouldLaunch()) {
                vertx.runOnContext(v -> executeRebuild(res.job().tenantId(), res.job().jobNo()));
            }
            return res.job();
        });
    }

    public Future<SearchRebuildJob> getJob(MallScope scope, String jobNo) {
        if (scope == null || !scope.isAdminPlatform()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.MERCHANT_SCOPE_DENIED, "Admin scope is required"));
        }
        if (jobNo == null || jobNo.isBlank()) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "jobNo", "jobNo is required"));
        }
        return pool.preparedQuery("SELECT " + SELECT_COLS
                        + " FROM mall_search_rebuild_job WHERE tenant_id = ? AND job_no = ?")
                .execute(Tuple.of(scope.tenantId(), jobNo.strip()))
                .map(rs -> {
                    if (rs.size() == 0) {
                        throw ApiException.missing();
                    }
                    return mapRow(rs.iterator().next());
                });
    }

    public Future<PageResult<SearchRebuildJob>> listJobs(MallScope scope, int page, int pageSize) {
        if (scope == null || !scope.isAdminPlatform()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.MERCHANT_SCOPE_DENIED, "Admin scope is required"));
        }
        int safePage = Math.max(1, page);
        int safePageSize = Math.max(1, Math.min(100, pageSize));
        int offset = (safePage - 1) * safePageSize;
        String tenantId = scope.tenantId();

        Future<Long> countFuture = pool.preparedQuery(
                        "SELECT COUNT(*) AS cnt FROM mall_search_rebuild_job WHERE tenant_id = ?")
                .execute(Tuple.of(tenantId))
                .map(rs -> rs.size() == 0 ? 0L : rs.iterator().next().getLong("cnt"));
        Future<List<SearchRebuildJob>> listFuture = pool.preparedQuery(
                        "SELECT " + SELECT_COLS + " FROM mall_search_rebuild_job WHERE tenant_id = ?"
                        + " ORDER BY id DESC LIMIT ? OFFSET ?")
                .execute(Tuple.of(tenantId, safePageSize, offset))
                .map(rs -> {
                    var items = new ArrayList<SearchRebuildJob>(rs.size());
                    for (Row row : rs) {
                        items.add(mapRow(row));
                    }
                    return (List<SearchRebuildJob>) items;
                });

        return Future.all(countFuture, listFuture)
                .map(all -> new PageResult<>(all.resultAt(1), all.resultAt(0), safePage, safePageSize));
    }

    private void executeRebuild(String tenantId, String jobNo) {
        searchPort.ensureIndex()
                .compose(ignored -> processNextBatch(tenantId, jobNo, 0L))
                .compose(ignored -> pool.preparedQuery("""
                        UPDATE mall_search_rebuild_job
                        SET status = 'COMPLETED', finished_at = UTC_TIMESTAMP(3), updated_at = UTC_TIMESTAMP(3)
                        WHERE tenant_id = ? AND job_no = ?
                        """).execute(Tuple.of(tenantId, jobNo)))
                .onFailure(cause -> {
                    LOG.warn("Search index rebuild job {} failed: {}", jobNo, cause.getMessage());
                    String msg = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
                    if (msg.length() > 500) {
                        msg = msg.substring(0, 500);
                    }
                    pool.preparedQuery("""
                            UPDATE mall_search_rebuild_job
                            SET status = 'FAILED', last_error = ?, finished_at = UTC_TIMESTAMP(3),
                                updated_at = UTC_TIMESTAMP(3)
                            WHERE tenant_id = ? AND job_no = ?
                            """).execute(Tuple.of(msg, tenantId, jobNo));
                });
    }

    private Future<Void> processNextBatch(String tenantId, String jobNo, long afterSpuId) {
        return searchSupport.loadSearchDocumentBatch(tenantId, afterSpuId, BATCH_SIZE).compose(batch -> {
            if (batch.isEmpty()) {
                return Future.succeededFuture();
            }
            var toUpsert = new ArrayList<SearchProductDocument>();
            var toDelete = new ArrayList<Long>();
            long maxSpuId = afterSpuId;
            for (SearchProductDocument doc : batch) {
                if (doc.id() > maxSpuId) {
                    maxSpuId = doc.id();
                }
                if (doc.isSellable()) {
                    toUpsert.add(doc);
                } else {
                    toDelete.add(doc.id());
                }
            }

            Future<Void> syncFuture = toUpsert.isEmpty()
                    ? Future.succeededFuture()
                    : searchPort.upsertBatch(toUpsert);
            for (Long spuId : toDelete) {
                syncFuture = syncFuture.compose(ignored -> searchPort.delete(tenantId, spuId));
            }

            final long nextAfterSpuId = maxSpuId;
            final long batchProcessed = batch.size();
            final long batchSynced = toUpsert.size();
            final long batchDeleted = toDelete.size();

            return syncFuture.compose(ignored -> pool.preparedQuery("""
                    UPDATE mall_search_rebuild_job
                    SET processed_count = processed_count + ?,
                        synced_count = synced_count + ?,
                        deleted_count = deleted_count + ?,
                        last_spu_id = ?,
                        updated_at = UTC_TIMESTAMP(3)
                    WHERE tenant_id = ? AND job_no = ?
                    """).execute(Tuple.of(
                    batchProcessed, batchSynced, batchDeleted, nextAfterSpuId, tenantId, jobNo)))
                    .compose(ignored -> processNextBatch(tenantId, jobNo, nextAfterSpuId));
        });
    }

    private static String normalizeKey(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > 64) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "idempotencyKey",
                    "idempotencyKey exceeds 64 characters");
        }
        return trimmed;
    }

    private static SearchRebuildJob mapRow(Row row) {
        return new SearchRebuildJob(
                row.getString("job_no"),
                row.getString("tenant_id"),
                row.getString("idempotency_key"),
                row.getString("engine"),
                row.getString("status"),
                row.getLong("total_count"),
                row.getLong("processed_count"),
                row.getLong("synced_count"),
                row.getLong("deleted_count"),
                row.getLong("failed_count"),
                row.getString("last_error"),
                toInstant(row, "started_at"),
                toInstant(row, "finished_at"),
                toInstant(row, "created_at"),
                toInstant(row, "updated_at"));
    }

    private static Instant toInstant(Row row, String col) {
        LocalDateTime ldt = row.getLocalDateTime(col);
        return ldt == null ? null : ldt.toInstant(ZoneOffset.UTC);
    }
}
