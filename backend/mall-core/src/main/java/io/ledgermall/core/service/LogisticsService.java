package io.ledgermall.core.service;

import io.ledgermall.core.internal.DefaultLogisticsService;
import io.ledgermall.core.model.LogisticsTrackingResult;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.LogisticsTrackingPort;
import io.ledgermall.core.spi.MallCachePort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;

public interface LogisticsService {

    static LogisticsService create(Pool pool,
                                   MerchantScopePolicy scopePolicy,
                                   LogisticsTrackingPort trackingPort,
                                   MallCachePort cachePort,
                                   long cacheTtlSeconds) {
        return new DefaultLogisticsService(pool, scopePolicy, trackingPort, cachePort, cacheTtlSeconds);
    }

    Future<LogisticsTrackingResult> getMemberShipmentTracks(MallScope scope, long memberId,
                                                            String orderNo, String shipmentNo, boolean refresh);

    Future<LogisticsTrackingResult> getAdminShipmentTracks(MallScope scope, String orderNo,
                                                           String shipmentNo, boolean refresh);
}
