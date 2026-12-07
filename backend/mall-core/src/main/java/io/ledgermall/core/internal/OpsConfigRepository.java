package io.ledgermall.core.internal;

import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OpsConfigModels.OpsSlot;
import io.ledgermall.core.model.OpsConfigModels.OpsSlotType;
import io.ledgermall.core.model.OpsConfigModels.PlatformAgreement;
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

final class OpsConfigRepository {
    private static final String SLOT_COLUMNS = """
            id, tenant_id, slot_type, title, subtitle, image_url, link_url, spu_id,
            sort_order, status, start_at, end_at, version, created_at, updated_at
            """;

    private static final String AGREEMENT_COLUMNS = """
            id, tenant_id, agreement_code, title, content, version_no, status, published_at, updated_at
            """;

    Future<OpsSlot> insertSlot(SqlConnection conn, String tenantId, OpsSlotType slotType, String title,
                               String subtitle, String imageUrl, String linkUrl, Long spuId,
                               int sortOrder, String status, Instant startAt, Instant endAt) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_ops_slot
                    (tenant_id, slot_type, title, subtitle, image_url, link_url, spu_id,
                     sort_order, status, start_at, end_at, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                """, tenantId, slotType.name(), title, subtitle, imageUrl, linkUrl, spuId,
                sortOrder, status, utc(startAt), utc(endAt), now, now)
                .compose(res -> findSlotById(conn, tenantId, insertedId(res)));
    }

    Future<OpsSlot> findSlotById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT " + SLOT_COLUMNS + " FROM mall_ops_slot WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapSlot(row));
    }

    Future<OpsSlot> lockSlotById(SqlConnection conn, String tenantId, long id) {
        return first(conn, "SELECT " + SLOT_COLUMNS
                        + " FROM mall_ops_slot WHERE tenant_id = ? AND id = ? FOR UPDATE",
                tenantId, id).map(row -> row == null ? null : mapSlot(row));
    }

    Future<Integer> updateSlot(SqlConnection conn, String tenantId, long id, OpsSlotType slotType,
                               String title, String subtitle, String imageUrl, String linkUrl,
                               Long spuId, int sortOrder, String status, Instant startAt,
                               Instant endAt, long expectedVersion) {
        return query(conn, """
                UPDATE mall_ops_slot
                SET slot_type = ?,
                    title = ?,
                    subtitle = ?,
                    image_url = ?,
                    link_url = ?,
                    spu_id = ?,
                    sort_order = ?,
                    status = ?,
                    start_at = ?,
                    end_at = ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ? AND version = ?
                """, slotType.name(), title, subtitle, imageUrl, linkUrl, spuId,
                sortOrder, status, utc(startAt), utc(endAt), tenantId, id, expectedVersion)
                .map(res -> res.rowCount());
    }

    Future<Integer> deleteSlot(SqlConnection conn, String tenantId, long id) {
        return query(conn, "DELETE FROM mall_ops_slot WHERE tenant_id = ? AND id = ?", tenantId, id)
                .map(res -> res.rowCount());
    }

    Future<PageResult<OpsSlot>> listAdminSlots(SqlClient client, String tenantId, OpsSlotType slotType,
                                               String status, int page, int pageSize) {
        var where = new StringBuilder(" WHERE tenant_id = ?");
        var params = new ArrayList<Object>();
        params.add(tenantId);
        if (slotType != null) {
            where.append(" AND slot_type = ?");
            params.add(slotType.name());
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND status = ?");
            params.add(status.strip());
        }
        String countSql = "SELECT COUNT(*) FROM mall_ops_slot" + where;
        int offset = (page - 1) * pageSize;
        var dataParams = new ArrayList<Object>(params);
        dataParams.add(pageSize);
        dataParams.add(offset);
        String dataSql = "SELECT " + SLOT_COLUMNS + " FROM mall_ops_slot" + where
                + " ORDER BY sort_order ASC, id DESC LIMIT ? OFFSET ?";
        return client.preparedQuery(countSql).execute(Tuple.from(params)).compose(countRs -> {
            long total = countRs.iterator().next().getLong(0);
            if (total == 0L) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
            }
            return client.preparedQuery(dataSql).execute(Tuple.from(dataParams))
                    .map(rs -> new PageResult<>(rows(rs, OpsConfigRepository::mapSlot), total, page, pageSize));
        });
    }

    Future<List<OpsSlot>> listStoreActiveSlots(SqlClient client, String tenantId, OpsSlotType slotType) {
        var sql = new StringBuilder("SELECT " + SLOT_COLUMNS + """
                FROM mall_ops_slot
                WHERE tenant_id = ?
                  AND status = 'ACTIVE'
                  AND (start_at IS NULL OR start_at <= UTC_TIMESTAMP(3))
                  AND (end_at IS NULL OR end_at > UTC_TIMESTAMP(3))
                """);
        var params = new ArrayList<Object>();
        params.add(tenantId);
        if (slotType != null) {
            sql.append(" AND slot_type = ?");
            params.add(slotType.name());
        }
        sql.append(" ORDER BY sort_order ASC, id ASC");
        return client.preparedQuery(sql.toString()).execute(Tuple.from(params))
                .map(rs -> rows(rs, OpsConfigRepository::mapSlot));
    }

    Future<List<PlatformAgreement>> listAgreements(SqlClient client, String tenantId, boolean publishedOnly) {
        String filter = publishedOnly ? " AND status = 'PUBLISHED'" : "";
        return query(client, "SELECT " + AGREEMENT_COLUMNS
                        + " FROM mall_platform_agreement WHERE tenant_id = ?" + filter + " ORDER BY id ASC",
                tenantId)
                .compose(rs -> {
                    List<PlatformAgreement> list = rows(rs, OpsConfigRepository::mapAgreement);
                    if (!list.isEmpty() || MallScope.DEFAULT_TENANT.equals(tenantId)) {
                        return Future.succeededFuture(list);
                    }
                    return query(client, "SELECT " + AGREEMENT_COLUMNS
                                    + " FROM mall_platform_agreement WHERE tenant_id = ?" + filter + " ORDER BY id ASC",
                            MallScope.DEFAULT_TENANT)
                            .map(fb -> rows(fb, OpsConfigRepository::mapAgreement));
                });
    }

    Future<PlatformAgreement> findAgreementByCode(SqlClient client, String tenantId, String code,
                                                  boolean publishedOnly) {
        String filter = publishedOnly ? " AND status = 'PUBLISHED'" : "";
        return first(client, "SELECT " + AGREEMENT_COLUMNS
                        + " FROM mall_platform_agreement WHERE tenant_id = ? AND agreement_code = ?" + filter,
                tenantId, code)
                .compose(row -> {
                    if (row != null || MallScope.DEFAULT_TENANT.equals(tenantId)) {
                        return Future.succeededFuture(row == null ? null : mapAgreement(row));
                    }
                    return first(client, "SELECT " + AGREEMENT_COLUMNS
                                    + " FROM mall_platform_agreement WHERE tenant_id = ? AND agreement_code = ?"
                                    + filter,
                            MallScope.DEFAULT_TENANT, code)
                            .map(fb -> fb == null ? null : mapAgreement(fb));
                });
    }

    Future<PlatformAgreement> upsertAgreement(SqlConnection conn, String tenantId, String code, String title,
                                              String content, String versionNo, String status, Long updatedBy) {
        var now = now();
        var publishedAt = "PUBLISHED".equals(status) ? now : null;
        return query(conn, """
                INSERT INTO mall_platform_agreement
                    (tenant_id, agreement_code, title, content, version_no, status,
                     published_at, updated_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    title = VALUES(title),
                    content = VALUES(content),
                    version_no = VALUES(version_no),
                    status = VALUES(status),
                    published_at = COALESCE(VALUES(published_at), published_at),
                    updated_by = VALUES(updated_by),
                    updated_at = VALUES(updated_at)
                """, tenantId, code, title, content, versionNo, status, publishedAt, updatedBy, now, now)
                .compose(ignored -> first(conn, "SELECT " + AGREEMENT_COLUMNS
                                + " FROM mall_platform_agreement WHERE tenant_id = ? AND agreement_code = ?",
                        tenantId, code)
                        .map(OpsConfigRepository::mapAgreement));
    }

    private static OpsSlot mapSlot(Row row) {
        return new OpsSlot(
                row.getLong("id"),
                row.getString("tenant_id"),
                OpsSlotType.valueOf(row.getString("slot_type")),
                row.getString("title"),
                row.getString("subtitle"),
                row.getString("image_url"),
                row.getString("link_url"),
                row.getLong("spu_id"),
                row.getInteger("sort_order"),
                row.getString("status"),
                instant(row, "start_at"),
                instant(row, "end_at"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static PlatformAgreement mapAgreement(Row row) {
        return new PlatformAgreement(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("agreement_code"),
                row.getString("title"),
                row.getString("content"),
                row.getString("version_no"),
                row.getString("status"),
                instant(row, "published_at"),
                instant(row, "updated_at"));
    }
}
