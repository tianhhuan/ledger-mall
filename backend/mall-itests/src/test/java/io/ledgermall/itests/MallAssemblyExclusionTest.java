package io.ledgermall.itests;

import io.adminplatform.bootstrap.PlatformApplication;
import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.runtime.AppConfig;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.b2b2c.MerchantRealmAuthenticator;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.extension.MallExtension;
import io.ledgermall.extension.MallRealmAuthenticator;
import io.vertx.core.Vertx;
import io.vertx.redis.client.Redis;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class MallAssemblyExclusionTest {
    private static final String BASE_SECRET = "base-platform-jwt-secret-32-bytes-min";
    private static final String MALL_SECRET = "mall-member-jwt-secret-32-bytes-min";

    @Test
    void assemblingBothB2cAndB2b2cFailsFastOnExclusiveService() {
        AppConfig config = baseConfig(MALL_SECRET, true);
        ExecutionException err = assertThrows(ExecutionException.class, () ->
                PlatformApplication.start(config, List.of(
                                new LedgerAdminExtension(), new MallB2cExtension(),
                                new MallB2b2cExtension(), new MallExtension()))
                        .toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, err.getCause());
        assertTrue(err.getCause().getMessage().contains("Exclusive extension service already registered"));
    }

    @Test
    void assemblingMallWithoutStrategyProviderFailsFastOnRequireService() {
        AppConfig config = baseConfig(MALL_SECRET, true);
        ExecutionException err = assertThrows(ExecutionException.class, () ->
                PlatformApplication.start(config, List.of(new LedgerAdminExtension(), new MallExtension()))
                        .toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, err.getCause());
        assertTrue(err.getCause().getMessage().contains("Required extension service is missing"));
    }

    @Test
    void assemblingMallWithoutLedgerExtensionFailsFastOnDependency() {
        AppConfig config = baseConfig(MALL_SECRET, false);
        IllegalStateException err = assertThrows(IllegalStateException.class, () ->
                PlatformApplication.start(config, List.of(
                        new LedgerAdminExtension(), new MallB2cExtension(), new MallExtension())));
        assertTrue(err.getMessage().contains("requires enabled module 'ledger'"));
    }

    @Test
    void mallAuthenticatorRejectsShortOrSharedJwtSecret() throws Exception {
        Vertx vertx = Vertx.vertx();
        Redis redis = Redis.createClient(vertx, "redis://127.0.0.1:6379/15");
        try {
            assertThrows(IllegalArgumentException.class,
                    () -> new MallRealmAuthenticator(redis, "test:", "short-secret", BASE_SECRET));
            assertThrows(IllegalArgumentException.class,
                    () -> new MallRealmAuthenticator(redis, "test:", BASE_SECRET, BASE_SECRET));
            var ok = new MallRealmAuthenticator(redis, "test:", MALL_SECRET, BASE_SECRET);
            assertEquals("mallBearerAuth", ok.scheme());

            String merchantSecret = "merchant-portal-jwt-secret-32-bytes";
            assertThrows(IllegalArgumentException.class,
                    () -> new MerchantRealmAuthenticator(redis, "test:", "short", BASE_SECRET, MALL_SECRET));
            assertThrows(IllegalArgumentException.class,
                    () -> new MerchantRealmAuthenticator(redis, "test:", BASE_SECRET, BASE_SECRET, MALL_SECRET));
            assertThrows(IllegalArgumentException.class,
                    () -> new MerchantRealmAuthenticator(redis, "test:", MALL_SECRET, BASE_SECRET, MALL_SECRET));
            var merchantOk = new MerchantRealmAuthenticator(redis, "test:", merchantSecret, BASE_SECRET, MALL_SECRET);
            assertEquals("merchantBearerAuth", merchantOk.scheme());
        } finally {
            redis.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    private static AppConfig baseConfig(String mallSecret, boolean ledgerEnabled) {
        return AppConfig.from(Map.of(
                "MYSQL_HOST", "127.0.0.1",
                "MYSQL_DATABASE", "unused",
                "MYSQL_USER", "unused",
                "MYSQL_PASSWORD", "unused",
                "REDIS_URL", "redis://127.0.0.1:6379/15",
                "APP_JWT_SECRET", BASE_SECRET,
                "APP_MODULE_MALL_JWT_SECRET", mallSecret,
                "APP_LEDGER_EXTENSION_ENABLED", Boolean.toString(ledgerEnabled)));
    }
}
