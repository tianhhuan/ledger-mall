package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.mysqlclient.MySQLClient;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 integration tests for Phase A4:
 * Prometheus {@code /metrics} authentication, format, and DB gauges, plus Admin Outbox dead-letter query,
 * single/batch retry idempotency, and {@code sys_audit_log} persistence.
 */
final class MallPhaseA4ObservabilityRealDbTest {
    private static final String METRICS_TOKEN = "it-mall-a4-metrics-secret-token";
    private static final Contract CONTRACT_A = Contract.load(List.of(
            "META-INF/contracts/mall-core.json",
            "META-INF/contracts/mall-b2c.json"));
    private static final Map<String, Contract.Operation> OPS_A = CONTRACT_A.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Test
    void prometheusMetricsAndOutboxDeadLetterRetryIdempotency(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");

        try (var env = new TestEnvironment(tempDir.resolve("a4-obs"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2c", b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            String redisPrefix = "it_a4_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + ":";
            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", "it-mall-a4-payment-secret-32bytes");
            settings.put("APP_MODULE_MALL_JWT_SECRET", "it-mall-a4-member-jwt-secret-32b");
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");
            settings.put("APP_MODULE_MALL_METRICS_ENABLED", "true");
            settings.put("APP_MODULE_MALL_METRICS_TOKEN", METRICS_TOKEN);
            settings.put("REDIS_KEY_PREFIX", redisPrefix);

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String memberToken = registerAndLoginMember(env, "13900138801", "A4买家");

            // 1. Insert 2 DEAD outbox events + 1 DONE outbox event
            long deadId1 = insertOutboxEvent(env, "mall.order.timeout_close", "A4_DEAD_1",
                    "DEAD", 8, "java.lang.IllegalStateException: simulated dead 1");
            long deadId2 = insertOutboxEvent(env, "mall.after_sale.merchant_timeout", "A4_DEAD_2",
                    "DEAD", 8, "java.lang.RuntimeException: simulated dead 2");
            long doneId = insertOutboxEvent(env, "mall.order.auto_confirm", "A4_DONE_1",
                    "DONE", 0, null);

            // 2. Realm isolation: member token cannot access admin outbox/health endpoints
            HttpResponse<String> memberDenied = send(env, "GET", "/api/v1/mall/admin/ops/outbox-events", memberToken, null);
            assertTrue(memberDenied.statusCode() == 401 || memberDenied.statusCode() == 403,
                    "Expected 401/403 for member token, got " + memberDenied.statusCode());

            // 3. Query DEAD outbox events & validate OpenAPI contract
            HttpResponse<String> listResp = send(env, "GET",
                    "/api/v1/mall/admin/ops/outbox-events?status=DEAD&page=1&pageSize=20", adminToken, null);
            assertEquals(200, listResp.statusCode(), listResp.body());
            JsonObject listJson = new JsonObject(listResp.body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminListOutboxEvents"), listJson);
            assertEquals(2L, listJson.getLong("total"));

            // 4. Health summary before retry
            HttpResponse<String> healthBefore = send(env, "GET",
                    "/api/v1/mall/admin/ops/health-summary", adminToken, null);
            assertEquals(200, healthBefore.statusCode(), healthBefore.body());
            JsonObject healthBeforeJson = new JsonObject(healthBefore.body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminGetOpsHealthSummary"), healthBeforeJson);
            assertEquals(2L, healthBeforeJson.getLong("outboxDeadCount"));

            // 5. /metrics endpoint security & Prometheus text format
            HttpResponse<String> metricsUnauth = send(env, "GET", "/metrics", null, null);
            assertEquals(401, metricsUnauth.statusCode());
            HttpResponse<String> metricsBadToken = send(env, "GET", "/metrics", "wrong-token", null);
            assertEquals(401, metricsBadToken.statusCode());

            HttpResponse<String> metricsOk = send(env, "GET", "/metrics", METRICS_TOKEN, null);
            assertEquals(200, metricsOk.statusCode());
            assertTrue(metricsOk.headers().firstValue("Content-Type").orElse("").contains("text/plain; version=0.0.4"));
            String prom = metricsOk.body();
            assertTrue(prom.contains("mall_http_requests_total{operation_id=\"mallAdminGetOpsHealthSummary\",status=\"200\"}"));
            assertTrue(prom.contains("mall_http_request_duration_seconds_bucket{operation_id=\"mallAdminGetOpsHealthSummary\",le=\"+Inf\"}"));
            assertTrue(prom.contains("mall_http_request_duration_p95_seconds{operation_id=\"mallAdminGetOpsHealthSummary\"}"));
            assertTrue(prom.contains("mall_http_request_duration_p99_seconds{operation_id=\"mallAdminGetOpsHealthSummary\"}"));
            assertTrue(prom.contains("mall_outbox_dead_count 2"));
            assertTrue(prom.contains("mall_reconcile_last_discrepancy_count 0"));
            assertTrue(prom.contains("mall_payment_compensate_pending_count 0"));

            // 6. Single retry deadId1 + idempotent second retry
            HttpResponse<String> retry1 = send(env, "POST",
                    "/api/v1/mall/admin/ops/outbox-events/" + deadId1 + "/retry", adminToken, null);
            assertEquals(200, retry1.statusCode(), retry1.body());
            JsonObject retry1Json = new JsonObject(retry1.body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminRetryOutboxEvent"), retry1Json);
            assertEquals("PENDING", retry1Json.getString("status"));
            assertEquals(0, retry1Json.getInteger("retryCount"));
            assertNull(retry1Json.getString("lastError"));

            HttpResponse<String> retry1Idem = send(env, "POST",
                    "/api/v1/mall/admin/ops/outbox-events/" + deadId1 + "/retry", adminToken, null);
            assertEquals(200, retry1Idem.statusCode(), retry1Idem.body());
            assertEquals("PENDING", new JsonObject(retry1Idem.body()).getString("status"));

            // 7. Retrying DONE event returns 409
            HttpResponse<String> retryDone = send(env, "POST",
                    "/api/v1/mall/admin/ops/outbox-events/" + doneId + "/retry", adminToken, null);
            assertEquals(409, retryDone.statusCode(), retryDone.body());

            // 8. Batch retry [deadId2, doneId] -> retriedCount=1, skippedCount=1
            HttpResponse<String> batchResp = send(env, "POST",
                    "/api/v1/mall/admin/ops/outbox-events/batch-retry", adminToken,
                    new JsonObject().put("ids", new JsonArray()
                            .add(String.valueOf(deadId2))
                            .add(String.valueOf(doneId))));
            assertEquals(200, batchResp.statusCode(), batchResp.body());
            JsonObject batchJson = new JsonObject(batchResp.body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminBatchRetryOutboxEvents"), batchJson);
            assertEquals(2, batchJson.getInteger("requestedCount"));
            assertEquals(1, batchJson.getInteger("retriedCount"));
            assertEquals(1, batchJson.getInteger("skippedCount"));
            assertEquals(List.of(String.valueOf(deadId2)), batchJson.getJsonArray("retriedIds").getList());

            // 9. Verify sys_audit_log recorded OUTBOX_RETRY & OUTBOX_BATCH_RETRY
            var auditRows = await(env.setup.query(
                    "SELECT action, actor_username, module FROM sys_audit_log WHERE module = 'mall-ops' ORDER BY id ASC")
                    .execute());
            assertTrue(auditRows.size() >= 3, "Expected at least 3 audit log rows");
            boolean hasSingle = false;
            boolean hasBatch = false;
            for (Row row : auditRows) {
                assertEquals("admin", row.getString("actor_username"));
                if ("OUTBOX_RETRY".equals(row.getString("action"))) {
                    hasSingle = true;
                }
                if ("OUTBOX_BATCH_RETRY".equals(row.getString("action"))) {
                    hasBatch = true;
                }
            }
            assertTrue(hasSingle && hasBatch, "Missing OUTBOX_RETRY or OUTBOX_BATCH_RETRY in sys_audit_log");

            // 10. Health summary after retries shows 0 dead letters
            HttpResponse<String> healthAfter = send(env, "GET",
                    "/api/v1/mall/admin/ops/health-summary", adminToken, null);
            assertEquals(200, healthAfter.statusCode());
            assertEquals(0L, new JsonObject(healthAfter.body()).getLong("outboxDeadCount"));
        }
    }

    private static long insertOutboxEvent(TestEnvironment env, String topic, String bizKey,
                                          String status, int retryCount, String lastError) throws Exception {
        var res = await(env.setup.preparedQuery("""
                INSERT INTO sys_outbox_event
                    (topic, biz_key, payload, status, retry_count, max_retries, available_at, last_error, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 8, UTC_TIMESTAMP(3), ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """).execute(Tuple.of(topic, bizKey, new JsonObject().put("test", true), status, retryCount, lastError)));
        return res.property(MySQLClient.LAST_INSERTED_ID);
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token, JsonObject body)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + env.port + path))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body.encode()));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        HttpResponse<String> res = send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword));
        assertEquals(201, res.statusCode(), res.body());
        return new JsonObject(res.body()).getString("accessToken");
    }

    private String registerAndLoginMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        HttpResponse<String> reg = send(env, "POST", "/api/v1/mall/auth/register", null,
                new JsonObject().put("mobile", mobile).put("password", "Pass123456!")
                        .put("nickname", nickname).put("channel", "H5"));
        assertEquals(201, reg.statusCode(), reg.body());
        HttpResponse<String> login = send(env, "POST", "/api/v1/mall/auth/login", null,
                new JsonObject().put("mobile", mobile).put("password", "Pass123456!").put("channel", "H5"));
        assertEquals(200, login.statusCode(), login.body());
        return new JsonObject(login.body()).getString("accessToken");
    }
}
