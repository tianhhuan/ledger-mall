package io.ledgermall.itests;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Redis;
import io.vertx.redis.client.Request;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Real MySQL 8.4 + Redis 7.4 integration tests for Phase C3 Risk Control:
 * 1) Redis Lua concurrent sliding-window rate limiting returning 429 + MALL_RATE_LIMITED + Retry-After.
 * 2) One-time graphic captcha verification & replay prevention + register/login-failure/seckill enforcement.
 * 3) Risk blacklist (IP, MOBILE, MEMBER_ID) interception, expiration auto-release, and audit counters.
 */
final class MallRiskControlRealDbTest {

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Test
    void luaRateLimitCaptchaReplayAndBlacklistExpiration(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");

        try (var env = new TestEnvironment(tempDir.resolve("c3-risk"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2c", b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            String redisPrefix = "it_c3_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + ":";
            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_JWT_SECRET", "it-mall-c3-member-jwt-secret-32b!");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", "it-mall-c3-payment-hmac-secret-32b");
            settings.put("CRYPTO_MASTER_KEY", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
            settings.put("APP_MODULE_MALL_LEDGER_CODE", "mall-default");
            settings.put("REDIS_KEY_PREFIX", redisPrefix);

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallExtension(), new MallB2cExtension())));
            String baseUrl = "http://127.0.0.1:" + env.port;

            Redis redis = env.redis;
            assertNotNull(redis, "TestEnvironment Redis must be initialized");

            // Admin login
            HttpResponse<String> adminLoginRes = send(baseUrl, "POST", "/api/v1/auth/login", null, null,
                    new JsonObject().put("username", "admin").put("password", env.seedPassword));
            assertEquals(201, adminLoginRes.statusCode(), adminLoginRes.body());
            String adminToken = new JsonObject(adminLoginRes.body()).getString("accessToken");

            // -----------------------------------------------------------------
            // 1. Concurrent Lua sliding-window rate limit (mallRegisterMember IP limit = 10/60s)
            // -----------------------------------------------------------------
            String rateIp = "198.51.100.42";
            AtomicInteger okCount = new AtomicInteger();
            AtomicInteger limitedCount = new AtomicInteger();
            ExecutorService pool = Executors.newFixedThreadPool(6);
            try {
                List<CompletableFuture<Void>> futures = new ArrayList<>();
                for (int i = 0; i < 12; i++) {
                    String mobile = String.format("1390001%04d", i);
                    futures.add(CompletableFuture.runAsync(() -> {
                        try {
                            HttpResponse<String> res = send(baseUrl, "POST", "/api/v1/mall/auth/register",
                                    null, rateIp,
                                    new JsonObject().put("mobile", mobile).put("password", "Pass1234!"));
                            if (res.statusCode() == 201) {
                                okCount.incrementAndGet();
                            } else if (res.statusCode() == 429) {
                                JsonObject err = new JsonObject(res.body());
                                assertEquals("MALL_RATE_LIMITED", err.getString("errorCode"));
                                String retryAfter = res.headers().firstValue("Retry-After").orElse("");
                                assertFalse(retryAfter.isBlank(), "Retry-After header must be present");
                                assertTrue(Integer.parseInt(retryAfter) >= 1);
                                limitedCount.incrementAndGet();
                            } else {
                                fail("Unexpected status " + res.statusCode() + ": " + res.body());
                            }
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    }, pool));
                }
                CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
            } finally {
                pool.shutdownNow();
            }
            assertEquals(10, okCount.get(), "Expected exactly 10 allowed registrations");
            assertEquals(2, limitedCount.get(), "Expected exactly 2 rate-limited 429 responses");

            // Verify Redis keys use REDIS_KEY_PREFIX
            String rlKey = redisPrefix + "mall:rl:ip:mallRegisterMember:" + rateIp;
            var rlExists = await(redis.send(Request.cmd(Command.EXISTS).arg(rlKey)));
            assertEquals(1L, rlExists.toLong(), "Rate limit key must use REDIS_KEY_PREFIX");

            // -----------------------------------------------------------------
            // 2. Graphic Captcha one-time verify & anti-replay
            // -----------------------------------------------------------------
            HttpResponse<String> capRes = send(baseUrl, "GET", "/api/v1/mall/captcha", null, "198.51.100.50", null);
            assertEquals(200, capRes.statusCode(), capRes.body());
            JsonObject capJson = new JsonObject(capRes.body());
            String captchaId = capJson.getString("captchaId");
            assertNotNull(captchaId);
            assertTrue(capJson.getString("imageDataUrl").startsWith("data:image/svg+xml;base64,"));

            String expectedCode = await(redis.send(Request.cmd(Command.GET)
                    .arg(redisPrefix + "mall:captcha:" + captchaId))).toString();
            assertNotNull(expectedCode);

            // First verify succeeds
            HttpResponse<String> verifyOk = send(baseUrl, "POST", "/api/v1/mall/captcha/verify", null, "198.51.100.50",
                    new JsonObject().put("captchaId", captchaId).put("captchaCode", expectedCode.toLowerCase()));
            assertEquals(200, verifyOk.statusCode(), verifyOk.body());
            assertTrue(new JsonObject(verifyOk.body()).getBoolean("verified"));

            // Replay fails immediately
            HttpResponse<String> verifyReplay = send(baseUrl, "POST", "/api/v1/mall/captcha/verify", null, "198.51.100.50",
                    new JsonObject().put("captchaId", captchaId).put("captchaCode", expectedCode));
            assertEquals(400, verifyReplay.statusCode(), verifyReplay.body());
            assertEquals("MALL_CAPTCHA_INVALID", new JsonObject(verifyReplay.body()).getString("errorCode"));

            // -----------------------------------------------------------------
            // 3. Register & Seckill captcha switches + consecutive login failure captcha
            // -----------------------------------------------------------------
            HttpResponse<String> cfgUpdateRes = send(baseUrl, "PUT", "/api/v1/mall/admin/risk/config", adminToken, null,
                    new JsonObject()
                            .put("registerCaptchaEnabled", true)
                            .put("seckillCaptchaEnabled", true)
                            .put("loginFailCaptchaThreshold", 2));
            assertEquals(200, cfgUpdateRes.statusCode(), cfgUpdateRes.body());

            // Register without captcha rejected
            String memberMobile = "13900020001";
            HttpResponse<String> regNoCap = send(baseUrl, "POST", "/api/v1/mall/auth/register", null, "198.51.100.51",
                    new JsonObject().put("mobile", memberMobile).put("password", "Pass1234!"));
            assertEquals(422, regNoCap.statusCode(), regNoCap.body());
            assertEquals("MALL_CAPTCHA_REQUIRED", new JsonObject(regNoCap.body()).getString("errorCode"));

            // Register with valid captcha succeeds
            JsonObject regCap = issueAndReadCode(baseUrl, redis, redisPrefix, "198.51.100.51");
            HttpResponse<String> regWithCap = send(baseUrl, "POST", "/api/v1/mall/auth/register", null, "198.51.100.51",
                    new JsonObject()
                            .put("mobile", memberMobile)
                            .put("password", "Pass1234!")
                            .put("captchaId", regCap.getString("captchaId"))
                            .put("captchaCode", regCap.getString("code")));
            assertEquals(201, regWithCap.statusCode(), regWithCap.body());
            String memberId = new JsonObject(regWithCap.body()).getString("id");

            // 2 consecutive failed logins -> 3rd login requires captcha
            for (int i = 0; i < 2; i++) {
                HttpResponse<String> badLogin = send(baseUrl, "POST", "/api/v1/mall/auth/login", null, "198.51.100.52",
                        new JsonObject().put("mobile", memberMobile).put("password", "WrongPass!"));
                assertEquals(401, badLogin.statusCode(), badLogin.body());
            }
            HttpResponse<String> loginNoCap = send(baseUrl, "POST", "/api/v1/mall/auth/login", null, "198.51.100.52",
                    new JsonObject().put("mobile", memberMobile).put("password", "Pass1234!"));
            assertEquals(422, loginNoCap.statusCode(), loginNoCap.body());
            assertEquals("MALL_CAPTCHA_REQUIRED", new JsonObject(loginNoCap.body()).getString("errorCode"));

            // Login with valid captcha succeeds and clears failure counter
            JsonObject loginCap = issueAndReadCode(baseUrl, redis, redisPrefix, "198.51.100.52");
            HttpResponse<String> loginOk = send(baseUrl, "POST", "/api/v1/mall/auth/login", null, "198.51.100.52",
                    new JsonObject()
                            .put("mobile", memberMobile)
                            .put("password", "Pass1234!")
                            .put("captchaId", loginCap.getString("captchaId"))
                            .put("captchaCode", loginCap.getString("code")));
            assertEquals(200, loginOk.statusCode(), loginOk.body());
            String memberToken = new JsonObject(loginOk.body()).getString("accessToken");

            // Seckill order without captcha rejected when seckillCaptchaEnabled=true
            HttpResponse<String> seckillNoCap = send(baseUrl, "POST", "/api/v1/mall/seckill/orders",
                    memberToken, "198.51.100.53",
                    new JsonObject()
                            .put("idempotencyKey", "sk-cap-test-1")
                            .put("activityId", "1")
                            .put("skuId", "1")
                            .put("quantity", 1));
            assertEquals(422, seckillNoCap.statusCode(), seckillNoCap.body());
            assertEquals("MALL_CAPTCHA_REQUIRED", new JsonObject(seckillNoCap.body()).getString("errorCode"));

            // -----------------------------------------------------------------
            // 4. Blacklist interception (IP, MOBILE, MEMBER_ID) & expiration auto-release
            // -----------------------------------------------------------------
            HttpResponse<String> blIpRes = send(baseUrl, "POST", "/api/v1/mall/admin/risk/blacklist", adminToken, null,
                    new JsonObject()
                            .put("dimension", "IP")
                            .put("targetValue", "203.0.113.99")
                            .put("reason", "Automated abuse IP"));
            assertEquals(200, blIpRes.statusCode(), blIpRes.body());
            String ipBlId = new JsonObject(blIpRes.body()).getString("id");

            HttpResponse<String> blockedByIp = send(baseUrl, "GET", "/api/v1/mall/captcha", null, "203.0.113.99", null);
            assertEquals(403, blockedByIp.statusCode(), blockedByIp.body());
            assertEquals("MALL_RISK_BLOCKED", new JsonObject(blockedByIp.body()).getString("errorCode"));

            // Delete IP blacklist -> unblocked
            HttpResponse<String> delIpBl = send(baseUrl, "DELETE", "/api/v1/mall/admin/risk/blacklist/" + ipBlId,
                    adminToken, null, null);
            assertEquals(200, delIpBl.statusCode(), delIpBl.body());
            HttpResponse<String> unblockedByIp = send(baseUrl, "GET", "/api/v1/mall/captcha", null, "203.0.113.99", null);
            assertEquals(200, unblockedByIp.statusCode(), unblockedByIp.body());

            // MEMBER_ID blacklist with 2-second expiration -> blocked now, auto-released after expiry
            Instant expiresAt = Instant.now().plusSeconds(2);
            String expiresAtStr = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX")
                    .withZone(ZoneOffset.UTC)
                    .format(expiresAt);
            HttpResponse<String> blMemberRes = send(baseUrl, "POST", "/api/v1/mall/admin/risk/blacklist", adminToken, null,
                    new JsonObject()
                            .put("dimension", "MEMBER_ID")
                            .put("targetValue", memberId)
                            .put("reason", "Temporary cooldown")
                            .put("expiresAt", expiresAtStr));
            assertEquals(200, blMemberRes.statusCode(), blMemberRes.body());

            HttpResponse<String> blockedMember = send(baseUrl, "GET", "/api/v1/mall/members/me",
                    memberToken, "198.51.100.54", null);
            assertEquals(403, blockedMember.statusCode(), blockedMember.body());
            assertEquals("MALL_RISK_BLOCKED", new JsonObject(blockedMember.body()).getString("errorCode"));

            Thread.sleep(2300L);
            HttpResponse<String> unblockedMember = send(baseUrl, "GET", "/api/v1/mall/members/me",
                    memberToken, "198.51.100.54", null);
            assertEquals(200, unblockedMember.statusCode(), unblockedMember.body());

            // Verify Admin policies & audit stats
            HttpResponse<String> policiesRes = send(baseUrl, "GET", "/api/v1/mall/admin/risk/policies",
                    adminToken, null, null);
            assertEquals(200, policiesRes.statusCode(), policiesRes.body());
            JsonObject policiesJson = new JsonObject(policiesRes.body());
            assertTrue(policiesJson.getBoolean("enabled"));
            JsonArray rateLimits = policiesJson.getJsonArray("rateLimits");
            assertEquals(6, rateLimits.size());
            JsonObject stats = policiesJson.getJsonObject("stats");
            assertTrue(stats.getLong("rateLimitBlockedTotal") >= 2L);
            assertTrue(stats.getLong("blacklistBlockedTotal") >= 2L);
            assertTrue(stats.getLong("captchaIssuedTotal") >= 3L);
        }
    }

    private JsonObject issueAndReadCode(String baseUrl, Redis redis, String redisPrefix, String ip) throws Exception {
        HttpResponse<String> capRes = send(baseUrl, "GET", "/api/v1/mall/captcha", null, ip, null);
        assertEquals(200, capRes.statusCode(), capRes.body());
        String captchaId = new JsonObject(capRes.body()).getString("captchaId");
        String code = await(redis.send(Request.cmd(Command.GET).arg(redisPrefix + "mall:captcha:" + captchaId)))
                .toString();
        return new JsonObject().put("captchaId", captchaId).put("code", code);
    }

    private HttpResponse<String> send(String baseUrl, String method, String path,
                                      String bearerToken, String clientIp, JsonObject body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(10));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        if (clientIp != null) {
            builder.header("X-Forwarded-For", clientIp);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(body.encode(), StandardCharsets.UTF_8));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
