package io.ledgermall.core.spi;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.vertx.core.Future;

/**
 * SPI for atomic Redis Lua seckill stock &amp; per-user quota control.
 * All Redis keys MUST be prefixed with {@code REDIS_KEY_PREFIX}.
 */
public interface SeckillLuaPort {

    SeckillLuaPort NOOP = new SeckillLuaPort() {
        @Override
        public Future<Void> warmStock(String tenantId, long activityId, long skuId, int stock, long ttlSeconds) {
            return Future.succeededFuture();
        }

        @Override
        public Future<Boolean> warmStockIfAbsent(String tenantId, long activityId, long skuId,
                                                 int stock, long ttlSeconds) {
            return Future.succeededFuture(false);
        }

        @Override
        public Future<Long> reserve(String tenantId, long activityId, long skuId, long memberId,
                                    int quantity, int onceLimit, int userTotalLimit, long ttlSeconds) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.SECKILL_NOT_ACTIVE, "seckillActivityId",
                    "Redis seckill executor is not configured"));
        }

        @Override
        public Future<Void> release(String tenantId, String payOrderNo, long activityId, long skuId,
                                    long memberId, int quantity, long ttlSeconds) {
            return Future.succeededFuture();
        }
    };

    Future<Void> warmStock(String tenantId, long activityId, long skuId, int stock, long ttlSeconds);

    Future<Boolean> warmStockIfAbsent(String tenantId, long activityId, long skuId, int stock, long ttlSeconds);

    Future<Long> reserve(String tenantId, long activityId, long skuId, long memberId,
                         int quantity, int onceLimit, int userTotalLimit, long ttlSeconds);

    Future<Void> release(String tenantId, String payOrderNo, long activityId, long skuId,
                         long memberId, int quantity, long ttlSeconds);
}
