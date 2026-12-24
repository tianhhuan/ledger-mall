package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.extension.MallExtension;
import io.ledgermall.extension.MockPaymentGateway;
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

/**
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase F1:
 * member tags/groups, batch bindings with audit & duplicate-safe counts, tag delete protection,
 * consumption net summary with partial refund, masking, cross-tenant rejection and B2B2C B2C-endpoint absence.
 */
final class MallPhaseF1RealDbTest {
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
    void segmentationAuditDuplicateBindingsDeleteGuardSummaryMaskingAndTenantIsolation(@TempDir Path tempDir)
            throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");
        try (var env = new TestEnvironment(tempDir.resolve("f1-path-a"))) {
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
            String memberA = registerAndLoginMember(env, "13900135001", "F1会员A");
            String memberB = registerAndLoginMember(env, "13900135002", "F1会员B");
            JsonObject meA = new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/members/me",
                    memberA, null, null)).body());
            String memberAId = meA.getString("id");
            JsonObject meB = new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/members/me",
                    memberB, null, null)).body());
            String memberBId = meB.getString("id");

            // Create tag & group; batch bind with duplicates in payload; repeated bind must not double-count
            JsonObject tag = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/member-tags",
                    adminToken, new JsonObject().put("name", "高价值会员").put("color", "#0f766e"), null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminCreateMemberTag"), tag);
            String tagId = tag.getString("id");
            JsonObject group = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/member-groups",
                    adminToken, new JsonObject().put("name", "复购人群").put("description", "近90天复购"), null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminCreateMemberGroup"), group);
            String groupId = group.getString("id");

            JsonObject addTag = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/member-tags/" + tagId + "/bindings", adminToken,
                    new JsonObject().put("action", "ADD")
                            .put("memberIds", new JsonArray().add(memberAId).add(memberBId).add(memberAId)), null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminBatchBindMemberTag"), addTag);
            assertEquals(2, addTag.getInteger("requestedCount"));
            assertEquals(2, addTag.getInteger("addedCount"));
            assertEquals(0, addTag.getInteger("skippedCount"));
            assertNotNull(addTag.getString("auditId"));

            JsonObject replayTag = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/member-tags/" + tagId + "/bindings", adminToken,
                    new JsonObject().put("action", "ADD")
                            .put("memberIds", new JsonArray().add(memberAId).add(memberBId)), null)).body());
            assertEquals(0, replayTag.getInteger("addedCount"));
            assertEquals(2, replayTag.getInteger("skippedCount"));

            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/member-groups/" + groupId + "/bindings",
                    adminToken, new JsonObject().put("action", "ADD")
                            .put("memberIds", new JsonArray().add(memberBId)), null));
            JsonObject tags = new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/admin/member-tags",
                    adminToken, null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminListMemberTags"), tags);
            assertEquals(2L, tags.getJsonArray("items").getJsonObject(0).getLong("memberCount"));

            // Filter by tag/group, verify masked mobile
            JsonObject byTag = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/members?tagId=" + tagId + "&page=1&pageSize=20", adminToken, null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallListMembers"), byTag);
            assertEquals(2L, byTag.getLong("total"));
            String maskedMobile = byTag.getJsonArray("items").getJsonObject(0).getString("mobile");
            assertTrue(maskedMobile.contains("*") && !maskedMobile.equals("13900135001") && !maskedMobile.equals("13900135002"));
            JsonObject byGroup = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/members?groupId=" + groupId, adminToken, null, null)).body());
            assertEquals(1L, byGroup.getLong("total"));
            assertEquals(memberBId, byGroup.getJsonArray("items").getJsonObject(0).getString("id"));

            // Audit logs record actor & target & counts
            JsonObject audits = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/member-audit-logs?targetType=TAG&targetId=" + tagId, adminToken, null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminListMemberAuditLogs"), audits);
            assertTrue(audits.getLong("total") >= 2L);
            JsonObject latestAudit = audits.getJsonArray("items").getJsonObject(0);
            assertNotNull(latestAudit.getString("actorId"));
            assertEquals("高价值会员", latestAudit.getString("targetName"));
            assertEquals(2, latestAudit.getJsonArray("memberIds").size());

            // Delete referenced tag/group blocked; unreferenced tag can delete
            HttpResponse<String> delUsedTag = send(env, "DELETE", "/api/v1/mall/admin/member-tags/" + tagId, adminToken, null, null);
            assertEquals(409, delUsedTag.statusCode(), delUsedTag.body());
            assertEquals("MALL_MEMBER_TAG_IN_USE", new JsonObject(delUsedTag.body()).getString("errorCode"));
            JsonObject tempTag = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/member-tags",
                    adminToken, new JsonObject().put("name", "临时标签"), null)).body());
            JsonObject deleted = new JsonObject(assertStatus(200, send(env, "DELETE",
                    "/api/v1/mall/admin/member-tags/" + tempTag.getString("id"), adminToken, null, null)).body());
            assertTrue(deleted.getBoolean("deleted"));

            // Cross-tenant rejection: another tenant cannot see member detail or bind member
            assertEquals(404, send(env, "GET", "/api/v1/mall/admin/members/" + memberAId,
                    adminToken, null, "tenant-other").statusCode());
            JsonObject otherTag = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/member-tags",
                    adminToken, new JsonObject().put("name", "他租户标签"), "tenant-other")).body());
            assertEquals(404, send(env, "POST",
                    "/api/v1/mall/admin/member-tags/" + otherTag.getString("id") + "/bindings", adminToken,
                    new JsonObject().put("action", "ADD").put("memberIds", new JsonArray().add(memberAId)),
                    "tenant-other").statusCode());

            // Partial refund sample -> summary net reconciles with order list
            String catId = createCategory(env, adminToken, "F1_CAT", "F1分类");
            JsonObject spu = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/spus",
                    adminToken, new JsonObject()
                            .put("spuCode", "SPU-F1-1")
                            .put("categoryId", catId)
                            .put("title", "F1套装")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(new JsonObject()
                                    .put("skuCode", "SKU-F1-1").put("skuName", "标准")
                                    .put("spec", new JsonObject().put("size", "M"))
                                    .put("salePriceCents", 10000).put("initialStock", 10))), null)).body());
            String spuId = spu.getJsonObject("spu").getString("id");
            String skuId = spu.getJsonArray("skus").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish", adminToken, null, null));

            JsonObject placed = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberA, new JsonObject()
                            .put("idempotencyKey", "f1-order-1")
                            .put("payChannel", "MOCK_GATEWAY")
                            .put("receiverName", "买家A")
                            .put("receiverMobile", "13900135001")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", 2))), null)).body());
            String payNo = placed.getJsonObject("payOrder").getString("payOrderNo");
            JsonObject ord = placed.getJsonArray("orders").getJsonObject(0);
            String orderNo = ord.getJsonObject("order").getString("orderNo");
            String itemId = ord.getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(200, sendSignedCallback(env, "MOCK_GATEWAY", new JsonObject()
                    .put("payOrderNo", payNo).put("gatewayTradeNo", "GW-F1-1")
                    .put("paidAmountCents", 20000L).put("currency", "CNY").put("status", "SUCCEEDED")));
            assertStatus(201, send(env, "POST", "/api/v1/mall/admin/orders/" + orderNo + "/shipments",
                    adminToken, new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰")
                            .put("trackingNo", "SF-F1-1")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", itemId).put("quantity", 2))), null));
            assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + orderNo + "/complete", memberA, null, null));

            // Claim a valid coupon to verify coupon list & summary counts
            JsonObject tpl = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/coupon-templates",
                    adminToken, new JsonObject()
                            .put("templateCode", "F1_CPN").put("name", "F1优惠券")
                            .put("discountType", "FIXED_AMOUNT").put("fundingParty", "PLATFORM")
                            .put("platformShareBps", 10000).put("thresholdCents", 1000)
                            .put("discountValue", 100).put("totalQuota", 10).put("perMemberLimit", 2)
                            .put("validFrom", "2026-01-01T00:00:00.000Z")
                            .put("validTo", "2030-01-01T00:00:00.000Z"), null)).body());
            assertStatus(201, send(env, "POST", "/api/v1/mall/coupons/" + tpl.getString("id") + "/claim",
                    memberA, null, null));

            JsonObject asApplied = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/after-sales",
                    memberA, new JsonObject()
                            .put("idempotencyKey", "f1-as-1").put("orderNo", orderNo)
                            .put("afterSaleType", "REFUND_ONLY").put("reasonCode", "BUYER_CHANGE")
                            .put("refundShippingCents", 0)
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", itemId).put("quantity", 1))), null)).body());
            String asNo = asApplied.getJsonObject("afterSale").getString("afterSaleNo");
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/after-sales/" + asNo + "/arbitrate",
                    adminToken, new JsonObject().put("decision", "APPROVE").put("remark", "部分退款"), null));

            JsonObject detail = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/members/" + memberAId, adminToken, null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminGetMemberDetail"), detail);
            assertTrue(detail.getJsonObject("member").getString("mobile").contains("****"));
            JsonObject summary = detail.getJsonObject("summary");
            assertEquals(1L, summary.getLong("orderCount"));
            assertEquals(1L, summary.getLong("paidOrderCount"));
            assertEquals(20000L, summary.getLong("paidAmountCents"));
            assertEquals(10000L, summary.getLong("refundedAmountCents"));
            assertEquals(10000L, summary.getLong("netPaidAmountCents"));
            assertEquals(1L, summary.getLong("afterSaleCount"));
            assertEquals(1L, summary.getLong("couponCount"));
            assertEquals(1L, summary.getLong("availableCouponCount"));

            JsonObject orders = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/members/" + memberAId + "/orders?page=1&pageSize=10", adminToken, null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminListMemberOrders"), orders);
            JsonObject orderRow = orders.getJsonArray("items").getJsonObject(0);
            assertEquals(20000L, orderRow.getLong("payableAmountCents"));
            assertEquals(10000L, orderRow.getLong("refundedAmountCents"));
            assertEquals(10000L, orderRow.getLong("netPaidAmountCents"));
            assertFalse(orderRow.containsKey("receiverMobile"));

            JsonObject afterSales = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/members/" + memberAId + "/after-sales?page=1&pageSize=10", adminToken, null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminListMemberAfterSales"), afterSales);
            assertEquals(1L, afterSales.getLong("total"));

            JsonObject coupons = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/members/" + memberAId + "/coupons", adminToken, null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminListMemberCoupons"), coupons);
            assertEquals(1, coupons.getJsonArray("items").size());
        }
    }

    @Test
    void pathBDoesNotExposeB2cLoyaltyEndpoints(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        try (var env = new TestEnvironment(tempDir.resolve("f1-path-b"))) {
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
            String adminToken = loginAdmin(env);
            String member = registerAndLoginMember(env, "13900135003", "F1路径B会员");
            JsonObject me = new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/members/me",
                    member, null, null)).body());
            String memberId = me.getString("id");
            assertEquals(404, send(env, "GET", "/api/v1/mall/admin/b2c/members/" + memberId + "/loyalty",
                    adminToken, null, null).statusCode());
            JsonObject detail = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/members/" + memberId, adminToken, null, null)).body());
            assertNotNull(detail.getJsonObject("summary"));
        }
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

    private HttpResponse<String> sendSignedCallback(TestEnvironment env, String channel, JsonObject payload)
            throws Exception {
        String rawBody = payload.encode();
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port
                        + "/api/v1/mall/payments/callback/" + channel))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header(MockPaymentGateway.SIGNATURE_HEADER, MockPaymentGateway.sign(PAYMENT_SECRET, rawBody))
                .POST(HttpRequest.BodyPublishers.ofString(rawBody)).build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> assertStatus(int expected, HttpResponse<String> response) {
        assertEquals(expected, response.statusCode(), response.body());
        return response;
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword), null)).body())
                .getString("accessToken");
    }

    private String registerAndLoginMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile).put("password", "Pass123456!").put("nickname", nickname)
                .put("channel", "H5"), null));
        return new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/auth/login", null,
                new JsonObject().put("mobile", mobile).put("password", "Pass123456!")
                        .put("channel", "H5"), null)).body()).getString("accessToken");
    }

    private String createCategory(TestEnvironment env, String adminToken, String code, String name) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", "0").put("categoryCode", code).put("name", name), null)).body())
                .getString("id");
    }
}
