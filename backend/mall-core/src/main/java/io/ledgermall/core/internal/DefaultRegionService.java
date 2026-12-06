package io.ledgermall.core.internal;

import io.ledgermall.core.internal.RegionRepository.RegionRow;
import io.ledgermall.core.model.RegionNode;
import io.ledgermall.core.service.RegionService;
import io.ledgermall.core.spi.MallCachePort;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DefaultRegionService implements RegionService {
    private static final Logger LOG = LoggerFactory.getLogger(DefaultRegionService.class);
    private static final long CACHE_TTL_SECONDS = 86_400L;

    private final Pool pool;
    private final MallCachePort cachePort;
    private final String cacheKey;
    private final RegionRepository repository = new RegionRepository();

    public DefaultRegionService(Pool pool, MallCachePort cachePort) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.cachePort = cachePort == null ? MallCachePort.NOOP : cachePort;
        this.cacheKey = this.cachePort.prefix() + "regions:tree";
    }

    @Override
    public Future<RegionTreeResult> getRegionTree() {
        return cachePort.get(cacheKey)
                .recover(err -> {
                    LOG.debug("Region cache read failed, falling back to DB: {}", err.getMessage());
                    return Future.succeededFuture(null);
                })
                .compose(cached -> {
                    if (cached != null && !cached.isBlank()) {
                        try {
                            return Future.succeededFuture(decodeCache(cached));
                        } catch (RuntimeException ignored) {
                            // Rebuild from DB if cache payload is malformed
                        }
                    }
                    return repository.listActive(pool).compose(rows -> {
                        RegionTreeResult result = buildTree(rows);
                        String encoded = encodeCache(result);
                        return cachePort.set(cacheKey, encoded, CACHE_TTL_SECONDS)
                                .recover(err -> {
                                    LOG.debug("Region cache write failed: {}", err.getMessage());
                                    return Future.succeededFuture();
                                })
                                .map(ignored -> result);
                    });
                });
    }

    public static RegionTreeResult buildTree(List<RegionRow> rows) {
        Map<Long, List<RegionRow>> byParent = new LinkedHashMap<>();
        for (RegionRow row : rows) {
            byParent.computeIfAbsent(row.parentId(), ignored -> new ArrayList<>()).add(row);
        }
        List<RegionNode> roots = buildChildren(0L, byParent);
        return new RegionTreeResult(roots, rows.size());
    }

    private static List<RegionNode> buildChildren(long parentId, Map<Long, List<RegionRow>> byParent) {
        List<RegionRow> list = byParent.get(parentId);
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        var nodes = new ArrayList<RegionNode>(list.size());
        for (RegionRow row : list) {
            nodes.add(new RegionNode(
                    row.id(), row.parentId(), row.level(), row.areaCode(), row.name(),
                    buildChildren(row.id(), byParent)));
        }
        return List.copyOf(nodes);
    }

    private static String encodeCache(RegionTreeResult result) {
        JsonArray items = new JsonArray();
        for (RegionNode node : result.items()) {
            items.add(encodeNode(node));
        }
        return new JsonObject()
                .put("totalNodes", result.totalNodes())
                .put("items", items)
                .encode();
    }

    private static JsonObject encodeNode(RegionNode node) {
        JsonArray children = new JsonArray();
        for (RegionNode child : node.children()) {
            children.add(encodeNode(child));
        }
        return new JsonObject()
                .put("id", node.id())
                .put("parentId", node.parentId())
                .put("level", node.level())
                .put("areaCode", node.areaCode())
                .put("name", node.name())
                .put("children", children);
    }

    private static RegionTreeResult decodeCache(String jsonStr) {
        JsonObject root = new JsonObject(jsonStr);
        int totalNodes = root.getInteger("totalNodes", 0);
        JsonArray arr = root.getJsonArray("items", new JsonArray());
        var nodes = new ArrayList<RegionNode>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            nodes.add(decodeNode(arr.getJsonObject(i)));
        }
        return new RegionTreeResult(List.copyOf(nodes), totalNodes);
    }

    private static RegionNode decodeNode(JsonObject obj) {
        JsonArray arr = obj.getJsonArray("children", new JsonArray());
        var children = new ArrayList<RegionNode>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            children.add(decodeNode(arr.getJsonObject(i)));
        }
        return new RegionNode(
                obj.getLong("id"),
                obj.getLong("parentId"),
                obj.getInteger("level"),
                obj.getString("areaCode", ""),
                obj.getString("name"),
                children);
    }
}
