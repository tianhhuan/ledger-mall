package io.ledgermall.core.spi;

import io.vertx.core.Future;

/**
 * Simple async key-value cache port isolated by REDIS_KEY_PREFIX.
 */
public interface MallCachePort {

    MallCachePort NOOP = new MallCachePort() {
        @Override
        public String prefix() {
            return "admin-platform:";
        }

        @Override
        public Future<String> get(String key) {
            return Future.succeededFuture(null);
        }

        @Override
        public Future<Void> set(String key, String value, long ttlSeconds) {
            return Future.succeededFuture();
        }

        @Override
        public Future<Void> delete(String key) {
            return Future.succeededFuture();
        }
    };

    /**
     * Normalized Redis key prefix ending with ':'.
     */
    String prefix();

    Future<String> get(String key);

    Future<Void> set(String key, String value, long ttlSeconds);

    default Future<Void> delete(String key) {
        return set(key, "", 1L);
    }
}
