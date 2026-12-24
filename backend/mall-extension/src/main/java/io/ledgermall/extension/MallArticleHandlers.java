package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import io.vertx.mysqlclient.MySQLClient;
import io.vertx.mysqlclient.MySQLException;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.RowSet;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.Tuple;
import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

import static io.ledgermall.extension.MallHttpSupport.*;

final class MallArticleHandlers {
    private static final String SELECT = """
            SELECT a.*, s.id AS live_id FROM mall_article a
            LEFT JOIN mall_spu s ON s.tenant_id=a.tenant_id AND s.id=a.spu_id
              AND s.sale_status='ON_SALE' AND s.audit_status='APPROVED'
            WHERE a.tenant_id=?
            """;
    private final Pool pool;

    MallArticleHandlers(Pool pool) { this.pool = pool; }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.of(
                "mallListArticles", ctx -> list(ctx, false),
                "mallGetArticle", ctx -> get(pool, scope(ctx, false).tenantId(), parsePositiveId(ctx.pathParam("id")), false),
                "mallAdminListArticles", ctx -> list(ctx, true),
                "mallAdminSaveArticle", this::save,
                "mallAdminChangeArticleStatus", this::changeStatus,
                "mallAdminSaveArticleCategory", this::saveCategory,
                "mallAdminDeleteArticleCategory", this::deleteCategory);
    }

    private static MallScope scope(RoutingContext ctx, boolean admin) {
        ctx.response().putHeader("Cache-Control", "private, no-store, max-age=0");
        if (!admin) return storefrontScope(ctx);
        MallScope scope = adminScope(ctx, requireAdminPrincipal(ctx));
        if (!scope.isAdminPlatform()) throw new ApiException(403, "FORBIDDEN", "Platform only");
        return scope;
    }

    private static Future<RowSet<Row>> sql(SqlClient client, String statement, Object... args) {
        return client.preparedQuery(statement).execute(Tuple.wrap(args));
    }

    private static JsonObject view(Row row, boolean admin) {
        Long product = row.getLong("spu_id");
        boolean unavailable = product != null && row.getLong("live_id") == null;
        Object blocks = row.getValue("blocks");
        JsonObject item = new JsonObject().put("id", row.getLong("id").toString())
                .put("categoryId", row.getLong("category_id").toString()).put("version", row.getInteger("version"))
                .put("kind", row.getString("kind")).put("title", row.getString("title"))
                .put("status", row.getString("status")).put("productUnavailable", unavailable)
                .put("blocks", blocks instanceof JsonArray ? blocks : new JsonArray(blocks.toString()));
        if (product != null && (admin || !unavailable)) item.put("spuId", product.toString());
        return item;
    }

    private static Future<JsonObject> get(SqlClient client, String tenant, long id, boolean admin) {
        return sql(client, SELECT + " AND a.id=?" + (admin ? "" : " AND a.status='PUBLISHED'"), tenant, id)
                .map(rows -> {
                    if (rows.size() == 0) throw ApiException.missing();
                    return view(rows.iterator().next(), admin);
                });
    }

    private Future<JsonObject> list(RoutingContext ctx, boolean admin) {
        String tenant = scope(ctx, admin).tenantId();
        Map<String, Object> args = parameters(ctx);
        int page = ((Number) args.getOrDefault("page", 1)).intValue();
        String kind = (String) args.get("kind");
        Long category = args.get("categoryId") == null ? null : parsePositiveId(args.get("categoryId").toString());
        String filter = admin ? "" : " AND a.status='PUBLISHED'";
        String categories = "SELECT id,name FROM mall_article_category c WHERE c.tenant_id=?" + (admin ? "" : """
                 AND EXISTS (SELECT 1 FROM mall_article a WHERE a.tenant_id=c.tenant_id AND a.category_id=c.id
                 AND a.status='PUBLISHED')
                """);
        return sql(pool, categories + " ORDER BY id", tenant).compose(cats -> sql(pool, SELECT + filter + """
                 AND (? IS NULL OR a.kind=?) AND (? IS NULL OR a.category_id=?)
                ORDER BY a.updated_at DESC,a.id DESC LIMIT 11 OFFSET ?
                """, tenant, kind, kind, category, category, (page - 1) * 10).map(rows -> {
            JsonArray choices = new JsonArray();
            cats.forEach(c -> choices.add(new JsonObject().put("id", c.getLong("id").toString()).put("name", c.getString("name"))));
            JsonArray items = new JsonArray();
            for (Row row : rows) {
                if (items.size() == 10) break;
                items.add(view(row, admin));
            }
            return new JsonObject().put("items", items).put("categories", choices).put("hasMore", rows.size() > 10);
        }));
    }

    private static ApiException conflict() {
        return new ApiException(409, "MALL_ARTICLE_CONFLICT", "内容状态或版本已变化，请刷新后重试");
    }

    private Future<JsonObject> saveCategory(RoutingContext ctx) {
        String tenant = scope(ctx, true).tenantId();
        JsonObject body = body(ctx);
        String name = body.getString("name").strip();
        if (name.isBlank()) throw ApiException.invalid("name", "Category required");
        String id = body.getString("id");
        return (id == null ? sql(pool, "INSERT INTO mall_article_category(tenant_id,name) VALUES (?,?)", tenant, name)
                : sql(pool, "UPDATE mall_article_category SET name=? WHERE tenant_id=? AND id=?", name, tenant, parsePositiveId(id)))
                .map(rows -> {
                    if (id != null && rows.rowCount() == 0) throw ApiException.missing();
                    return new JsonObject().put("id", id == null ? rows.property(MySQLClient.LAST_INSERTED_ID).toString() : id)
                            .put("name", name);
                }).recover(err -> Future.failedFuture(err instanceof MySQLException e && e.getErrorCode() == 1062
                        ? new ApiException(409, "MALL_CATEGORY_EXISTS", "分类已存在") : err));
    }

    private Future<JsonObject> deleteCategory(RoutingContext ctx) {
        return sql(pool, "DELETE FROM mall_article_category WHERE tenant_id=? AND id=?",
                scope(ctx, true).tenantId(), parsePositiveId(ctx.pathParam("id"))).map(rows -> {
            if (rows.rowCount() == 0) throw ApiException.missing();
            return new JsonObject().put("deleted", true);
        }).recover(err -> Future.failedFuture(err instanceof MySQLException e && e.getErrorCode() == 1451
                ? new ApiException(409, "MALL_CATEGORY_IN_USE", "分类仍有文章") : err));
    }

    // Rebuild an allowlisted block tree rather than passing any user-provided HTML to a renderer.
    private static JsonArray clean(JsonArray input, Set<String> images) {
        JsonArray output = new JsonArray();
        for (int i = 0; i < input.size(); i++) {
            JsonObject raw = input.getJsonObject(i);
            String tag = raw.getString("tag");
            String text = raw.getString("text").replaceAll("<[^<>]*+>", "").strip();
            JsonObject block = new JsonObject().put("tag", tag).put("text", text);
            String url = raw.getString("url", "").strip();
            switch (tag) {
                case "img" -> {
                    if (url.isBlank() || url.contains("?") || url.contains("#")) throw ApiException.invalid("url", "Expected library image");
                    images.add(url);
                    block.put("url", url);
                }
                case "a" -> {
                    try {
                        URI uri = URI.create(url);
                        if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null) {
                            block.put("url", uri.toASCIIString());
                        } else block.put("tag", "p");
                    } catch (IllegalArgumentException invalid) { block.put("tag", "p"); }
                }
                case "p", "strong", "h2" -> { }
                default -> throw ApiException.invalid("tag", "Invalid article tag");
            }
            if (!text.isEmpty() || tag.equals("img")) output.add(block);
        }
        if (output.isEmpty() || output.encode().length() > 30000) throw ApiException.invalid("blocks", "Invalid article length");
        return output;
    }

    private Future<JsonObject> save(RoutingContext ctx) {
        MallScope scope = scope(ctx, true);
        String tenant = scope.tenantId();
        JsonObject body = body(ctx);
        String title = body.getString("title").strip();
        if (title.isBlank()) throw ApiException.invalid("title", "Title required");
        String kind = body.getString("kind");
        long category = parsePositiveId(body.getString("categoryId"));
        Long id = body.containsKey("id") ? parsePositiveId(body.getString("id")) : null;
        Long product = body.containsKey("spuId") ? parsePositiveId(body.getString("spuId")) : null;
        var images = new TreeSet<String>();
        String blocks = clean(body.getJsonArray("blocks"), images).encode();
        return pool.withTransaction(conn -> sql(conn, "SELECT id FROM mall_article_category WHERE tenant_id=? AND id=? FOR SHARE",
                tenant, category).compose(cats -> {
            if (cats.size() == 0) throw ApiException.invalid("categoryId", "Unknown category");
            if (id == null) return sql(conn, """
                    INSERT INTO mall_article(tenant_id,category_id,title,kind,blocks,spu_id) VALUES (?,?,?,?,?,?)
                    """, tenant, category, title, kind, blocks, product).map(result -> result.property(MySQLClient.LAST_INSERTED_ID));
            return sql(conn, """
                    UPDATE mall_article SET category_id=?, title=?, kind=?, blocks=?, spu_id=?, status='DRAFT', version=version+1
                    WHERE tenant_id=? AND id=? AND version=? AND status<>'PUBLISHED'
                    """, category, title, kind, blocks, product, tenant, id, body.getInteger("version")).map(result -> {
                if (result.rowCount() != 1) throw conflict();
                return id;
            });
        }).compose(article -> {
            Future<Void> chain = sql(conn, "DELETE FROM mall_article_image WHERE article_id=?", article).mapEmpty();
            for (String url : images) {
                chain = chain.compose(v -> sql(conn, """
                        SELECT id FROM mall_media_asset WHERE tenant_id=? AND owner_type='ADMIN' AND owner_id=?
                          AND status='ACTIVE' AND library_category IS NOT NULL AND url=? AND BINARY url=BINARY ? FOR UPDATE
                        """, tenant, scope.operatorId(), url, url)).compose(rows -> {
                    if (rows.size() != 1) throw ApiException.invalid("url", "Image must come from your media library");
                    return sql(conn, "INSERT INTO mall_article_image(article_id,asset_id) VALUES (?,?)",
                            article, rows.iterator().next().getLong("id")).mapEmpty();
                });
            }
            return chain.compose(v -> get(conn, tenant, article, true));
        }));
    }

    private Future<JsonObject> changeStatus(RoutingContext ctx) {
        String tenant = scope(ctx, true).tenantId();
        long id = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        String next = body.getString("status");
        return pool.withTransaction(conn -> sql(conn, """
                UPDATE mall_article SET status=?, version=version+1 WHERE tenant_id=? AND id=? AND version=?
                AND ((?='PUBLISHED' AND status IN ('DRAFT','OFFLINE')) OR (?='OFFLINE' AND status='PUBLISHED'))
                """, next, tenant, id, body.getInteger("version"), next, next).compose(result -> {
            if (result.rowCount() != 1) throw conflict();
            return get(conn, tenant, id, true);
        }));
    }
}
