package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.Category;
import io.ledgermall.core.model.CategoryStatus;
import io.vertx.core.Future;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.util.List;

import static io.ledgermall.core.internal.MallSql.*;

final class CategoryRepository {
    private static final String COLUMNS = """
            id, tenant_id, parent_id, category_code, name, level, path, sort_order,
            status, version, created_at, updated_at
            """;

    Future<Category> findById(SqlClient client, String tenantId, long categoryId) {
        return first(client, "SELECT " + COLUMNS + " FROM mall_category WHERE tenant_id = ? AND id = ?",
                tenantId, categoryId).map(row -> row == null ? null : mapCategory(row));
    }

    Future<Category> insert(SqlConnection conn, String tenantId, long parentId, String parentPath,
                            String categoryCode, String name, int level, int sortOrder) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_category
                    (tenant_id, parent_id, category_code, name, level, path, sort_order,
                     status, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, '', ?, 'ACTIVE', 1, ?, ?)
                """, tenantId, parentId, categoryCode, name, level, sortOrder, now, now)
                .compose(res -> {
                    long newId = insertedId(res);
                    String path = parentPath + newId + "/";
                    return query(conn, "UPDATE mall_category SET path = ? WHERE tenant_id = ? AND id = ?",
                            path, tenantId, newId)
                            .compose(ignored -> findById(conn, tenantId, newId));
                });
    }

    Future<Category> update(SqlConnection conn, String tenantId, long categoryId, String name,
                            int sortOrder, CategoryStatus status, long expectedVersion) {
        var now = now();
        return query(conn, """
                UPDATE mall_category
                SET name = ?, sort_order = ?, status = ?, version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND id = ? AND version = ?
                """, name, sortOrder, status.name(), now, tenantId, categoryId, expectedVersion)
                .compose(res -> {
                    if (res.rowCount() == 0) {
                        return findById(conn, tenantId, categoryId).compose(existing -> {
                            if (existing == null) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.CATEGORY_NOT_FOUND, "Category not found: " + categoryId));
                            }
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                    "Category was concurrently modified"));
                        });
                    }
                    return findById(conn, tenantId, categoryId);
                });
    }

    Future<List<Category>> listAll(SqlClient client, String tenantId) {
        return query(client, "SELECT " + COLUMNS + " FROM mall_category WHERE tenant_id = ? "
                        + "ORDER BY level ASC, sort_order ASC, id ASC", tenantId)
                .map(rs -> rows(rs, CategoryRepository::mapCategory));
    }

    Future<List<Category>> listActive(SqlClient client, String tenantId) {
        return query(client, "SELECT " + COLUMNS + " FROM mall_category WHERE tenant_id = ? AND status = 'ACTIVE' "
                        + "ORDER BY level ASC, sort_order ASC, id ASC", tenantId)
                .map(rs -> rows(rs, CategoryRepository::mapCategory));
    }

    private static Category mapCategory(io.vertx.sqlclient.Row row) {
        return new Category(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("parent_id"),
                row.getString("category_code"),
                row.getString("name"),
                row.getInteger("level"),
                row.getString("path"),
                row.getInteger("sort_order"),
                CategoryStatus.valueOf(row.getString("status")),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }
}
