package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Tuple;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase F3:
 * B2C daily check-in rules with effective versions, business-timezone natural day with UTC storage,
 * streak/cycle/gap/cycle-reset logic, historical immutability after rule change, concurrent same-day
 * atomic points+record credit, and B2B2C route absence.
 */
final class MallPhaseF3RealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-payment-hmac-secret-32-bytes";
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
    void rulesTimezoneStreakCycleHistoryConcurrencyAndAtomicity(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");
        try (var env = new TestEnvironment(tempDir.resolve("f3-path-a"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2c", b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());
            var cfg = env.config(env.port, false, Map.of(
                    "MYSQL_POOL_SIZE", "2",
                    "APP_LEDGER_EXTENSION_ENABLED", "true",
                    "APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET,
                    "APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_BCRYPT_COST", "4"));
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2cExtension(), new MallExtension())));

            String admin = loginAdmin(env);
            String mA = register(env, "13900133001", "F3会员A");
            String mB = register(env, "13900133002", "F3会员B");
            String mC = register(env, "13900133003", "F3会员C");
            String mD = register(env, "13900133004", "F3会员D");
            String mE = register(env, "13900133005", "F3会员E");
            String mF = register(env, "13900133006", "F3会员F");
            String idA = memberId(env, mA);
            String idB = memberId(env, mB);
            String idC = memberId(env, mC);
            String idD = memberId(env, mD);
            String idE = memberId(env, mE);

            // No rule: status configured=false and checkin rejected
            JsonObject noRuleStatus = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/b2c/loyalty/checkin/status", mA, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallB2cGetMyCheckinStatus"), noRuleStatus);
            assertFalse(noRuleStatus.getBoolean("configured"));
            assertEquals(0, noRuleStatus.getJsonArray("calendar").size());
            HttpResponse<String> noRuleCheckin = send(env, "POST", "/api/v1/mall/b2c/loyalty/checkin", mA, null);
            assertEquals(409, noRuleCheckin.statusCode(), noRuleCheckin.body());
            assertEquals("MALL_B2C_CHECKIN_NOT_CONFIGURED", new JsonObject(noRuleCheckin.body()).getString("errorCode"));

            // Invalid timezone rejected; create active rule version 1
            assertEquals(400, send(env, "POST", "/api/v1/mall/admin/b2c/checkin/rules", admin,
                    new JsonObject().put("effectiveFrom", "2026-01-01T00:00:00.000Z")
                            .put("timezone", "Invalid/Zone")
                            .put("basePoints", 10).put("cycleDays", 3).put("cycleBonusPoints", 5)).statusCode());
            HttpResponse<String> rule1Resp = send(env, "POST",
                    "/api/v1/mall/admin/b2c/checkin/rules", admin,
                    new JsonObject().put("effectiveFrom", "2026-01-01T00:00:00.000Z")
                            .put("timezone", "Asia/Shanghai")
                            .put("basePoints", 10).put("cycleDays", 3).put("cycleBonusPoints", 5));
            assertStatus(201, rule1Resp);
            JsonObject rule1 = new JsonObject(rule1Resp.body());
            CONTRACT_A.validateResponse(OPS_A.get("mallB2cAdminCreateCheckinRule"), rule1);
            String rule1Id = rule1.getString("id");
            JsonObject rules = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/b2c/checkin/rules", admin, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallB2cAdminListCheckinRules"), rules);
            assertEquals(1, rules.getJsonArray("items").size());

            ZoneId shanghai = ZoneId.of("Asia/Shanghai");
            LocalDate today = LocalDate.now(shanghai);
            JsonObject statusA = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/b2c/loyalty/checkin/status", mA, null)).body());
            assertTrue(statusA.getBoolean("configured"));
            assertEquals(today.toString(), statusA.getString("todayBusinessDate"));
            assertEquals("Asia/Shanghai", statusA.getString("timezone"));
            assertEquals(14, statusA.getJsonArray("calendar").size());
            assertEquals(1, statusA.getInteger("nextCycleDay"));
            assertEquals(10L, statusA.getLong("todayBasePoints"));
            assertEquals(0L, statusA.getLong("todayBonusPoints"));

            // First checkin -> base 10, then replay does not double credit
            JsonObject first = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/b2c/loyalty/checkin", mA, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallB2cCheckin"), first);
            assertFalse(first.getBoolean("idempotentReplay"));
            JsonObject recA = first.getJsonObject("record");
            assertEquals(today.toString(), recA.getString("businessDate"));
            assertEquals(1, recA.getInteger("cycleDay"));
            assertEquals(1, recA.getInteger("streakDays"));
            assertEquals(10L, recA.getLong("totalPoints"));
            assertEquals("CHECKIN_REWARD", first.getJsonObject("ledgerEntry").getString("changeType"));
            assertEquals(10L, first.getJsonObject("account").getLong("pointsBalance"));
            JsonObject replay = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/b2c/loyalty/checkin", mA, null)).body());
            assertTrue(replay.getBoolean("idempotentReplay"));
            assertEquals(recA.getString("id"), replay.getJsonObject("record").getString("id"));
            assertEquals(10L, replay.getJsonObject("account").getLong("pointsBalance"));
            assertEquals(1L, countRows(env, "SELECT COUNT(*) AS c FROM mall_b2c_checkin_record WHERE member_id = ?",
                    Long.parseLong(idA)));
            assertEquals(1L, countRows(env, "SELECT COUNT(*) AS c FROM mall_b2c_points_ledger WHERE member_id = ? AND change_type = 'CHECKIN_REWARD'",
                    Long.parseLong(idA)));

            // Concurrent same member same day -> exactly one record & one ledger entry
            var futures = new java.util.ArrayList<CompletableFuture<HttpResponse<String>>>();
            for (int i = 0; i < 4; i++) {
                futures.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        return send(env, "POST", "/api/v1/mall/b2c/loyalty/checkin", mB, null);
                    } catch (Exception ex) { throw new RuntimeException(ex); }
                }));
            }
            String expectedDate = today.toString();
            for (var f : futures) {
                HttpResponse<String> res = f.get();
                assertEquals(200, res.statusCode(), res.body());
                assertEquals(expectedDate, new JsonObject(res.body()).getJsonObject("record").getString("businessDate"));
            }
            assertEquals(1L, countRows(env, "SELECT COUNT(*) AS c FROM mall_b2c_checkin_record WHERE member_id = ?",
                    Long.parseLong(idB)));
            assertEquals(10L, countRows(env, "SELECT points_balance AS c FROM mall_b2c_member_account WHERE member_id = ?",
                    Long.parseLong(idB)));
            JsonObject replayB = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/b2c/loyalty/checkin", mB, null)).body());
            assertTrue(replayB.getBoolean("idempotentReplay"));

            // Streak 2 + cycle day 3 -> checkin earns base10+bonus5
            insertRecord(env, idC, today.minusDays(2), rule1Id, 1, 1, 10, 0, 10);
            insertRecord(env, idC, today.minusDays(1), rule1Id, 2, 2, 10, 0, 10);
            JsonObject statusC = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/b2c/loyalty/checkin/status", mC, null)).body());
            assertEquals(2, statusC.getInteger("currentStreakDays"));
            assertEquals(3, statusC.getInteger("nextCycleDay"));
            assertEquals(5L, statusC.getLong("todayBonusPoints"));
            JsonObject resultC = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/b2c/loyalty/checkin", mC, null)).body());
            assertEquals(3, resultC.getJsonObject("record").getInteger("cycleDay"));
            assertEquals(3, resultC.getJsonObject("record").getInteger("streakDays"));
            assertEquals(15L, resultC.getJsonObject("record").getLong("totalPoints"));
            assertEquals(15L, resultC.getJsonObject("account").getLong("pointsBalance"));

            // Gap breaks streak -> streak 2, cycle day 2, no bonus
            insertRecord(env, idD, today.minusDays(3), rule1Id, 1, 1, 10, 0, 10);
            insertRecord(env, idD, today.minusDays(1), rule1Id, 1, 1, 10, 0, 10);
            JsonObject statusD = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/b2c/loyalty/checkin/status", mD, null)).body());
            assertEquals(1, statusD.getInteger("currentStreakDays"));
            assertEquals(2, statusD.getInteger("nextCycleDay"));
            assertEquals(0L, statusD.getLong("todayBonusPoints"));
            JsonObject resultD = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/b2c/loyalty/checkin", mD, null)).body());
            assertEquals(2, resultD.getJsonObject("record").getInteger("cycleDay"));
            assertEquals(2, resultD.getJsonObject("record").getInteger("streakDays"));
            assertEquals(10L, resultD.getJsonObject("record").getLong("totalPoints"));

            // Cycle reset: 3 consecutive days completed, next check-in cycleDay resets to 1, streak=4
            insertRecord(env, idE, today.minusDays(3), rule1Id, 1, 1, 10, 0, 10);
            insertRecord(env, idE, today.minusDays(2), rule1Id, 2, 2, 10, 0, 10);
            insertRecord(env, idE, today.minusDays(1), rule1Id, 3, 3, 10, 5, 15);
            JsonObject statusE = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/b2c/loyalty/checkin/status", mE, null)).body());
            assertEquals(3, statusE.getInteger("currentStreakDays"));
            assertEquals(1, statusE.getInteger("nextCycleDay"));
            assertEquals(0L, statusE.getLong("todayBonusPoints"));
            JsonObject resultE = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/b2c/loyalty/checkin", mE, null)).body());
            assertEquals(1, resultE.getJsonObject("record").getInteger("cycleDay"));
            assertEquals(4, resultE.getJsonObject("record").getInteger("streakDays"));
            assertEquals(10L, resultE.getJsonObject("record").getLong("totalPoints"));

            // Rule change: new effective version applies to today's new check-in, old records unchanged
            HttpResponse<String> rule2Resp = send(env, "POST",
                    "/api/v1/mall/admin/b2c/checkin/rules", admin,
                    new JsonObject().put("effectiveFrom", "2026-12-24T00:00:00.000Z")
                            .put("timezone", "Asia/Shanghai")
                            .put("basePoints", 20).put("cycleDays", 2).put("cycleBonusPoints", 7));
            assertStatus(201, rule2Resp);
            JsonObject rule2 = new JsonObject(rule2Resp.body());
            String rule2Id = rule2.getString("id");
            JsonObject statusC2 = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/b2c/loyalty/checkin/status", mC, null)).body());
            assertEquals(rule2Id, statusC2.getJsonObject("currentRule").getString("id"));
            // today is already checked in under rule1, so today's snapshot reward stays 10+5
            assertEquals(15L, statusC2.getLong("todayBasePoints") + statusC2.getLong("todayBonusPoints"));
            JsonObject resultF = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/b2c/loyalty/checkin", mF, null)).body());
            assertEquals(rule2Id, resultF.getJsonObject("record").getString("ruleId"));
            assertEquals(20L, resultF.getJsonObject("record").getLong("totalPoints"));
            // Member A history snapshot still rule1 points 10
            JsonObject historyA = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/b2c/loyalty/checkin/history?page=1&pageSize=10", mA, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallB2cListMyCheckinHistory"), historyA);
            assertEquals(1L, historyA.getLong("total"));
            JsonObject oldA = historyA.getJsonArray("items").getJsonObject(0);
            assertEquals(rule1Id, oldA.getString("ruleId"));
            assertEquals(10L, oldA.getLong("totalPoints"));
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_b2c_checkin_record WHERE member_id = ? AND rule_id = ? AND total_points = 10",
                    Long.parseLong(idA), Long.parseLong(rule1Id)));
        }
    }

    @Test
    void pathBDoesNotExposeCheckinRoutes(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        try (var env = new TestEnvironment(tempDir.resolve("f3-path-b"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2b2c", b2b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());
            var cfg = env.config(env.port, false, Map.of(
                    "MYSQL_POOL_SIZE", "2",
                    "APP_LEDGER_EXTENSION_ENABLED", "true",
                    "APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET,
                    "APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_JWT_SECRET", "merchant-jwt-secret-" + env.suffix + "-" + env.suffix,
                    "APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
                    "APP_MODULE_MALL_BCRYPT_COST", "4"));
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));
            String member = register(env, "13900133007", "F3路径B会员");
            assertEquals(404, send(env, "GET", "/api/v1/mall/b2c/loyalty/checkin/status", member, null).statusCode());
            assertEquals(404, send(env, "POST", "/api/v1/mall/b2c/loyalty/checkin", member, null).statusCode());
        }
    }

    private void insertRecord(TestEnvironment env, String memberId, LocalDate date, String ruleId,
                              int cycleDay, int streak, long base, long bonus, long total) throws Exception {
        await(env.setup.preparedQuery("""
                INSERT INTO mall_b2c_checkin_record
                    (tenant_id, member_id, business_date, timezone, rule_id, cycle_day, streak_days,
                     base_points, bonus_points, total_points, created_at)
                VALUES ('default', ?, ?, 'Asia/Shanghai', ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3))
                """).execute(Tuple.of(Long.parseLong(memberId), java.sql.Date.valueOf(date),
                Long.parseLong(ruleId), cycleDay, streak, base, bonus, total)));
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token,
                                      JsonObject body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + env.port + path)).timeout(Duration.ofSeconds(15));
        if (token != null && !token.isBlank()) builder.header("Authorization", "Bearer " + token);
        if (body != null) {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body.encode()));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> assertStatus(int expected, HttpResponse<String> response) {
        assertEquals(expected, response.statusCode(), response.body());
        return response;
    }

    private static long countRows(TestEnvironment env, String sql, Object... args) throws Exception {
        var rows = await(env.setup.preparedQuery(sql).execute(Tuple.wrap(args))).iterator();
        return rows.next().getLong("c");
    }

    private String memberId(TestEnvironment env, String token) throws Exception {
        return new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/members/me", token, null)).body())
                .getString("id");
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword))).body())
                .getString("accessToken");
    }

    private String register(TestEnvironment env, String mobile, String nickname) throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile).put("password", "Pass123456!").put("nickname", nickname)
                .put("channel", "H5")));
        return new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/auth/login", null,
                new JsonObject().put("mobile", mobile).put("password", "Pass123456!")
                        .put("channel", "H5"))).body()).getString("accessToken");
    }
}
