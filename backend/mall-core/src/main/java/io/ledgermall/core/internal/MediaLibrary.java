package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlConnection;

import static io.ledgermall.core.internal.MallSql.*;

final class MediaLibrary {
    private static final String OWNED = """
            FROM mall_media_asset a WHERE a.tenant_id=? AND a.owner_type=? AND a.owner_id=?
              AND a.status='ACTIVE' AND a.library_category IS NOT NULL
            """;
    // Count actual bindings, including copied drafts and paused slots. No stale client-side ref counts.
    private static final String REFERENCES = """
            (SELECT COUNT(*) FROM mall_spu s WHERE s.tenant_id=a.tenant_id AND s.main_image_url=a.url)
            + (SELECT COUNT(*) FROM mall_ops_slot o WHERE o.tenant_id=a.tenant_id AND o.image_url=a.url)
            + (SELECT COUNT(*) FROM mall_article_image i WHERE i.asset_id=a.id)
            + (SELECT COUNT(*) FROM mall_layout_image l WHERE l.asset_id=a.id)
            """;
    private final String tenant;
    private final String type;
    private final long owner;

    MediaLibrary(MallScope scope) {
        tenant = scope.tenantId();
        type = scope.isAdminPlatform() ? "ADMIN" : "MERCHANT";
        owner = scope.isAdminPlatform() ? scope.operatorId() : scope.merchantId();
    }

    Future<JsonObject> list(Pool pool, String keyword, String category, int page) {
        require(page >= 1 && page <= 1000000, "page", "Invalid page");
        String pattern = "%" + escapeLike(keyword == null ? "" : keyword.strip()) + "%";
        return query(pool, "SELECT DISTINCT library_category " + OWNED + " ORDER BY library_category",
                tenant, type, owner).compose(categories -> query(pool,
                "SELECT id, file_name, url, library_category, " + REFERENCES + " AS refs " + OWNED + """
                  AND (? IS NULL OR library_category=?) AND file_name LIKE ?
                ORDER BY id DESC LIMIT 21 OFFSET ?
                """, tenant, type, owner, category, category, pattern, (page - 1) * 20).map(results -> {
            JsonArray items = new JsonArray();
            for (var row : results) {
                if (items.size() == 20) break;
                items.add(new JsonObject().put("id", row.getLong("id").toString())
                        .put("fileName", row.getString("file_name")).put("url", row.getString("url"))
                        .put("category", row.getString("library_category")).put("references", row.getLong("refs")));
            }
            return new JsonObject().put("items", items).put("hasMore", results.size() > 20)
                    .put("categories", new JsonArray(rows(categories, row -> row.getString(0))));
        }));
    }

    Future<JsonObject> change(Pool pool, long id, String category) {
        // All writers lock the asset before assigning it. Read references only AFTER acquiring
        // the lock so a concurrent commit is visible even with MySQL REPEATABLE READ.
        return pool.withTransaction(conn -> first(conn, "SELECT id " + OWNED + " AND id=? FOR UPDATE",
                tenant, type, owner, id).compose(asset -> {
            if (asset == null) throw missing();
            if (category != null) {
                return query(conn, "UPDATE mall_media_asset SET library_category=? WHERE tenant_id=? AND id=?",
                        category, tenant, id).map(new JsonObject().put("category", category));
            }
            return first(conn, "SELECT " + REFERENCES + " AS refs FROM mall_media_asset a WHERE id=?", id)
                    .compose(row -> {
                        if (row.getLong("refs") > 0) {
                            throw new MallException(MallErrorCode.MEDIA_IN_USE, "id", "素材已被引用，不能删除");
                        }
                        return query(conn, "UPDATE mall_media_asset SET status='DELETED' WHERE tenant_id=? AND id=?",
                                tenant, id).map(new JsonObject().put("deleted", true));
                    });
        }));
    }

    static Future<Void> lockImage(SqlConnection conn, MallScope scope, String url) {
        if (url == null) return Future.succeededFuture();
        // Only canonical, confirmed public URLs. Never accept a PUT ticket, raw key, private
        // attachment, unconfirmed object or URL with a signature appended. 'spu' is the old API.
        require(!url.contains("?") && !url.contains("#"), "imageUrl", "Expected a permanent image URL");
        MediaLibrary library = new MediaLibrary(scope);
        return first(conn, """
                SELECT id FROM mall_media_asset WHERE tenant_id=? AND owner_type=? AND owner_id=?
                  AND status='ACTIVE' AND url=? AND BINARY url=BINARY ?
                  AND (library_category IS NOT NULL OR object_key LIKE 'spu/%') FOR UPDATE
                """, library.tenant, library.type, library.owner, url, url).map(row -> {
            if (row == null) throw missing();
            return null;
        });
    }

    private static MallException missing() {
        return new MallException(MallErrorCode.MEDIA_NOT_FOUND, "id", "素材不存在或不属于当前所有者");
    }
}
