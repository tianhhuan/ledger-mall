package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2b2c.MallB2b2cExtension;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase F4:
 * spec templates save/apply/preview matrix with duplicate rejection and immutable existing SKU snapshots,
 * copy-to-draft isolation from inventory/sales/audit/activity bindings, and batch sale-status per-item
 * feedback preserving audit rules, force off-shelf guard, optimistic version conflict and merchant scope isolation.
 */
final class MallPhaseF4RealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-payment-hmac-secret-32-bytes";
    private static final Contract CONTRACT = Contract.load(List.of(
            "META-INF/contracts/mall-core.json",
            "META-INF/contracts/mall-b2b2c.json"));
    private static final Map<String, Contract.Operation> OPS = CONTRACT.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Test
    void specTemplatesMatrixCopyDraftAndBatchSaleStatus(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        try (var env = new TestEnvironment(tempDir.resolve("f4"))) {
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

            String admin = loginAdmin(env);
            String catId = createCategory(env, admin, "F4_CAT", "F4商品");
            String merchantToken = onboardAndLoginMerchant(env, admin, "F4_M1", "F4店铺", "f4_owner");
            String merchantId = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/me", merchantToken, null)).body())
                    .getJsonObject("merchant").getString("merchantId");

            // Admin creates global spec template + previews matrix
            JsonObject tpl = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/spec-templates",
                    admin, new JsonObject().put("name", "F4服装模板").put("dimensions", new JsonArray()
                            .add(dim("颜色", "黑", "白")).add(dim("尺码", "S", "M"))), null)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminCreateSpecTemplate"), tpl);
            String tplId = tpl.getString("id");
            JsonObject preview = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/spec-templates/preview", admin,
                    new JsonObject().put("templateId", tplId), null)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminPreviewSpecMatrix"), preview);
            assertEquals(4, preview.getInteger("combinationCount"));
            for (int i = 0; i < 4; i++) assertNotNull(preview.getJsonArray("items").getJsonObject(i).getString("specKey"));
            // Duplicate values rejected
            assertEquals(400, send(env, "POST", "/api/v1/mall/admin/spec-templates/preview", admin,
                    new JsonObject().put("dimensions", new JsonArray().add(dim("颜色", "黑", "黑"))), null).statusCode());

            // Merchant creates own template; list includes global + own; merchant cannot edit global
            JsonObject mTpl = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/spec-templates",
                    merchantToken, new JsonObject().put("name", "F4店铺模板").put("dimensions",
                            new JsonArray().add(dim("容量", "128G", "256G"))), null)).body());
            JsonObject mTplList = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/spec-templates", merchantToken, null)).body());
            assertEquals(2, mTplList.getJsonArray("items").size());
            assertEquals(401, send(env, "PUT", "/api/v1/mall/admin/spec-templates/" + tplId, merchantToken,
                    new JsonObject().put("name", "hack").put("dimensions",
                            new JsonArray().add(dim("颜色", "红"))), null).statusCode());

            // Duplicate SKU spec combinations rejected on SPU create
            HttpResponse<String> dupSpu = send(env, "POST", "/api/v1/mall/admin/spus", admin,
                    new JsonObject().put("spuCode", "F4_DUP").put("categoryId", catId)
                            .put("title", "重复规格").put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray()
                                    .add(sku("F4_DUP_1", "标准", 1000, 5, Map.of("颜色", "黑")))
                                    .add(sku("F4_DUP_2", "标准", 1200, 5, Map.of("颜色", "黑")))), null);
            assertEquals(400, dupSpu.statusCode(), dupSpu.body());
            assertTrue(new JsonObject(dupSpu.body()).getString("message").contains("Duplicate SKU specification"));

            // Merchant creates and publishes SPU with 2 SKUs; admin approves
            HttpResponse<String> mSpuResp = send(env, "POST", "/api/v1/mall/merchant/spus", merchantToken,
                    new JsonObject().put("spuCode", "F4_MSPU").put("categoryId", catId)
                            .put("title", "F4店铺商品").put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray()
                                    .add(sku("F4_M_1", "黑色S", 5000, 10, Map.of("颜色", "黑", "尺码", "S")))
                                    .add(sku("F4_M_2", "白色M", 6000, 10, Map.of("颜色", "白", "尺码", "M")))), null);
            assertStatus(201, mSpuResp);
            JsonObject mDetail = new JsonObject(mSpuResp.body());
            String srcSpuId = mDetail.getJsonObject("spu").getString("id");
            String srcSku1 = mDetail.getJsonArray("skus").getJsonObject(0).getString("id");
            String srcSku2 = mDetail.getJsonArray("skus").getJsonObject(1).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + srcSpuId + "/publish",
                    merchantToken, null));
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + srcSpuId + "/audit", admin,
                    new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));

            // Template update must not modify existing SKU spec snapshots
            JsonObject updatedTpl = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/admin/spec-templates/" + tplId, admin,
                    new JsonObject().put("name", "F4服装模板v2").put("dimensions",
                            new JsonArray().add(dim("颜色", "红"))), null)).body());
            assertEquals(2, updatedTpl.getLong("version"));
            JsonObject sourceAfterTpl = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/spus/" + srcSpuId, merchantToken, null)).body());
            assertEquals("黑", sourceAfterTpl.getJsonArray("skus").getJsonObject(0)
                    .getJsonObject("spec").getString("颜色"));

            // Seed source stock/sold, bind seckill activity, then copy as draft
            await(env.setup.preparedQuery(
                    "UPDATE mall_inventory SET available_qty = 7, reserved_qty = 1, sold_qty = 3 WHERE sku_id = ?")
                    .execute(Tuple.of(Long.parseLong(srcSku1))));
            JsonObject seckill = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/seckill/activities", admin,
                    new JsonObject().put("merchantId", merchantId).put("title", "F4秒杀")
                            .put("startAt", "2026-01-01T00:00:00.000Z")
                            .put("endAt", "2030-01-01T00:00:00.000Z")
                            .put("status", "ACTIVE"), null)).body());
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/seckill/activities/"
                    + seckill.getJsonObject("activity").getString("id") + "/items", admin,
                    new JsonObject().put("skuId", srcSku1).put("seckillPriceCents", 4000)
                            .put("totalStock", 5).put("onceLimit", 1).put("userTotalLimit", 1), null));

            JsonObject copied = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/spus/" + srcSpuId + "/copy", merchantToken,
                    new JsonObject().put("spuCode", "F4_MCOPY").put("title", "F4复制草稿"), null)).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantCopySpuDraft"), copied);
            String copySpuId = copied.getJsonObject("spu").getString("id");
            assertEquals("F4_MCOPY", copied.getJsonObject("spu").getString("spuCode"));
            assertEquals("DRAFT", copied.getJsonObject("spu").getString("saleStatus"));
            assertEquals("NOT_SUBMITTED", copied.getJsonObject("spu").getString("auditStatus"));
            assertEquals(2, copied.getJsonArray("skus").size());
            for (int i = 0; i < 2; i++) {
                JsonObject cSku = copied.getJsonArray("skus").getJsonObject(i);
                assertNotEquals(srcSku1, cSku.getString("id"));
                assertNotEquals(srcSku2, cSku.getString("id"));
                assertEquals(0L, cSku.getLong("availableQty"));
                assertEquals(0L, cSku.getLong("reservedQty"));
                assertEquals(0L, cSku.getLong("soldQty"));
            }
            assertEquals(0L, countRows(env, "SELECT COUNT(*) AS c FROM mall_seckill_item WHERE spu_id = ?",
                    Long.parseLong(copySpuId)));
            assertEquals(0L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_inventory_log WHERE sku_id IN (SELECT id FROM mall_sku WHERE spu_id = ?)",
                    Long.parseLong(copySpuId)));
            // Source untouched
            assertEquals(7L, countRows(env, "SELECT available_qty AS c FROM mall_inventory WHERE sku_id = ?",
                    Long.parseLong(srcSku1)));

            // Batch sale status: self-operated cross-store item + stale version + success + force off-shelf guard
            HttpResponse<String> selfSpuResp = send(env, "POST", "/api/v1/mall/admin/spus", admin,
                    new JsonObject().put("spuCode", "F4_SELF").put("categoryId", catId)
                            .put("title", "自营商品").put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(sku("F4_SELF_S", "标准", 3000, 5, Map.of("款", "A")))), null);
            assertStatus(201, selfSpuResp);
            String selfSpuId = new JsonObject(selfSpuResp.body()).getJsonObject("spu").getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + selfSpuId + "/publish", admin, null));
            // Create another merchant SPU approved & on sale for batch success + stale version
            JsonObject spuB = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/spus", admin,
                    new JsonObject().put("spuCode", "F4_B").put("categoryId", catId)
                            .put("merchantId", merchantId).put("title", "策略商品B").put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(sku("F4_B_S", "标准", 4000, 5, Map.of("款", "B")))), null)).body());
            String spuBId = spuB.getJsonObject("spu").getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuBId + "/publish", admin, null));
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuBId + "/audit", admin,
                    new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));
            // Force off-shelf on a third merchant SPU
            JsonObject spuC = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/spus",
                    merchantToken, new JsonObject().put("spuCode", "F4_C").put("categoryId", catId)
                            .put("title", "违规商品C").put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(sku("F4_C_S", "标准", 4000, 5, Map.of("款", "C")))), null)).body());
            String spuCId = spuC.getJsonObject("spu").getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuCId + "/publish",
                    merchantToken, null));
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuCId + "/audit", admin,
                    new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuCId + "/sale-status", admin,
                    new JsonObject().put("saleStatus", "FORCE_OFF_SHELF")));

            JsonObject bBefore = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/spus/" + spuBId, merchantToken, null)).body());
            long bVersion = bBefore.getJsonObject("spu").getLong("version");
            JsonObject batchOk = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/spus/batch-sale-status", merchantToken,
                    new JsonObject().put("saleStatus", "OFF_SALE").put("items", new JsonArray()
                            .add(new JsonObject().put("spuId", spuBId).put("expectedVersion", bVersion))
                            .add(new JsonObject().put("spuId", selfSpuId))), null)).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantBatchChangeSpuSaleStatus"), batchOk);
            assertEquals(1, batchOk.getInteger("successCount"));
            assertEquals(1, batchOk.getInteger("failedCount"));
            JsonArray batchItems = batchOk.getJsonArray("items");
            boolean foundBudgetSuccess = false;
            boolean foundScopeFailure = false;
            for (int i = 0; i < batchItems.size(); i++) {
                JsonObject it = batchItems.getJsonObject(i);
                if (spuBId.equals(it.getString("spuId"))) {
                    assertTrue(it.getBoolean("success"));
                    foundBudgetSuccess = true;
                }
                if (selfSpuId.equals(it.getString("spuId"))) {
                    assertFalse(it.getBoolean("success"));
                    assertEquals("MALL_MERCHANT_SCOPE_DENIED", it.getString("errorCode"));
                    foundScopeFailure = true;
                }
            }
            assertTrue(foundBudgetSuccess && foundScopeFailure);
            JsonObject bAfter = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/spus/" + spuBId, merchantToken, null)).body());
            assertEquals("OFF_SALE", bAfter.getJsonObject("spu").getString("saleStatus"));
            assertTrue(bAfter.getJsonObject("spu").getLong("version") > bVersion);

            // Stale version conflict and force off-shelf guard per-item failures (merchant + admin)
            JsonObject batchConflicts = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/spus/batch-sale-status", merchantToken,
                    new JsonObject().put("saleStatus", "ON_SALE").put("items", new JsonArray()
                            .add(new JsonObject().put("spuId", spuCId))
                            .add(new JsonObject().put("spuId", spuBId).put("expectedVersion", 1))), null)).body());
            assertEquals(0, batchConflicts.getInteger("successCount"));
            assertEquals(2, batchConflicts.getInteger("failedCount"));
            for (int i = 0; i < batchConflicts.getJsonArray("items").size(); i++) {
                JsonObject it = batchConflicts.getJsonArray("items").getJsonObject(i);
                assertFalse(it.getBoolean("success"));
                if (spuCId.equals(it.getString("spuId"))) {
                    assertEquals("MALL_SPU_EDIT_NOT_ALLOWED", it.getString("errorCode"));
                } else {
                    assertEquals("MALL_OPTIMISTIC_LOCK_CONFLICT", it.getString("errorCode"));
                    assertNotNull(it.getInteger("currentVersion"));
                }
            }
            JsonObject adminBatchForce = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/spus/batch-sale-status", admin,
                    new JsonObject().put("saleStatus", "ON_SALE").put("items", new JsonArray()
                            .add(new JsonObject().put("spuId", spuCId))), null)).body());
            assertEquals(1, adminBatchForce.getInteger("failedCount"));
            assertEquals("MALL_SPU_EDIT_NOT_ALLOWED", adminBatchForce.getJsonArray("items")
                    .getJsonObject(0).getString("errorCode"));
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuBId + "/sale-status", admin,
                    new JsonObject().put("saleStatus", "OFF_SALE")));
        }
    }

    private static JsonObject dim(String name, String... values) {
        return new JsonObject().put("name", name).put("values", new JsonArray(List.of(values)));
    }

    private static JsonObject sku(String code, String name, long price, long stock, Map<String, Object> spec) {
        return new JsonObject().put("skuCode", code).put("skuName", name)
                .put("spec", new JsonObject(spec)).put("salePriceCents", price).put("initialStock", stock);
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

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token,
                                      JsonObject body, String ignoredTenantHeader) throws Exception {
        return send(env, method, path, token, body);
    }

    private static HttpResponse<String> assertStatus(int expected, HttpResponse<String> response) {
        assertEquals(expected, response.statusCode(), response.body());
        return response;
    }

    private static long countRows(TestEnvironment env, String sql, Object... args) throws Exception {
        var rows = await(env.setup.preparedQuery(sql).execute(Tuple.wrap(args))).iterator();
        return rows.next().getLong("c");
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword))).body())
                .getString("accessToken");
    }

    private String createCategory(TestEnvironment env, String adminToken, String code, String name) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", "0").put("categoryCode", code).put("name", name))).body())
                .getString("id");
    }

    private String onboardAndLoginMerchant(TestEnvironment env, String adminToken, String code,
                                           String name, String username) throws Exception {
        JsonObject app = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/b2b2c/onboarding/applications", null, new JsonObject()
                        .put("idempotencyKey", "f4-app-" + UUID.randomUUID())
                        .put("merchantCode", code).put("merchantName", name)
                        .put("businessLicenseNo", "LIC-" + code).put("contactName", "联系人")
                        .put("contactMobile", "13800138000")
                        .put("settlementBankName", "招商银行")
                        .put("settlementBankAccountHolder", name)
                        .put("settlementBankAccountNo", "6214830011223344")
                        .put("ownerUsername", username).put("ownerPassword", "Merchant123!"))).body());
        String appNo = app.getJsonObject("application").getString("applicationNo");
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/merchants/applications/" + appNo + "/review",
                adminToken, new JsonObject().put("decision", "APPROVE").put("reviewRemark", "ok")));
        return new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/auth/login", null,
                new JsonObject().put("username", username).put("password", "Merchant123!"))).body())
                .getString("accessToken");
    }
}
