package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlConnection;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.Set;
import java.util.TreeSet;

import static io.ledgermall.core.internal.MallSql.*;

/** The head row serializes draft writes, publish and restore. Releases are append-only. */
public final class HomeLayoutService {
    private static final DateTimeFormatter UTC = new DateTimeFormatterBuilder().appendInstant(3).toFormatter();
    private static final String HEAD = "SELECT * FROM mall_layout WHERE tenant_id=? AND merchant_id=?";
    private static final String RELEASE = "SELECT snapshot FROM mall_layout_release WHERE tenant_id=? AND merchant_id=? AND revision=?";
    private static final Set<String> TYPES = Set.of("CAROUSEL", "NAV", "SEARCH", "NOTICE", "PRODUCT", "COUPON", "SECKILL");
    private static final Set<String> TARGETS = Set.of("PRODUCT", "ARTICLE", "CATEGORY", "COUPON", "SECKILL", "SEARCH");
    private final Pool pool;

    /** Redis key of a short-lived draft preview ticket, shared by platform and shop editors. */
    public static String previewKey(String layoutPrefix, String tenant, long shop, String ticket) {
        return layoutPrefix + tenant + ":" + shop + ":preview:" + ticket;
    }

    /** Redis key of an immutable published revision cache entry, per tenant and shop. */
    public static String liveKey(String layoutPrefix, String tenant, long shop, int version) {
        return layoutPrefix + tenant + ":" + shop + ":live:" + version;
    }

    /** The "mall:layout:" namespace that preview/live keys are built on. */
    public static String layoutPrefix(String redisPrefix) {
        return (redisPrefix.endsWith(":") ? redisPrefix : redisPrefix + ":") + "mall:layout:";
    }

    public HomeLayoutService(Pool pool) { this.pool = pool; }

    private static JsonObject snapshot(Row row, String field) {
        Object value = row.getValue(field);
        return value instanceof JsonObject object ? object : new JsonObject(value.toString());
    }

    private static JsonObject empty() {
        return new JsonObject().put("version", 0).put("images", new JsonObject());
    }

    private static MallException conflict() {
        return new MallException(MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version", "首页版本已变化，请刷新");
    }

    public Future<JsonObject> state(MallScope scope, long shop) {
        return pool.withTransaction(conn -> first(conn, HEAD, scope.tenantId(), shop).compose(row -> {
            JsonObject state = new JsonObject().put("draft", row == null ? empty() : snapshot(row, "draft"))
                    .put("liveVersion", row == null ? 0 : row.getInteger("live_version"));
            return query(conn, """
                    SELECT revision,action,source_version,operator_id,created_at FROM mall_layout_release
                    WHERE tenant_id=? AND merchant_id=? ORDER BY revision DESC LIMIT 50
                    """, scope.tenantId(), shop).map(history -> state.put("history", new JsonArray(rows(history, r ->
                    new JsonObject().put("version", r.getInteger("revision")).put("action", r.getString("action"))
                            .put("sourceVersion", r.getInteger("source_version"))
                            .put("operatorId", r.getLong("operator_id").toString())
                            .put("createdAt", UTC.format(instant(r, "created_at")))))));
        }));
    }

    public Future<Integer> liveVersion(String tenant, long shop) {
        return first(pool, "SELECT live_version FROM mall_layout WHERE tenant_id=? AND merchant_id=?", tenant, shop)
                .map(row -> row == null ? 0 : row.getInteger("live_version"));
    }

    public Future<JsonObject> live(String tenant, long shop, int revision) {
        if (revision == 0) return Future.succeededFuture(empty());
        return first(pool, RELEASE, tenant, shop, revision).map(row -> snapshot(row, "snapshot"));
    }

    public Future<JsonObject> draft(String tenant, long shop, int version) {
        return first(pool, HEAD, tenant, shop).map(row -> {
            if (row == null || row.getInteger("draft_version") != version) throw conflict();
            return snapshot(row, "draft");
        });
    }

    private static void checkText(String value) {
        require(value != null && value.length() <= 120 && !value.matches("(?s).*[<>\\p{Cntrl}].*")
                && !value.matches("(?is).*\\b(?:javascript|data|vbscript)\\s*:.*"), "title", "Only plain text is allowed");
    }

    private static long positive(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed > 0 && value.equals(Long.toString(parsed))) return parsed;
        } catch (NumberFormatException ignored) { }
        throw new MallException(MallErrorCode.INVALID_ARGUMENT, "id", "Expected positive decimal id");
    }

    private static Set<Long> validate(JsonObject document) {
        require(document.getInteger("schemaVersion") == 1, "schemaVersion", "Unsupported layout version");
        Set<Long> assets = new TreeSet<>();
        JsonArray components = document.getJsonArray("components");
        require(components.size() > 0 && components.size() <= 30, "components", "Expected 1 to 30 components");
        for (int i = 0; i < components.size(); i++) {
            JsonObject component = components.getJsonObject(i);
            String type = component.getString("type");
            require(TYPES.contains(type), "type", "Unknown component");
            checkText(component.getString("title"));
            JsonArray items = component.getJsonArray("items");
            require(items.size() <= 20 && (type.equals("SEARCH") == items.isEmpty()), "items", "Invalid item count");
            for (int j = 0; j < items.size(); j++) {
                JsonObject item = items.getJsonObject(j);
                checkText(item.getString("label"));
                String target = item.getString("target");
                require(TARGETS.contains(target) && switch (type) {
                    case "NAV", "CAROUSEL" -> true;
                    case "NOTICE" -> target.equals("ARTICLE");
                    default -> target.equals(type);
                }, "target", "Invalid navigation target");
                if (target.equals("SEARCH")) require(!item.containsKey("targetId"), "targetId", "Unexpected search id");
                else positive(item.getString("targetId"));
                if (item.containsKey("assetId")) assets.add(positive(item.getString("assetId")));
                else require(!type.equals("CAROUSEL"), "assetId", "Carousel requires an image");
            }
        }
        require(assets.size() <= 60, "assetId", "At most 60 images");
        return assets;
    }

    public Future<JsonObject> save(MallScope scope, long shop, int version, JsonObject document) {
        return checked(() -> {
            Set<Long> assets = validate(document);
            String tenant = scope.tenantId();
            return pool.withTransaction(conn -> query(conn, """
                    INSERT INTO mall_layout(tenant_id,merchant_id) VALUES (?,?)
                    ON DUPLICATE KEY UPDATE merchant_id=merchant_id
                    """, tenant, shop).compose(v -> first(conn, HEAD + " FOR UPDATE", tenant, shop)).compose(row -> {
                if (row.getInteger("draft_version") != version) throw conflict();
                JsonObject images = new JsonObject();
                JsonObject draft = new JsonObject().put("version", version + 1).put("document", document).put("images", images);
                Future<Void> chain = query(conn, "DELETE FROM mall_layout_image WHERE tenant_id=? AND merchant_id=? AND revision=0",
                        tenant, shop).mapEmpty();
                for (long asset : assets) {
                    chain = chain.compose(v -> lockImage(conn, scope, shop, asset, images));
                }
                return chain.compose(v -> query(conn, """
                        UPDATE mall_layout SET draft=?,draft_version=draft_version+1 WHERE tenant_id=? AND merchant_id=?
                        """, draft.encode(), tenant, shop)).map(draft);
            }));
        });
    }

    private Future<Void> lockImage(SqlConnection conn, MallScope scope, long shop, long asset, JsonObject images) {
        return first(conn, """
                SELECT url FROM mall_media_asset WHERE tenant_id=? AND id=? AND owner_type=? AND owner_id=?
                  AND library_category IS NOT NULL AND status='ACTIVE' FOR UPDATE
                """, scope.tenantId(), asset, shop == 0 ? "ADMIN" : "MERCHANT", shop == 0 ? scope.operatorId() : shop)
                .compose(row -> {
                    if (row == null) throw new MallException(MallErrorCode.MEDIA_NOT_FOUND, "assetId", "Unknown library image");
                    images.put(Long.toString(asset), row.getString("url"));
                    return query(conn, "INSERT INTO mall_layout_image(tenant_id,merchant_id,revision,asset_id) VALUES (?,?,0,?)",
                            scope.tenantId(), shop, asset).mapEmpty();
                });
    }

    public Future<JsonObject> publish(MallScope scope, long shop, int version, int live, Integer restore) {
        String tenant = scope.tenantId();
        return pool.withTransaction(conn -> first(conn, HEAD + " FOR UPDATE", tenant, shop).compose(head -> {
            if (head == null || head.getInteger("draft_version") != version || head.getInteger("live_version") != live) {
                throw conflict();
            }
            Future<JsonObject> source = restore == null ? Future.succeededFuture(snapshot(head, "draft"))
                    : first(conn, RELEASE, tenant, shop, restore).map(row -> {
                        if (row == null) throw conflict();
                        return snapshot(row, "snapshot");
                    });
            return source.compose(snapshot -> {
                int next = live + 1;
                snapshot.put("version", next);
                return query(conn, """
                        INSERT INTO mall_layout_release(tenant_id,merchant_id,revision,snapshot,action,source_version,operator_id)
                        VALUES (?,?,?,?,?,?,?)
                        """, tenant, shop, next, snapshot.encode(), restore == null ? "PUBLISH" : "ROLLBACK",
                        restore == null ? version : restore, scope.operatorId())
                        .compose(v -> query(conn, """
                                INSERT INTO mall_layout_image(tenant_id,merchant_id,revision,asset_id)
                                SELECT tenant_id,merchant_id,?,asset_id FROM mall_layout_image
                                WHERE tenant_id=? AND merchant_id=? AND revision=?
                                """, next, tenant, shop, restore == null ? 0 : restore))
                        .compose(v -> query(conn, "UPDATE mall_layout SET live_version=? WHERE tenant_id=? AND merchant_id=?",
                                next, tenant, shop)).map(snapshot);
            });
        }));
    }
}
