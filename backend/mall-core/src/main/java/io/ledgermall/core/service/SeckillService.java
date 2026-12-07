package io.ledgermall.core.service;

import io.ledgermall.core.command.PlaceOrderCommand;
import io.ledgermall.core.internal.DefaultSeckillService;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PlaceOrderResult;
import io.ledgermall.core.model.SeckillActivity;
import io.ledgermall.core.model.SeckillActivityDetail;
import io.ledgermall.core.model.SeckillActivityStatus;
import io.ledgermall.core.model.SeckillItem;
import io.ledgermall.core.model.SeckillItemStatus;
import io.ledgermall.core.spi.MallMetricsPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.SeckillLuaPort;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.time.Instant;
import java.util.List;

/**
 * Seckill marketing activity configuration and atomic rush-order service.
 */
public interface SeckillService {

    Future<PageResult<SeckillActivity>> listAdminActivities(MallScope scope, Long merchantId,
                                                            SeckillActivityStatus status, int page, int pageSize);

    Future<SeckillActivityDetail> createActivity(MallScope scope, Long merchantId, String title,
                                                 Instant startAt, Instant endAt, SeckillActivityStatus status);

    Future<SeckillActivityDetail> updateActivity(MallScope scope, long activityId, String title,
                                                 Instant startAt, Instant endAt, SeckillActivityStatus status,
                                                 long version);

    Future<SeckillItem> upsertItem(MallScope scope, long activityId, long skuId, long seckillPriceCents,
                                   int totalStock, int onceLimit, int userTotalLimit, int sortOrder,
                                   SeckillItemStatus status);

    Future<List<SeckillActivityDetail>> listStoreActivities(MallScope scope);

    Future<SeckillActivityDetail> getStoreActivity(MallScope scope, long activityId);

    Future<PlaceOrderResult> placeSeckillOrder(MallScope scope, long memberId, long activityId,
                                               long skuId, int quantity, PlaceOrderCommand baseCommand);

    static SeckillService create(Pool pool, MerchantScopePolicy scopePolicy,
                                 SeckillLuaPort luaPort, OrderService orderService) {
        return create(pool, scopePolicy, luaPort, orderService, MallMetricsPort.NOOP);
    }

    static SeckillService create(Pool pool, MerchantScopePolicy scopePolicy,
                                 SeckillLuaPort luaPort, OrderService orderService,
                                 MallMetricsPort metricsPort) {
        return new DefaultSeckillService(pool, scopePolicy, luaPort, orderService, metricsPort);
    }
}
