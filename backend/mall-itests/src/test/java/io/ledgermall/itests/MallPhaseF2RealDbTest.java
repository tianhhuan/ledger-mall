package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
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
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase F2:
 * targeting preview dedupe, frozen batch snapshot, async issuance via DefaultCouponService,
 * idempotent replay, failed-only retry, per-member skip reason, template invalidation guard,
 * audit trail and concurrent active-claim quota enforcement.
 */
final class MallPhaseF2RealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-payment-hmac-secret-32-bytes";
    private static final Contract CONTRACT = Contract.load(List.of(
            "META-INF/contracts/mall-core.json",
            "META-INF/contracts/mall-b2c.json"));
    private static final Map<String, Contract.Operation> OPS = CONTRACT.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Test
    void previewFreezeAsyncGrantReplayRetrySkipConcurrencyAndAudit(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");
        try (var env = new TestEnvironment(tempDir.resolve("f2-path-a"))) {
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

            String adminToken = loginAdmin(env);
            String aToken = register(env, "13900134001", "F2会员A");
            String bToken = register(env, "13900134002", "F2会员B");
            String cToken = register(env, "13900134003", "F2会员C");
            String mA = memberId(env, aToken);
            String mB = memberId(env, bToken);
            String mC = memberId(env, cToken);

            // Groups overlapping B: group1=[B,C], group2=[B]
            String group1 = createGroup(env, adminToken, "F2组一", List.of(mB, mC));
            String group2 = createGroup(env, adminToken, "F2组二", List.of(mB));
            String tag1 = createTag(env, adminToken, "F2标签", List.of(mA, mB));

            // Preview GROUP dedupes overlapping membership
            JsonObject preview = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/member-coupon-grants/preview", adminToken,
                    new JsonObject().put("templateId", createTemplate(env, adminToken, "F2_TPL_1", 5, 1))
                            .put("targetType", "GROUP")
                            .put("targetIds", new JsonArray().add(group1).add(group2)), null)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminPreviewMemberCouponGrant"), preview);
            assertEquals(3, preview.getInteger("requestedMemberCount"));
            assertEquals(2, preview.getInteger("dedupedMemberCount"));
            assertEquals(2, preview.getJsonArray("memberIds").size());
            String tpl1 = preview.getString("templateId");

            // Confirm freezes list and async issues both members
            JsonObject created = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/member-coupon-grants", adminToken,
                    new JsonObject().put("idempotencyKey", "f2-batch-1").put("templateId", tpl1)
                            .put("targetType", "GROUP")
                            .put("targetIds", new JsonArray().add(group1).add(group2))
                            .put("remark", "F2定向发券"), null)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminCreateMemberCouponGrant"), created);
            String batchNo = created.getJsonObject("batch").getString("batchNo");
            assertEquals(2, created.getJsonObject("batch").getInteger("totalCount"));
            assertEquals("PENDING", created.getJsonObject("batch").getString("status"));
            JsonObject terminal = waitTerminal(env, adminToken, batchNo);
            assertEquals("COMPLETED", terminal.getJsonObject("batch").getString("status"));
            assertEquals(2, terminal.getJsonObject("batch").getInteger("successCount"));
            assertEquals(0, terminal.getJsonObject("batch").getInteger("failedCount"));
            assertEquals(0, terminal.getJsonObject("batch").getInteger("skippedCount"));
            assertEquals(2, terminal.getJsonArray("items").size());
            for (int i = 0; i < 2; i++) {
                JsonObject item = terminal.getJsonArray("items").getJsonObject(i);
                assertEquals("SUCCESS", item.getString("status"));
                assertNotNull(item.getString("couponNo"));
            }

            // Replay same idempotencyKey returns same batch without extra coupon issuance
            JsonObject replay = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/member-coupon-grants", adminToken,
                    new JsonObject().put("idempotencyKey", "f2-batch-1").put("templateId", tpl1)
                            .put("targetType", "GROUP")
                            .put("targetIds", new JsonArray().add(group1).add(group2)), null)).body());
            assertTrue(replay.getJsonObject("batch").getBoolean("idempotentReplay"));
            assertEquals(batchNo, replay.getJsonObject("batch").getString("batchNo"));
            assertEquals(2L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_user_coupon WHERE template_id = ? AND tenant_id = 'default'",
                    Long.parseLong(tpl1)));
            assertEquals(2L, countRows(env,
                    "SELECT issued_qty AS c FROM mall_coupon_template WHERE id = ?", Long.parseLong(tpl1)));

            // Audit trace has operator and template name
            JsonObject audits = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/member-audit-logs?targetType=COUPON_GRANT", adminToken, null, null)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminListMemberAuditLogs"), audits);
            assertTrue(audits.getLong("total") >= 1L);
            JsonObject audit = audits.getJsonArray("items").getJsonObject(0);
            assertNotNull(audit.getString("actorId"));
            assertEquals("F2定向券1", audit.getString("targetName"));

            // Second batch quota=1 -> one success one failure, then retry failed only after quota increase
            String tpl2 = createTemplate(env, adminToken, "F2_TPL_2", 1, 1);
            JsonObject created2 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/member-coupon-grants", adminToken,
                    new JsonObject().put("idempotencyKey", "f2-batch-2").put("templateId", tpl2)
                            .put("targetType", "GROUP").put("targetIds", new JsonArray().add(group1)), null)).body());
            String batch2 = created2.getJsonObject("batch").getString("batchNo");
            JsonObject terminal2 = waitTerminal(env, adminToken, batch2);
            assertEquals("PARTIAL_FAILED", terminal2.getJsonObject("batch").getString("status"));
            assertEquals(1, terminal2.getJsonObject("batch").getInteger("successCount"));
            assertEquals(1, terminal2.getJsonObject("batch").getInteger("failedCount"));
            long beforeRetry = countRows(env, "SELECT COUNT(*) AS c FROM mall_user_coupon WHERE template_id = ?",
                    Long.parseLong(tpl2));
            assertEquals(1L, beforeRetry);
            await(env.setup.query("UPDATE mall_coupon_template SET total_quota = 2 WHERE id = " + tpl2).execute());
            JsonObject retried = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/member-coupon-grants/" + batch2 + "/retry", adminToken, null, null)).body());
            assertEquals(1, retried.getJsonObject("batch").getInteger("pendingCount"));
            JsonObject terminal2b = waitTerminal(env, adminToken, batch2);
            assertEquals("COMPLETED", terminal2b.getJsonObject("batch").getString("status"));
            assertEquals(2, terminal2b.getJsonObject("batch").getInteger("successCount"));
            assertEquals(0, terminal2b.getJsonObject("batch").getInteger("failedCount"));
            assertEquals(2L, countRows(env, "SELECT COUNT(*) AS c FROM mall_user_coupon WHERE template_id = ?",
                    Long.parseLong(tpl2)));
            int attemptsSum = 0;
            for (int i = 0; i < terminal2b.getJsonArray("items").size(); i++) {
                JsonObject it = terminal2b.getJsonArray("items").getJsonObject(i);
                assertEquals("SUCCESS", it.getString("status"));
                attemptsSum += it.getInteger("attempts");
            }
            assertEquals(3, attemptsSum, "success item must not be retried; only failed item gets second attempt");

            // Already at perMemberLimit -> SKIPPED with reason, other member still succeeds
            JsonObject created3 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/member-coupon-grants", adminToken,
                    new JsonObject().put("idempotencyKey", "f2-batch-3").put("templateId", tpl1)
                            .put("targetType", "TAG").put("targetIds", new JsonArray().add(tag1)), null)).body());
            JsonObject terminal3 = waitTerminal(env, adminToken,
                    created3.getJsonObject("batch").getString("batchNo"));
            assertEquals("COMPLETED", terminal3.getJsonObject("batch").getString("status"));
            assertEquals(1, terminal3.getJsonObject("batch").getInteger("successCount"));
            assertEquals(1, terminal3.getJsonObject("batch").getInteger("skippedCount"));
            boolean skippedSeen = false;
            for (int i = 0; i < terminal3.getJsonArray("items").size(); i++) {
                JsonObject it = terminal3.getJsonArray("items").getJsonObject(i);
                if ("SKIPPED".equals(it.getString("status"))) {
                    skippedSeen = true;
                    assertEquals("MALL_COUPON_CLAIM_LIMIT_EXCEEDED", it.getString("reasonCode"));
                }
            }
            assertTrue(skippedSeen);

            // Inactive / expired template rejected at confirm
            String tplExpired = createTemplate(env, adminToken, "F2_TPL_EXPIRED", 5, 1);
            await(env.setup.query("UPDATE mall_coupon_template SET status = 'PAUSED' WHERE id = " + tplExpired).execute());
            HttpResponse<String> reject = send(env, "POST", "/api/v1/mall/admin/member-coupon-grants", adminToken,
                    new JsonObject().put("idempotencyKey", "f2-batch-expired").put("templateId", tplExpired)
                            .put("targetType", "MEMBERS").put("targetIds", new JsonArray().add(mA)), null);
            assertEquals(409, reject.statusCode(), reject.body());
            assertEquals("MALL_COUPON_TEMPLATE_UNAVAILABLE", new JsonObject(reject.body()).getString("errorCode"));
            assertEquals(0L, countRows(env, "SELECT COUNT(*) AS c FROM mall_user_coupon WHERE template_id = ?",
                    Long.parseLong(tplExpired)));

            // Concurrency: batch issuance vs active claim on shared quota=2, per-member limit=1
            String tpl4 = createTemplate(env, adminToken, "F2_TPL_RACE", 2, 1);
            String group3 = createGroup(env, adminToken, "F2并发组", List.of(mA, mB, mC));
            String verifyToken = register(env, "13900134004", "F2会员D");
            String mD = memberId(env, verifyToken);
            JsonObject racePreview = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/member-coupon-grants/preview", adminToken,
                    new JsonObject().put("templateId", tpl4).put("targetType", "MEMBERS")
                            .put("targetIds", new JsonArray().add(mA).add(mB).add(mC)), null)).body());
            assertEquals(3, racePreview.getInteger("dedupedMemberCount"));
            CompletableFuture<HttpResponse<String>> batchFuture = CompletableFuture.supplyAsync(() -> {
                try {
                    return send(env, "POST", "/api/v1/mall/admin/member-coupon-grants", adminToken,
                            new JsonObject().put("idempotencyKey", "f2-race").put("templateId", tpl4)
                                    .put("targetType", "MEMBERS")
                                    .put("targetIds", new JsonArray().add(mA).add(mB).add(mC)), null);
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            HttpResponse<String> activeClaim = send(env, "POST", "/api/v1/mall/coupons/" + tpl4 + "/claim",
                    verifyToken, null, null);
            HttpResponse<String> batchResp = batchFuture.get();
            assertEquals(201, batchResp.statusCode(), batchResp.body());
            String raceBatch = new JsonObject(batchResp.body()).getJsonObject("batch").getString("batchNo");
            JsonObject raceResult = waitTerminal(env, adminToken, raceBatch);
            JsonObject raceSummary = raceResult.getJsonObject("batch");
            // The asynchronous worker may take both slots before D's HTTP request reaches MySQL.
            // Derive the only valid HTTP result from the committed grant rows, not thread timing.
            long activeIssued = countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_user_coupon WHERE template_id = ? AND member_id = ?",
                    Long.parseLong(tpl4), Long.parseLong(mD));
            assertTrue(activeIssued == 0L || activeIssued == 1L);
            assertEquals("PARTIAL_FAILED", raceSummary.getString("status"));
            assertEquals(2L - activeIssued, raceSummary.getLong("successCount"));
            assertEquals(1L + activeIssued, raceSummary.getLong("failedCount"));
            assertEquals(0, raceSummary.getInteger("skippedCount"));
            for (Object raw : raceResult.getJsonArray("items")) {
                JsonObject item = (JsonObject) raw;
                if ("FAILED".equals(item.getString("status"))) {
                    assertEquals("MALL_COUPON_QUOTA_EXCEEDED", item.getString("reasonCode"));
                } else {
                    assertEquals("SUCCESS", item.getString("status"));
                }
            }
            if (activeIssued == 1L) {
                assertEquals(201, activeClaim.statusCode(), activeClaim.body());
            } else {
                assertStatus(409, activeClaim);
                assertEquals("MALL_COUPON_QUOTA_EXCEEDED", new JsonObject(activeClaim.body()).getString("errorCode"));
            }
            long raceIssued = countRows(env, "SELECT COUNT(*) AS c FROM mall_user_coupon WHERE template_id = ?",
                    Long.parseLong(tpl4));
            assertEquals(2L, raceIssued, "the shared quota must be filled exactly once");
            assertEquals(raceIssued, countRows(env,
                    "SELECT issued_qty AS c FROM mall_coupon_template WHERE id = ?", Long.parseLong(tpl4)));
            for (String memberId : List.of(mA, mB, mC)) {
                assertTrue(countRows(env,
                        "SELECT COUNT(*) AS c FROM mall_user_coupon WHERE template_id = ? AND member_id = ?",
                        Long.parseLong(tpl4), Long.parseLong(memberId)) <= 1L);
            }
            // Keep deterministic active-claim success and rejection coverage regardless of who won the race.
            String single = createTemplate(env, adminToken, "F2_TPL_SINGLE", 1, 1);
            String claimPath = "/api/v1/mall/coupons/" + single + "/claim";
            assertStatus(201, send(env, "POST", claimPath, verifyToken, null, null));
            HttpResponse<String> exhausted = assertStatus(409, send(env, "POST", claimPath, aToken, null, null));
            assertEquals("MALL_COUPON_QUOTA_EXCEEDED", new JsonObject(exhausted.body()).getString("errorCode"));
            assertEquals(1L, countRows(env, "SELECT COUNT(*) AS c FROM mall_user_coupon WHERE template_id = ?",
                    Long.parseLong(single)));
            // Issued coupon visible via member my-coupons API (used by storefront & miniapp)
            JsonObject myCoupons = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/coupons/mine", aToken, null, null)).body());
            boolean hasTpl1Coupon = false;
            for (int i = 0; i < myCoupons.getJsonArray("items").size(); i++) {
                JsonObject uc = myCoupons.getJsonArray("items").getJsonObject(i);
                if (tpl1.equals(uc.getString("templateId")) && "AVAILABLE".equals(uc.getString("status"))) {
                    hasTpl1Coupon = true;
                }
            }
            assertTrue(hasTpl1Coupon, "granted coupon must be available in member coupon wallet");
        }
    }

    private JsonObject waitTerminal(TestEnvironment env, String adminToken, String batchNo) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline) {
            JsonObject detail = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/member-coupon-grants/" + batchNo, adminToken, null, null)).body());
            String status = detail.getJsonObject("batch").getString("status");
            if (!"PENDING".equals(status) && !"PROCESSING".equals(status)) {
                CONTRACT.validateResponse(OPS.get("mallAdminGetMemberCouponGrant"), detail);
                return detail;
            }
            Thread.sleep(80);
        }
        throw new AssertionError("Coupon grant batch did not reach terminal state: " + batchNo);
    }

    private String createTemplate(TestEnvironment env, String adminToken, String code, int quota, int perMember)
            throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/coupon-templates", adminToken,
                new JsonObject()
                        .put("templateCode", code)
                        .put("name", "F2定向券" + (code.endsWith("_1") ? "1" : code))
                        .put("discountType", "FIXED_AMOUNT")
                        .put("fundingParty", "PLATFORM")
                        .put("platformShareBps", 10000)
                        .put("thresholdCents", 1000)
                        .put("discountValue", 100)
                        .put("totalQuota", quota)
                        .put("perMemberLimit", perMember)
                        .put("validFrom", "2026-01-01T00:00:00.000Z")
                        .put("validTo", "2030-01-01T00:00:00.000Z"), null)).body()).getString("id");
    }

    private String createGroup(TestEnvironment env, String adminToken, String name, List<String> memberIds)
            throws Exception {
        String groupId = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/member-groups",
                adminToken, new JsonObject().put("name", name), null)).body()).getString("id");
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/member-groups/" + groupId + "/bindings",
                adminToken, new JsonObject().put("action", "ADD").put("memberIds", new JsonArray(memberIds)), null));
        return groupId;
    }

    private String createTag(TestEnvironment env, String adminToken, String name, List<String> memberIds)
            throws Exception {
        String tagId = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/member-tags",
                adminToken, new JsonObject().put("name", name), null)).body()).getString("id");
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/member-tags/" + tagId + "/bindings",
                adminToken, new JsonObject().put("action", "ADD").put("memberIds", new JsonArray(memberIds)), null));
        return tagId;
    }

    private String memberId(TestEnvironment env, String token) throws Exception {
        return new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/members/me", token, null, null)).body())
                .getString("id");
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token,
                                      JsonObject body, String tenantHeader) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + env.port + path)).timeout(Duration.ofSeconds(15));
        if (token != null && !token.isBlank()) builder.header("Authorization", "Bearer " + token);
        if (tenantHeader != null && !tenantHeader.isBlank()) builder.header("X-Tenant-Id", tenantHeader);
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
        var rows = await(env.setup.preparedQuery(sql).execute(io.vertx.sqlclient.Tuple.wrap(args))).iterator();
        return rows.hasNext() ? rows.next().getLong("c") : 0L;
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword), null)).body())
                .getString("accessToken");
    }

    private String register(TestEnvironment env, String mobile, String nickname) throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile).put("password", "Pass123456!").put("nickname", nickname)
                .put("channel", "H5"), null));
        return new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/auth/login", null,
                new JsonObject().put("mobile", mobile).put("password", "Pass123456!")
                        .put("channel", "H5"), null)).body()).getString("accessToken");
    }
}
