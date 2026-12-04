package io.ledgermall.itests;

import io.adminplatform.api.AdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

final class MallRealDbDualPathIntegrationTest {
    private static final Contract CONTRACT = Contract.load(List.of("META-INF/contracts/mall-core.json"));
    private static final Map<String, Contract.Operation> OPS = CONTRACT.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Test
    void pathAB2cEndToEndMemberAuthDualRealmIsolationAndFreezeKickout(@TempDir Path tempDir) throws Exception {
        runDualPathLoop(tempDir.resolve("b2c"), List.of(new MallB2cExtension(), new MallExtension()),
                "mall-b2c", "mall-b2b2c", "13800138001");
    }

    @Test
    void pathBB2b2cEndToEndMemberAuthDualRealmIsolationAndFreezeKickout(@TempDir Path tempDir) throws Exception {
        runDualPathLoop(tempDir.resolve("b2b2c"), List.of(new MallB2b2cExtension(), new MallExtension()),
                "mall-b2b2c", "mall-b2c", "13800138002");
    }

    private void runDualPathLoop(Path artifacts, List<AdminExtension> extensions,
                                 String expectedStrategyKey, String absentStrategyKey,
                                 String mobile) throws Exception {
        TestEnvironment.requireServices();
        Path migrationsModuleDir = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");

        try (var env = new TestEnvironment(artifacts)) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", migrationsModuleDir);

            // Verify self-operated default merchant seeded in V001.
            assertEquals("SELF_DEFAULT", env.sqlString("SELECT merchant_code FROM mall_merchant WHERE id = 1"));
            assertEquals("ACTIVE", env.sqlString("SELECT status FROM mall_merchant WHERE id = 1"));

            // Disable captcha for deterministic B-end admin login in test.
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            String mallSecret = "mall-jwt-secret-" + env.suffix + "-" + env.suffix;
            var cfg = env.config(env.port, false, Map.of(
                    "MYSQL_POOL_SIZE", "2",
                    "APP_MODULE_MALL_JWT_SECRET", mallSecret,
                    "APP_MODULE_MALL_BCRYPT_COST", "4"));
            assertEquals(2, cfg.database().poolSize());

            await(env.start(cfg, extensions));

            // 1. B-end admin login and verify /api/v1/system/modules.
            String adminToken = loginAdmin(env);
            HttpResponse<String> modulesResp = send(env, "GET", "/api/v1/system/modules", adminToken, null);
            assertEquals(200, modulesResp.statusCode(), modulesResp.body());
            JsonObject modulesJson = new JsonObject(modulesResp.body());
            Map<String, JsonObject> modulesByKey = modulesJson.getJsonArray("items").stream()
                    .map(JsonObject.class::cast)
                    .collect(Collectors.toMap(m -> m.getString("key"), m -> m));
            assertTrue(modulesByKey.containsKey("mall"));
            assertTrue(modulesByKey.get("mall").getBoolean("enabled"));
            assertTrue(modulesByKey.containsKey(expectedStrategyKey));
            assertTrue(modulesByKey.get(expectedStrategyKey).getBoolean("enabled"));
            assertFalse(modulesByKey.containsKey(absentStrategyKey));

            // 2. C-end register -> duplicate 409 -> login -> /members/me.
            JsonObject regBody = new JsonObject()
                    .put("mobile", mobile)
                    .put("password", "Secret123!")
                    .put("nickname", "测试会员")
                    .put("channel", "WEAPP");
            HttpResponse<String> regResp = send(env, "POST", "/api/v1/mall/auth/register", null, regBody);
            assertEquals(201, regResp.statusCode(), regResp.body());
            JsonObject registered = new JsonObject(regResp.body());
            CONTRACT.validateResponse(OPS.get("mallRegisterMember"), registered);
            String memberId = registered.getString("id");
            assertEquals(mobile, registered.getString("mobile"));
            assertEquals("ACTIVE", registered.getString("status"));
            assertEquals(1L, registered.getLong("tokenVersion"));

            HttpResponse<String> dupResp = send(env, "POST", "/api/v1/mall/auth/register", null, regBody);
            assertEquals(409, dupResp.statusCode(), dupResp.body());

            JsonObject loginBody = new JsonObject()
                    .put("mobile", mobile)
                    .put("password", "Secret123!")
                    .put("channel", "WEAPP");
            HttpResponse<String> login1Resp = send(env, "POST", "/api/v1/mall/auth/login", null, loginBody);
            assertEquals(200, login1Resp.statusCode(), login1Resp.body());
            JsonObject login1 = new JsonObject(login1Resp.body());
            CONTRACT.validateResponse(OPS.get("mallLoginMember"), login1);
            String mallToken1 = login1.getString("accessToken");
            assertNotNull(mallToken1);

            HttpResponse<String> me1Resp = send(env, "GET", "/api/v1/mall/members/me", mallToken1, null);
            assertEquals(200, me1Resp.statusCode(), me1Resp.body());
            JsonObject me1 = new JsonObject(me1Resp.body());
            CONTRACT.validateResponse(OPS.get("mallGetCurrentMember"), me1);
            assertEquals(memberId, me1.getString("id"));
            assertEquals(mobile, me1.getString("mobile"));
            assertEquals("WEAPP", me1.getString("registerChannel"));

            // 3. Logout invalidates mallToken1 -> /members/me returns 401.
            HttpResponse<String> logoutResp = send(env, "POST", "/api/v1/mall/auth/logout", mallToken1, null);
            assertEquals(200, logoutResp.statusCode(), logoutResp.body());
            CONTRACT.validateResponse(OPS.get("mallLogoutMember"), new JsonObject(logoutResp.body()));
            assertEquals(401, send(env, "GET", "/api/v1/mall/members/me", mallToken1, null).statusCode());

            // 4. Re-login to get mallToken2.
            HttpResponse<String> login2Resp = send(env, "POST", "/api/v1/mall/auth/login", null, loginBody);
            assertEquals(200, login2Resp.statusCode(), login2Resp.body());
            String mallToken2 = new JsonObject(login2Resp.body()).getString("accessToken");

            // 5. Dual-realm isolation: B-end token on C-end route -> 401; C-end token on B-end route -> 401.
            assertEquals(401, send(env, "GET", "/api/v1/mall/members/me", adminToken, null).statusCode());
            assertEquals(401, send(env, "GET", "/api/v1/mall/admin/members", mallToken2, null).statusCode());

            // 6. B-end lists members and sees the registered member.
            HttpResponse<String> listResp = send(env, "GET", "/api/v1/mall/admin/members?mobile=" + mobile,
                    adminToken, null);
            assertEquals(200, listResp.statusCode(), listResp.body());
            JsonObject page = new JsonObject(listResp.body());
            CONTRACT.validateResponse(OPS.get("mallListMembers"), page);
            assertEquals(1L, page.getLong("total"));
            JsonArray items = page.getJsonArray("items");
            assertEquals(1, items.size());
            assertEquals(memberId, items.getJsonObject(0).getString("id"));

            // 7. B-end freezes member -> token_version bumps, min_ver written, existing mallToken2 immediately 401, re-login rejected.
            HttpResponse<String> freezeResp = send(env, "POST", "/api/v1/mall/admin/members/" + memberId + "/status",
                    adminToken, new JsonObject().put("status", "FROZEN"));
            assertEquals(200, freezeResp.statusCode(), freezeResp.body());
            JsonObject frozen = new JsonObject(freezeResp.body());
            CONTRACT.validateResponse(OPS.get("mallUpdateMemberStatus"), frozen);
            assertEquals("FROZEN", frozen.getString("status"));
            assertEquals(2L, frozen.getLong("tokenVersion"));

            assertEquals(401, send(env, "GET", "/api/v1/mall/members/me", mallToken2, null).statusCode());
            HttpResponse<String> frozenLoginResp = send(env, "POST", "/api/v1/mall/auth/login", null, loginBody);
            assertEquals(403, frozenLoginResp.statusCode(), frozenLoginResp.body());
        }
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        HttpResponse<String> resp = send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword));
        assertEquals(201, resp.statusCode(), resp.body());
        return new JsonObject(resp.body()).getString("accessToken");
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String bearerToken,
                                       JsonObject body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port + path))
                .timeout(Duration.ofSeconds(15));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        var publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body.encode());
        return http.send(builder.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString());
    }
}
