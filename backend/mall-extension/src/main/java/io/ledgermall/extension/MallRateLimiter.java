package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Redis;
import io.vertx.redis.client.Request;
import io.vertx.redis.client.Response;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Redis Lua sliding-window rate limiter middleware for mall-extension.
 * All Redis keys are strictly prefixed with {@code REDIS_KEY_PREFIX}.
 */
public final class MallRateLimiter {
    private static final String SLIDING_WINDOW_LUA = """
            local key = KEYS[1]
            local nowMs = tonumber(ARGV[1])
            local windowMs = tonumber(ARGV[2])
            local limit = tonumber(ARGV[3])
            local member = ARGV[4]
            local minMs = nowMs - windowMs
            redis.call('ZREMRANGEBYSCORE', key, '-inf', minMs)
            local count = redis.call('ZCARD', key)
            if count >= limit then
              local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
              local retryAfterMs = windowMs
              if oldest and #oldest >= 2 then
                retryAfterMs = tonumber(oldest[2]) + windowMs - nowMs
                if retryAfterMs < 1000 then retryAfterMs = 1000 end
              end
              return {0, count, math.ceil(retryAfterMs / 1000)}
            end
            redis.call('ZADD', key, nowMs, member)
            redis.call('PEXPIRE', key, windowMs + 1000)
            return {1, count + 1, 0}
            """;

    public record RateLimitPolicy(
            String operationId,
            String label,
            int windowSeconds,
            int ipLimit,
            int accountLimit,
            String accountDimension) {
    }

    public static final class RateLimitExceededException extends RuntimeException {
        private final long retryAfterSeconds;
        private final String operationId;
        private final String dimension;

        public RateLimitExceededException(long retryAfterSeconds, String operationId, String dimension) {
            super("Rate limit exceeded for " + operationId + " (" + dimension + "), retry after "
                    + retryAfterSeconds + "s");
            this.retryAfterSeconds = Math.max(1L, retryAfterSeconds);
            this.operationId = operationId;
            this.dimension = dimension;
        }

        public long retryAfterSeconds() {
            return retryAfterSeconds;
        }

        public String operationId() {
            return operationId;
        }

        public String dimension() {
            return dimension;
        }

        public ApiException toApiException() {
            return new ApiException(429, "MALL_RATE_LIMITED", getMessage());
        }
    }

    private final Redis redis;
    private final String prefix;
    private final boolean enabled;
    private final Map<String, RateLimitPolicy> policies;
    private final AtomicLong seq = new AtomicLong();

    public MallRateLimiter(Redis redis, String rawPrefix) {
        this(redis, rawPrefix, true, defaultPolicies());
    }

    public MallRateLimiter(Redis redis, String rawPrefix, boolean enabled, Map<String, RateLimitPolicy> policies) {
        this.redis = Objects.requireNonNull(redis, "redis");
        this.prefix = normalizePrefix(rawPrefix);
        this.enabled = enabled;
        this.policies = Map.copyOf(policies == null ? defaultPolicies() : policies);
    }

    public static Map<String, RateLimitPolicy> defaultPolicies() {
        Map<String, RateLimitPolicy> map = new LinkedHashMap<>();
        put(map, new RateLimitPolicy("mallRegisterMember", "会员注册", 60, 10, 5, "mobile"));
        put(map, new RateLimitPolicy("mallLoginMember", "会员登录", 60, 20, 10, "mobile"));
        put(map, new RateLimitPolicy("mallClaimCoupon", "领取优惠券", 60, 30, 10, "memberId"));
        put(map, new RateLimitPolicy("mallPlaceSeckillOrder", "秒杀抢购下单", 60, 20, 10, "memberId"));
        put(map, new RateLimitPolicy("mallCreateOrderReview", "提交订单评价", 60, 20, 10, "memberId"));
        put(map, new RateLimitPolicy("mallPresignMedia", "媒体上传预签名", 60, 30, 15, "memberId"));
        return Map.copyOf(map);
    }

    private static void put(Map<String, RateLimitPolicy> map, RateLimitPolicy policy) {
        map.put(policy.operationId(), policy);
    }

    static String normalizePrefix(String rawPrefix) {
        String p = (rawPrefix == null || rawPrefix.isBlank()) ? "admin-platform:" : rawPrefix.strip();
        return p.endsWith(":") ? p : p + ":";
    }

    public String prefix() {
        return prefix;
    }

    public boolean enabled() {
        return enabled;
    }

    public List<RateLimitPolicy> policies() {
        return List.copyOf(policies.values());
    }

    public String statsKey() {
        return prefix + "mall:risk:stats";
    }

    public String ipKey(String operationId, String ip) {
        return prefix + "mall:rl:ip:" + operationId + ":" + ip;
    }

    public String accountKey(String operationId, String accountKey) {
        return prefix + "mall:rl:acct:" + operationId + ":" + accountKey;
    }

    public Future<Void> checkAndConsume(String operationId, String clientIp, String accountId) {
        if (!enabled) {
            return Future.succeededFuture();
        }
        RateLimitPolicy policy = policies.get(operationId);
        if (policy == null) {
            return Future.succeededFuture();
        }
        String normalizedIp = (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.strip();
        Future<Void> ipCheck = checkWindow(
                ipKey(operationId, normalizedIp), policy.windowSeconds(), policy.ipLimit(),
                operationId, "IP");
        if (accountId == null || accountId.isBlank()) {
            return ipCheck;
        }
        String normalizedAcct = accountId.strip();
        return ipCheck.compose(ignored -> checkWindow(
                accountKey(operationId, normalizedAcct), policy.windowSeconds(), policy.accountLimit(),
                operationId, policy.accountDimension()));
    }

    public Future<Void> checkWindow(String redisKey, int windowSeconds, int limit,
                                    String operationId, String dimension) {
        long nowMs = System.currentTimeMillis();
        long windowMs = Math.max(1L, windowSeconds) * 1000L;
        String member = nowMs + ":" + seq.incrementAndGet();
        return redis.send(Request.cmd(Command.EVAL)
                        .arg(SLIDING_WINDOW_LUA)
                        .arg("1")
                        .arg(redisKey)
                        .arg(Long.toString(nowMs))
                        .arg(Long.toString(windowMs))
                        .arg(Integer.toString(Math.max(1, limit)))
                        .arg(member))
                .timeout(3, TimeUnit.SECONDS)
                .compose(resp -> {
                    long allowed = resp == null || resp.size() == 0 ? 1L : resp.get(0).toLong();
                    if (allowed == 1L) {
                        return Future.succeededFuture();
                    }
                    long retryAfter = resp != null && resp.size() >= 3 ? resp.get(2).toLong() : windowSeconds;
                    return recordRateLimitBlock(operationId)
                            .recover(ignored -> Future.succeededFuture())
                            .compose(ignored -> Future.failedFuture(
                                    new RateLimitExceededException(retryAfter, operationId, dimension)));
                });
    }

    private Future<Void> recordRateLimitBlock(String operationId) {
        return redis.send(Request.cmd(Command.HINCRBY)
                        .arg(statsKey())
                        .arg("rate_limit_blocked:" + operationId)
                        .arg("1"))
                .timeout(2, TimeUnit.SECONDS)
                .mapEmpty();
    }

    public JsonArray policiesJson() {
        JsonArray arr = new JsonArray();
        for (RateLimitPolicy p : policies.values()) {
            arr.add(new JsonObject()
                    .put("operationId", p.operationId())
                    .put("label", p.label())
                    .put("windowSeconds", p.windowSeconds())
                    .put("ipLimit", p.ipLimit())
                    .put("accountLimit", p.accountLimit())
                    .put("accountDimension", p.accountDimension()));
        }
        return arr;
    }

    static long toLong(Response r, int idx, long fallback) {
        return r != null && r.size() > idx && r.get(idx) != null ? r.get(idx).toLong() : fallback;
    }
}
