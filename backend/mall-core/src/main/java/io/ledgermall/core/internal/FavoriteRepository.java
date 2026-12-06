package io.ledgermall.core.internal;

import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.Spu;
import io.vertx.core.Future;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;

import static io.ledgermall.core.internal.MallSql.*;

final class FavoriteRepository {
    private static final String SPU_COLUMNS = """
            s.id, s.tenant_id, s.merchant_id, s.spu_code, s.category_id, s.title, s.subtitle, s.main_image_url,
            s.item_type, s.sale_status, s.audit_status, s.audit_remark, s.audited_by, s.audited_at,
            s.min_price_cents, s.max_price_cents, s.shipping_template_id, s.attributes_json,
            s.version, s.created_at, s.updated_at
            """;

    Future<Boolean> exists(SqlClient client, String tenantId, long memberId, long spuId) {
        return first(client, """
                SELECT id FROM mall_member_favorite
                WHERE tenant_id = ? AND member_id = ? AND spu_id = ?
                """, tenantId, memberId, spuId).map(row -> row != null);
    }

    Future<Void> insertIgnore(SqlConnection conn, String tenantId, long memberId, long spuId) {
        return query(conn, """
                INSERT IGNORE INTO mall_member_favorite (tenant_id, member_id, spu_id, created_at)
                VALUES (?, ?, ?, ?)
                """, tenantId, memberId, spuId, now()).mapEmpty();
    }

    Future<Void> delete(SqlConnection conn, String tenantId, long memberId, long spuId) {
        return query(conn, """
                DELETE FROM mall_member_favorite
                WHERE tenant_id = ? AND member_id = ? AND spu_id = ?
                """, tenantId, memberId, spuId).mapEmpty();
    }

    Future<PageResult<Spu>> listByMember(SqlClient client, String tenantId, long memberId, int page, int pageSize) {
        return first(client, """
                SELECT COUNT(*) AS total
                FROM mall_member_favorite f
                JOIN mall_spu s ON s.id = f.spu_id AND s.tenant_id = f.tenant_id
                WHERE f.tenant_id = ? AND f.member_id = ?
                """, tenantId, memberId).compose(countRow -> {
            long total = countRow == null ? 0L : countRow.getLong("total");
            return query(client, """
                    SELECT %s
                    FROM mall_member_favorite f
                    JOIN mall_spu s ON s.id = f.spu_id AND s.tenant_id = f.tenant_id
                    WHERE f.tenant_id = ? AND f.member_id = ?
                    ORDER BY f.created_at DESC, f.id DESC
                    LIMIT ? OFFSET ?
                    """.formatted(SPU_COLUMNS), tenantId, memberId, pageSize, (page - 1L) * pageSize)
                    .map(rs -> new PageResult<>(rows(rs, ProductRepository::mapSpu), total, page, pageSize));
        });
    }
}
