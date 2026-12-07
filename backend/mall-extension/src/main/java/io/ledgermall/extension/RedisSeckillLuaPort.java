package io.ledgermall.extension;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.spi.SeckillLuaPort;
import io.vertx.core.Future;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Redis;
import io.vertx.redis.client.Request;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Redis Lua atomic stock &amp; per-user quota implementation of {@link SeckillLuaPort}.
 * All Redis keys are strictly prefixed with {@code REDIS_KEY_PREFIX}.
 */
public final class RedisSeckillLuaPort implements SeckillLuaPort {
    private static final String RESERVE_LUA = """
            local qty = tonumber(ARGV[1])
            local onceLimit = tonumber(ARGV[2])
            local userTotalLimit = tonumber(ARGV[3])
            local ttl = tonumber(ARGV[4])
            if qty == nil or qty <= 0 then return -1 end
            if qty > onceLimit then return -2 end
            local stockRaw = redis.call('GET', KEYS[1])
            if not stockRaw then return -5 end
            local stock = tonumber(stockRaw)
            local bought = tonumber(redis.call('GET', KEYS[2]) or '0')
            if bought + qty > userTotalLimit then return -3 end
            if stock < qty then return -4 end
            redis.call('DECRBY', KEYS[1], qty)
            local newBought = redis.call('INCRBY', KEYS[2], qty)
            if ttl and ttl > 0 then
              redis.call('EXPIRE', KEYS[2], ttl)
            end
            return newBought
            """;

    private static final String RELEASE_LUA = """
            if redis.call('EXISTS', KEYS[3]) == 1 then return 0 end
            local qty = tonumber(ARGV[1])
            if qty == nil or qty <= 0 then return -1 end
            if redis.call('EXISTS', KEYS[1]) == 1 then
              redis.call('INCRBY', KEYS[1], qty)
            end
            local bought = tonumber(redis.call('GET', KEYS[2]) or '0')
            local nextBought = bought - qty
            if nextBought <= 0 then
              redis.call('DEL', KEYS[2])
            else
              redis.call('SET', KEYS[2], tostring(nextBought))
            end
            redis.call('SET', KEYS[3], '1', 'EX', tonumber(ARGV[2]) or 604800)
            return 1
            """;

    private final Redis redis;
    private final String prefix;

    public RedisSeckillLuaPort(Redis redis, String rawPrefix) {
        this.redis = Objects.requireNonNull(redis, "redis");
        String p = (rawPrefix == null || rawPrefix.isBlank()) ? "admin-platform:" : rawPrefix.strip();
        this.prefix = p.endsWith(":") ? p : p + ":";
    }

    public String prefix() {
        return prefix;
    }

    public String stockKey(String tenantId, long activityId, long skuId) {
        return prefix + "mall:seckill:stock:" + tenantId + ":" + activityId + ":" + skuId;
    }

    public String userBoughtKey(String tenantId, long activityId, long skuId, long memberId) {
        return prefix + "mall:seckill:user:" + tenantId + ":" + activityId + ":" + skuId + ":" + memberId;
    }

    public String releasedKey(String tenantId, String payOrderNo, long skuId) {
        return prefix + "mall:seckill:released:" + tenantId + ":" + payOrderNo + ":" + skuId;
    }

    @Override
    public Future<Void> warmStock(String tenantId, long activityId, long skuId, int stock, long ttlSeconds) {
        long ttl = Math.max(60L, ttlSeconds);
        return redis.send(Request.cmd(Command.SET)
                        .arg(stockKey(tenantId, activityId, skuId))
                        .arg(Integer.toString(Math.max(0, stock)))
                        .arg("EX")
                        .arg(Long.toString(ttl)))
                .timeout(3, TimeUnit.SECONDS)
                .mapEmpty();
    }

    @Override
    public Future<Boolean> warmStockIfAbsent(String tenantId, long activityId, long skuId,
                                             int stock, long ttlSeconds) {
        long ttl = Math.max(60L, ttlSeconds);
        return redis.send(Request.cmd(Command.SET)
                        .arg(stockKey(tenantId, activityId, skuId))
                        .arg(Integer.toString(Math.max(0, stock)))
                        .arg("EX")
                        .arg(Long.toString(ttl))
                        .arg("NX"))
                .timeout(3, TimeUnit.SECONDS)
                .map(resp -> resp != null);
    }

    @Override
    public Future<Long> reserve(String tenantId, long activityId, long skuId, long memberId,
                                int quantity, int onceLimit, int userTotalLimit, long ttlSeconds) {
        long ttl = Math.max(60L, ttlSeconds);
        return redis.send(Request.cmd(Command.EVAL)
                        .arg(RESERVE_LUA)
                        .arg("2")
                        .arg(stockKey(tenantId, activityId, skuId))
                        .arg(userBoughtKey(tenantId, activityId, skuId, memberId))
                        .arg(Integer.toString(quantity))
                        .arg(Integer.toString(onceLimit))
                        .arg(Integer.toString(userTotalLimit))
                        .arg(Long.toString(ttl)))
                .timeout(3, TimeUnit.SECONDS)
                .compose(resp -> {
                    long code = resp == null ? -1L : resp.toLong();
                    return switch ((int) code) {
                        case -1 -> Future.failedFuture(new MallException(
                                MallErrorCode.INVALID_ARGUMENT, "quantity", "Invalid seckill quantity"));
                        case -2 -> Future.failedFuture(new MallException(
                                MallErrorCode.SECKILL_ONCE_LIMIT_EXCEEDED, "quantity",
                                "Quantity " + quantity + " exceeds single-order limit " + onceLimit));
                        case -3 -> Future.failedFuture(new MallException(
                                MallErrorCode.SECKILL_USER_LIMIT_EXCEEDED, "quantity",
                                "User cumulative seckill quantity exceeds limit " + userTotalLimit));
                        case -4 -> Future.failedFuture(new MallException(
                                MallErrorCode.SECKILL_OUT_OF_STOCK, "skuId",
                                "Seckill stock insufficient for sku " + skuId));
                        default -> Future.succeededFuture(code);
                    };
                });
    }

    @Override
    public Future<Void> release(String tenantId, String payOrderNo, long activityId, long skuId,
                                long memberId, int quantity, long ttlSeconds) {
        long ttl = Math.max(3600L, ttlSeconds);
        return redis.send(Request.cmd(Command.EVAL)
                        .arg(RELEASE_LUA)
                        .arg("3")
                        .arg(stockKey(tenantId, activityId, skuId))
                        .arg(userBoughtKey(tenantId, activityId, skuId, memberId))
                        .arg(releasedKey(tenantId, payOrderNo, skuId))
                        .arg(Integer.toString(quantity))
                        .arg(Long.toString(ttl)))
                .timeout(3, TimeUnit.SECONDS)
                .mapEmpty();
    }
}
