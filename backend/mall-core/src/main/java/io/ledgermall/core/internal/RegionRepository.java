package io.ledgermall.core.internal;

import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import java.util.List;

import static io.ledgermall.core.internal.MallSql.*;

public final class RegionRepository {
    public record RegionRow(long id, long parentId, int level, String areaCode, String name) {}

    Future<List<RegionRow>> listActive(SqlClient client) {
        return query(client, """
                SELECT id, parent_id, level, area_code, name
                FROM mall_region
                WHERE status = 'ACTIVE'
                ORDER BY level ASC, sort_order ASC, id ASC
                """).map(rs -> rows(rs, RegionRepository::mapRow));
    }

    Future<RegionRow> findActiveById(SqlClient client, long id) {
        return first(client, """
                SELECT id, parent_id, level, area_code, name
                FROM mall_region
                WHERE id = ? AND status = 'ACTIVE'
                """, id).map(row -> row == null ? null : mapRow(row));
    }

    private static RegionRow mapRow(Row row) {
        return new RegionRow(
                row.getLong("id"),
                row.getLong("parent_id"),
                row.getInteger("level"),
                row.getString("area_code") == null ? "" : row.getString("area_code"),
                row.getString("name"));
    }
}
