package io.ledgermall.app.b2b2c;

import io.adminplatform.bootstrap.PlatformApplication;
import io.adminplatform.runtime.AppConfig;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Thin launcher for the B2B2C multi-merchant mall assembly.
 */
public final class MallB2b2cApplication {
    private static final Logger LOG = LoggerFactory.getLogger(MallB2b2cApplication.class);

    private MallB2b2cApplication() {}

    public static void main(String[] args) throws Exception {
        var running = PlatformApplication.start(AppConfig.load())
                .toCompletionStage()
                .toCompletableFuture()
                .get(30, TimeUnit.SECONDS);
        Runtime.getRuntime().addShutdownHook(Thread.ofPlatform().name("mall-b2b2c-shutdown").unstarted(() -> {
            try {
                running.close().toCompletionStage().toCompletableFuture().get(15, TimeUnit.SECONDS);
            } catch (Exception failure) {
                LOG.error("Shutdown failed", failure);
            }
        }));
    }
}
