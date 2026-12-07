package io.ledgermall.itests;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

import io.adminplatform.api.OutboxEvent;
import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.core.internal.DefaultInAppNotificationChannelSender;
import io.ledgermall.core.service.NotificationTemplateService;
import io.ledgermall.extension.EmailNotificationSender;
import io.ledgermall.extension.MallExtension;
import io.ledgermall.extension.MallNotificationOutboxHandler;
import io.ledgermall.extension.NotificationChannelConfigLoader.EmailConfig;
import io.ledgermall.extension.NotificationChannelConfigLoader.SmsConfig;
import io.ledgermall.extension.NotificationChannelConfigLoader.WebhookConfig;
import io.ledgermall.extension.SmsNotificationSender;
import io.ledgermall.extension.WebhookNotificationSender;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Tuple;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Real MySQL 8.4 + Redis 7.4 integration tests for Phase C2 Multi-Channel Notification Delivery:
 * 1) Parallel multi-channel dispatch (IN_APP + SMS + WEBHOOK) with template rendering.
 * 2) Single-channel failure isolation (WEBHOOK 503 marks FAILED with backoff retry, never blocks IN_APP or SMS).
 * 3) Manual retry & Admin HTTP contract endpoints with strict secret masking.
 */
final class MallNotificationChannelRealDbTest {

    private static final String PAYMENT_SECRET = "it-mall-c2-payment-hmac-secret-32b";
    private static final String CRYPTO_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    private static final String WEBHOOK_SECRET_TOKEN = "super_secret_token_must_never_leak";

    private static final Contract CONTRACT_A = Contract.load(List.of("META-INF/contracts/mall-core.json"));
    private static final Map<String, Contract.Operation> OPS_A = CONTRACT_A.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Test
    void multiChannelParallelDispatchFailureIsolationRetryAndSecretMasking(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");

        Vertx vertx = Vertx.vertx();
        AtomicInteger webhookStatus = new AtomicInteger(503);
        HttpServer mockWebhookServer = vertx.createHttpServer()
                .requestHandler(req -> req.bodyHandler(buf ->
                        req.response().setStatusCode(webhookStatus.get()).end("status=" + webhookStatus.get())))
                .listen(0, "127.0.0.1")
                .toCompletionStage()
                .toCompletableFuture()
                .get(10, TimeUnit.SECONDS);

        Path webhookUrlFile = tempDir.resolve("webhook.url");
        Files.writeString(webhookUrlFile,
                "http://127.0.0.1:" + mockWebhookServer.actualPort() + "/robot/send?access_token=" + WEBHOOK_SECRET_TOKEN);

        try (var env = new TestEnvironment(tempDir.resolve("c2-notif"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2c", b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            String redisPrefix = "it_c2_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + ":";
            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_JWT_SECRET", "it-mall-c2-member-jwt-secret-32b!");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET);
            settings.put("CRYPTO_MASTER_KEY", CRYPTO_KEY);
            settings.put("APP_MODULE_MALL_LEDGER_CODE", "mall-default");
            settings.put("APP_MODULE_MALL_WEBHOOK_PROVIDER", "GENERIC");
            settings.put("APP_MODULE_MALL_WEBHOOK_URL_PATH", webhookUrlFile.toString());
            settings.put("APP_MODULE_MALL_WEBHOOK_SECRET", "hmac-secret-never-return");
            settings.put("APP_MODULE_MALL_NOTIFICATION_RETRY_ENABLED", "false");
            settings.put("REDIS_KEY_PREFIX", redisPrefix);

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallExtension(), new MallB2cExtension())));
            String baseUrl = "http://127.0.0.1:" + env.port;

            HttpResponse<String> loginRes = post(
                    baseUrl,
                    "/api/v1/auth/login",
                    null,
                    new JsonObject().put("username", "admin").put("password", env.seedPassword));
            assertEquals(201, loginRes.statusCode(), "Admin login failed: " + loginRes.body());
            String adminToken = new JsonObject(loginRes.body()).getString("accessToken");

            // 1. Verify channels status endpoint masks secret token
            HttpResponse<String> channelsRes = get(baseUrl, "/api/v1/mall/admin/notifications/channels", adminToken);
            assertEquals(200, channelsRes.statusCode());
            assertFalse(channelsRes.body().contains(WEBHOOK_SECRET_TOKEN), "Secret token must never be exposed");
            assertFalse(channelsRes.body().contains("hmac-secret-never-return"), "HMAC secret must never be exposed");
            JsonArray channelItems = unwrap(channelsRes).getJsonArray("items");
            assertEquals(4, channelItems.size());

            // 2. Verify seeded templates exist and enable SMS + WEBHOOK for LEDGER_RECONCILE_ALERT
            HttpResponse<String> listTplRes = get(
                    baseUrl, "/api/v1/mall/admin/notifications/templates?eventType=LEDGER_RECONCILE_ALERT", adminToken);
            assertEquals(200, listTplRes.statusCode());
            assertTrue(unwrap(listTplRes).getJsonArray("items").size() >= 2);

            HttpResponse<String> upsertWebhookTpl = put(
                    baseUrl,
                    "/api/v1/mall/admin/notifications/templates/LEDGER_RECONCILE_ALERT/WEBHOOK",
                    adminToken,
                    new JsonObject()
                            .put("enabled", true)
                            .put("titleTemplate", "对账差异告警 - {{runNo}}")
                            .put("contentTemplate", "账本 {{ledgerCode}} 发现 {{discrepancyCount}} 项差异")
                            .put("webhookTarget", "GENERIC"));
            assertEquals(200, upsertWebhookTpl.statusCode());
            assertTrue(unwrap(upsertWebhookTpl).getBoolean("enabled"));

            HttpResponse<String> upsertSmsTpl = put(
                    baseUrl,
                    "/api/v1/mall/admin/notifications/templates/LEDGER_RECONCILE_ALERT/SMS",
                    adminToken,
                    new JsonObject()
                            .put("enabled", true)
                            .put("titleTemplate", "对账告警")
                            .put("contentTemplate", "批次 {{runNo}} 发现 {{discrepancyCount}} 项差异")
                            .put("smsTemplateCode", "SMS_RECONCILE_ALERT")
                            .put("signName", "LedgerMall"));
            assertEquals(200, upsertSmsTpl.statusCode());

            // 3. Dispatch outbox event while WEBHOOK returns 503 -> IN_APP & SMS must succeed, WEBHOOK must record FAILED
            var templateService = NotificationTemplateService.create(env.setup);
            var handler = new MallNotificationOutboxHandler(
                    env.setup,
                    List.of(
                            new DefaultInAppNotificationChannelSender(env.setup),
                            new SmsNotificationSender(vertx, env.setup,
                                    new SmsConfig("MOCK", null, null, null, "LedgerMall", 2000)),
                            new EmailNotificationSender(vertx,
                                    new EmailConfig("MOCK", null, 587, null, null, "noreply@ledgermall.local", 2000)),
                            new WebhookNotificationSender(vertx,
                                    new WebhookConfig("GENERIC", Files.readString(webhookUrlFile).trim(), "hmac-secret-never-return", 2000))),
                    templateService);

            String runNo = "REC-C2-001";
            await(handler.handle(new OutboxEvent(
                    100L,
                    MallNotificationOutboxHandler.TOPIC_OPS_RECONCILE_ALERT,
                    "RECONCILE_ALERT:" + runNo,
                    new JsonObject()
                            .put("tenantId", "default")
                            .put("runNo", runNo)
                            .put("ledgerCode", "mall-default")
                            .put("discrepancyCount", 3L)
                            .put("phone", "13800138000"),
                    0, 8, Instant.now(), null, Instant.now())));

            // Verify IN_APP row exists
            var inAppCount = await(env.setup.preparedQuery(
                    "SELECT COUNT(*) AS cnt FROM mall_notification_message WHERE biz_no = ?")
                    .execute(Tuple.of(runNo)));
            assertTrue(inAppCount.iterator().next().getLong("cnt") >= 1L, "IN_APP must succeed despite WEBHOOK 503");

            // Verify SMS delivery log is SENT with masked phone
            HttpResponse<String> smsLogsRes = get(
                    baseUrl,
                    "/api/v1/mall/admin/notifications/delivery-logs?channel=SMS&bizNo=" + runNo,
                    adminToken);
            assertEquals(200, smsLogsRes.statusCode());
            JsonArray smsLogs = unwrap(smsLogsRes).getJsonArray("items");
            assertFalse(smsLogs.isEmpty());
            assertEquals("SENT", smsLogs.getJsonObject(0).getString("status"));
            assertEquals("138****8000", smsLogs.getJsonObject(0).getString("recipientTarget"));

            // Verify WEBHOOK delivery log is FAILED with HTTP_503
            HttpResponse<String> whLogsRes = get(
                    baseUrl,
                    "/api/v1/mall/admin/notifications/delivery-logs?channel=WEBHOOK&bizNo=" + runNo,
                    adminToken);
            assertEquals(200, whLogsRes.statusCode());
            JsonArray whLogs = unwrap(whLogsRes).getJsonArray("items");
            assertFalse(whLogs.isEmpty());
            JsonObject failedWhLog = whLogs.getJsonObject(0);
            assertEquals("FAILED", failedWhLog.getString("status"));
            assertEquals("HTTP_503", failedWhLog.getString("errorCode"));
            assertNotNull(failedWhLog.getString("nextRetryAt"));
            String failedLogId = failedWhLog.getString("id");

            // 4. Switch webhook server to 200 and manually retry via Admin endpoint
            webhookStatus.set(200);
            HttpResponse<String> retryRes = post(
                    baseUrl,
                    "/api/v1/mall/admin/notifications/delivery-logs/" + failedLogId + "/retry",
                    adminToken,
                    new JsonObject());
            assertEquals(200, retryRes.statusCode());
            JsonObject retried = unwrap(retryRes);
            assertEquals("SENT", retried.getString("status"));
            assertEquals(1, retried.getInteger("retryCount"));
            assertNull(retried.getString("errorCode"));
            assertNotNull(retried.getString("sentAt"));

            // 5. Test send endpoint
            HttpResponse<String> testRes = post(
                    baseUrl,
                    "/api/v1/mall/admin/notifications/templates/LEDGER_RECONCILE_ALERT/SMS/test",
                    adminToken,
                    new JsonObject()
                            .put("target", "13912345678")
                            .put("bizNo", "TEST-C2-001")
                            .put("variables", new JsonObject().put("runNo", "TEST-RUN").put("discrepancyCount", 2)));
            assertEquals(200, testRes.statusCode());
            JsonObject testData = unwrap(testRes);
            assertTrue(testData.getBoolean("success"));
            assertTrue(testData.getString("renderedContent").contains("TEST-RUN"));

            // Verify Contract compliance
            assertNotNull(OPS_A.get("mallAdminListNotificationChannels"));
            assertNotNull(OPS_A.get("mallAdminRetryNotificationDeliveryLog"));
        } finally {
            mockWebhookServer.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    private static JsonObject unwrap(HttpResponse<String> res) {
        return new JsonObject(res.body());
    }

    private HttpResponse<String> get(String baseUrl, String path, String token) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> put(String baseUrl, String path, String token, JsonObject body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body.encode()))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String baseUrl, String path, String token, JsonObject body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Content-Type", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return http.send(builder.POST(HttpRequest.BodyPublishers.ofString(body.encode())).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
