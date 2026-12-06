package io.ledgermall.core.service;

import io.ledgermall.core.internal.DefaultRegionService;
import io.ledgermall.core.model.RegionNode;
import io.ledgermall.core.spi.MallCachePort;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;

public interface RegionService {

    record RegionTreeResult(List<RegionNode> items, int totalNodes) {}

    static RegionService create(Pool pool, MallCachePort cachePort) {
        return new DefaultRegionService(pool, cachePort);
    }

    Future<RegionTreeResult> getRegionTree();
}
