package io.ledgermall.extension;

import io.ledgermall.core.spi.MallCachePort;
import io.vertx.core.Future;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Redis;
import io.vertx.redis.client.Request;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

final class RedisMallCachePort implements MallCachePort {
    private final Redis redis;
    private final String prefix;

    RedisMallCachePort(Redis redis, String rawPrefix) {
        this.redis = Objects.requireNonNull(redis, "redis");
        String p = (rawPrefix == null || rawPrefix.isBlank()) ? "admin-platform:" : rawPrefix.strip();
        this.prefix = p.endsWith(":") ? p : p + ":";
    }

    @Override
    public String prefix() {
        return prefix;
    }

    @Override
    public Future<String> get(String key) {
        return redis.send(Request.cmd(Command.GET).arg(key))
                .timeout(3, TimeUnit.SECONDS)
                .map(resp -> resp == null ? null : resp.toString());
    }

    @Override
    public Future<Void> set(String key, String value, long ttlSeconds) {
        long ttl = Math.max(1L, ttlSeconds);
        return redis.send(Request.cmd(Command.SET).arg(key).arg(value).arg("EX").arg(Long.toString(ttl)))
                .timeout(3, TimeUnit.SECONDS)
                .mapEmpty();
    }

    @Override
    public Future<Void> delete(String key) {
        return redis.send(Request.cmd(Command.DEL).arg(key))
                .timeout(3, TimeUnit.SECONDS)
                .mapEmpty();
    }
}
