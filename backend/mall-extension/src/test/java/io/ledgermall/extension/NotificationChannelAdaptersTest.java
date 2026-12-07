package io.ledgermall.extension;

import static org.junit.jupiter.api.Assertions.*;

import io.ledgermall.core.internal.NotificationTemplateRenderer;
import io.ledgermall.core.spi.NotificationChannelSender.NotificationDispatchCommand;
import io.ledgermall.core.spi.NotificationDeliveryException;
import io.ledgermall.extension.NotificationChannelConfigLoader.EmailConfig;
import io.ledgermall.extension.NotificationChannelConfigLoader.SmsConfig;
import io.ledgermall.extension.NotificationChannelConfigLoader.WebhookConfig;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.json.JsonObject;
import io.vertx.core.net.NetServer;
import io.vertx.sqlclient.Pool;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class NotificationChannelAdaptersTest {

    private static Pool dummyPool() {
        return (Pool) Proxy.newProxyInstance(
                Pool.class.getClassLoader(),
                new Class<?>[]{Pool.class},
                (proxy, method, args) -> {
                    throw new UnsupportedOperationException("Unexpected pool call in unit test");
                });
    }

    @Test
    void loadsSecretsFromReadOnlyFilesAndMasksSensitiveValues(@TempDir Path tempDir) throws Exception {
        Path smsSecretFile = tempDir.resolve("sms.secret");
        Path webhookUrlFile = tempDir.resolve("webhook.url");
        Files.writeString(smsSecretFile, "super-secret-sms-key\n");
        Files.writeString(webhookUrlFile, "https://oapi.dingtalk.com/robot/send?access_token=secret_token_123\n");

        Map<String, String> env = Map.of(
                "APP_MODULE_MALL_SMS_PROVIDER", "HTTP",
                "APP_MODULE_MALL_SMS_ENDPOINT", "https://sms.example.com/send?token=abc",
                "APP_MODULE_MALL_SMS_ACCESS_KEY_ID", "ak_123",
                "APP_MODULE_MALL_SMS_ACCESS_KEY_SECRET_PATH", smsSecretFile.toString(),
                "APP_MODULE_MALL_WEBHOOK_PROVIDER", "DINGTALK",
                "APP_MODULE_MALL_WEBHOOK_URL_PATH", webhookUrlFile.toString());

        var cfg = NotificationChannelConfigLoader.load(env::get);
        assertEquals("super-secret-sms-key", cfg.sms().accessKeySecret());
        assertEquals("https://oapi.dingtalk.com/robot/send?access_token=secret_token_123", cfg.webhook().webhookUrl());
        assertEquals("https://sms.example.com/***", NotificationChannelConfigLoader.maskEndpoint(cfg.sms().endpoint()));
        assertEquals("https://oapi.dingtalk.com/***",
                NotificationChannelConfigLoader.maskEndpoint(cfg.webhook().webhookUrl()));
        assertFalse(NotificationChannelConfigLoader.maskEndpoint(cfg.webhook().webhookUrl()).contains("secret_token"));
        assertEquals("138****8000", NotificationChannelConfigLoader.maskPhone("13800138000"));
        assertEquals("o***@example.com", NotificationChannelConfigLoader.maskEmail("ops@example.com"));
    }

    @Test
    void rendersPlaceholdersAndYuanAliases() {
        var cmd = new NotificationDispatchCommand(
                "default", "mall", 42L, "ORDER_PAID", "PAY-1001",
                "Title", "Content",
                new JsonObject().put("orderNo", "ORD-99").put("payAmountCents", 12345L),
                "IDEM-1");
        String rendered = NotificationTemplateRenderer.render(
                "订单 {{orderNo}}（单号 {{bizNo}}）已支付 ¥{{amountYuan}}", cmd, Map.of());
        assertEquals("订单 ORD-99（单号 PAY-1001）已支付 ¥123.45", rendered);
    }

    @Test
    void smsAndWebhookAdaptersHandleSuccessAnd5xxIsolation() throws Exception {
        Vertx vertx = Vertx.vertx();
        try {
            AtomicInteger statusCode = new AtomicInteger(200);
            AtomicReference<String> lastPath = new AtomicReference<>();
            AtomicReference<String> lastSig = new AtomicReference<>();
            HttpServer server = vertx.createHttpServer()
                    .requestHandler(req -> {
                        lastPath.set(req.uri());
                        lastSig.set(req.getHeader("X-LedgerMall-Signature"));
                        req.bodyHandler(buf -> req.response().setStatusCode(statusCode.get()).end("ok"));
                    })
                    .listen(0, "127.0.0.1")
                    .toCompletionStage()
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
            String baseUrl = "http://127.0.0.1:" + server.actualPort() + "/hook";

            var smsSender = new SmsNotificationSender(vertx, dummyPool(),
                    new SmsConfig("HTTP", baseUrl, "ak", "sk", "LedgerMall", 2000));
            var cmd = new NotificationDispatchCommand(
                    "default", "mall", 1L, "ORDER_PAID", "ORD1",
                    "Paid", "Order paid",
                    new JsonObject().put("phone", "13800138000"),
                    "IDEM-SMS-1");
            smsSender.send(cmd).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);

            statusCode.set(503);
            var err = assertThrows(Exception.class, () ->
                    smsSender.send(cmd).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertInstanceOf(NotificationDeliveryException.class, err.getCause());
            NotificationDeliveryException nde = (NotificationDeliveryException) err.getCause();
            assertEquals("HTTP_503", nde.errorCode());
            assertTrue(nde.retryable());

            statusCode.set(200);
            var webhookSender = new WebhookNotificationSender(vertx,
                    new WebhookConfig("GENERIC", baseUrl, "wh-secret", 2000));
            webhookSender.send(cmd).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertNotNull(lastSig.get());
            assertFalse(lastSig.get().isBlank());

            var dingSender = new WebhookNotificationSender(vertx,
                    new WebhookConfig("DINGTALK", baseUrl, "dt-secret", 2000));
            dingSender.send(cmd).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(lastPath.get().contains("sign="));

            server.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void emailSmtpAdapterSendsAsyncOverNetClient() throws Exception {
        Vertx vertx = Vertx.vertx();
        try {
            StringBuilder transcript = new StringBuilder();
            NetServer smtpServer = vertx.createNetServer()
                    .connectHandler(socket -> {
                        socket.write("220 mock-smtp ready\r\n");
                        StringBuilder lineBuf = new StringBuilder();
                        final boolean[] inData = {false};
                        socket.handler(buf -> {
                            lineBuf.append(buf.toString());
                            int idx;
                            while ((idx = lineBuf.indexOf("\r\n")) >= 0) {
                                String line = lineBuf.substring(0, idx);
                                lineBuf.delete(0, idx + 2);
                                transcript.append(line).append('\n');
                                if (inData[0]) {
                                    if (".".equals(line)) {
                                        inData[0] = false;
                                        socket.write("250 OK\r\n");
                                    }
                                } else if (line.startsWith("EHLO") || line.startsWith("MAIL FROM")
                                        || line.startsWith("RCPT TO")) {
                                    socket.write("250 OK\r\n");
                                } else if (line.startsWith("AUTH PLAIN")) {
                                    socket.write("235 Auth OK\r\n");
                                } else if (line.equals("DATA")) {
                                    inData[0] = true;
                                    socket.write("354 End data with <CR><LF>.<CR><LF>\r\n");
                                } else if (line.equals("QUIT")) {
                                    socket.write("221 Bye\r\n");
                                }
                            }
                        });
                    })
                    .listen(0, "127.0.0.1")
                    .toCompletionStage()
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);

            var sender = new EmailNotificationSender(vertx, new EmailConfig(
                    "SMTP", "127.0.0.1", smtpServer.actualPort(), "user", "pass", "noreply@ledgermall.local", 2000));
            var cmd = new NotificationDispatchCommand(
                    "default", "admin", 1L, "LEDGER_RECONCILE_ALERT", "REC-1",
                    "对账告警", "发现差异",
                    new JsonObject().put("email", "ops@example.com"),
                    "IDEM-EMAIL-1");
            sender.send(cmd).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(transcript.toString().contains("RCPT TO:<ops@example.com>"));
            assertTrue(transcript.toString().contains("AUTH PLAIN"));

            smtpServer.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }
}
