package io.ledgermall.itests;

import io.adminplatform.api.AdminExtension;
import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.MySqlPools;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2b2c.B2b2cGovernancePolicy;
import io.ledgermall.b2b2c.B2b2cMerchantScopePolicy;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.core.command.AddSkuCommand;
import io.ledgermall.core.command.AdjustInventoryCommand;
import io.ledgermall.core.command.AuditSpuCommand;
import io.ledgermall.core.command.CreateSkuSpec;
import io.ledgermall.core.command.CreateSpuCommand;
import io.ledgermall.core.command.UpdateSpuCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AuditDecision;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.SaleStatus;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.ProductService;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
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
    void pathAB2cEndToEndMemberAuthCatalogAutoApproveAndInventory(@TempDir Path tempDir) throws Exception {
        runDualPathLoop(tempDir.resolve("b2c"),
                List.of(new LedgerAdminExtension(), new MallB2cExtension(), new MallExtension()),
                "mall-b2c", "mall-b2b2c", "13800138001", false);
    }

    @Test
    void pathBB2b2cEndToEndMemberAuthCatalogAuditAndMerchantIsolation(@TempDir Path tempDir) throws Exception {
        runDualPathLoop(tempDir.resolve("b2b2c"),
                List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension()),
                "mall-b2b2c", "mall-b2c", "13800138002", true);
    }

    private void runDualPathLoop(Path artifacts, List<AdminExtension> extensions,
                                 String expectedStrategyKey, String absentStrategyKey,
                                 String mobile, boolean b2b2cMode) throws Exception {
        TestEnvironment.requireServices();
        Path migrationsModuleDir = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrationsDir = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");
        Path b2b2cMigrationsDir = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        try (var env = new TestEnvironment(artifacts)) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", migrationsModuleDir);
            if (b2b2cMode) {
                env.migrateModule("mall-b2b2c", b2b2cMigrationsDir);
            } else {
                env.migrateModule("mall-b2c", b2cMigrationsDir);
            }

            // Verify self-operated default merchant seeded in V001.
            assertEquals("SELF_DEFAULT", env.sqlString("SELECT merchant_code FROM mall_merchant WHERE id = 1"));
            assertEquals("ACTIVE", env.sqlString("SELECT status FROM mall_merchant WHERE id = 1"));

            if (b2b2cMode) {
                await(env.setup.query("""
                        INSERT INTO mall_merchant (id, tenant_id, merchant_code, merchant_name, merchant_type, status)
                        VALUES (2, 'default', 'MCH_2', '第三方商家二号', 'THIRD_PARTY', 'ACTIVE')
                        """).execute());
            }

            // Disable captcha for deterministic B-end admin login in test.
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            String mallSecret = "mall-jwt-secret-" + env.suffix + "-" + env.suffix;
            var extraSettings = new java.util.LinkedHashMap<String, String>();
            extraSettings.put("MYSQL_POOL_SIZE", "2");
            extraSettings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            extraSettings.put("APP_MODULE_MALL_JWT_SECRET", mallSecret);
            extraSettings.put("APP_MODULE_MALL_BCRYPT_COST", "4");
            if (b2b2cMode) {
                extraSettings.put("APP_MODULE_MALL_MERCHANT_JWT_SECRET",
                        "merchant-jwt-secret-" + env.suffix + "-" + env.suffix);
                extraSettings.put("APP_MODULE_MALL_MERCHANT_CRYPTO_KEY",
                        java.util.Base64.getEncoder().encodeToString(
                                "0123456789abcdef0123456789abcdef".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            }
            var cfg = env.config(env.port, false, extraSettings);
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

            // 2. Slice 1.1 C-end member auth + dual-realm isolation + freeze kickout.
            verifyMemberAuthAndDualRealm(env, adminToken, mobile);

            // 3. Slice 1.2 Category hierarchy, materialized path, optimistic lock, and disabled-parent tree isolation.
            String activeLeafCatId = verifyCategoryLifecycle(env, adminToken);

            // 4. Slice 1.2 Dual-path Product Governance & Inventory HTTP E2E.
            if (!b2b2cMode) {
                verifyB2cProductAndInventoryFlow(env, adminToken, activeLeafCatId);
            } else {
                verifyB2b2cProductGovernanceAndIsolation(env, cfg, adminToken, activeLeafCatId);
            }
        }
    }

    private void verifyMemberAuthAndDualRealm(TestEnvironment env, String adminToken, String mobile) throws Exception {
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

        HttpResponse<String> logoutResp = send(env, "POST", "/api/v1/mall/auth/logout", mallToken1, null);
        assertEquals(200, logoutResp.statusCode(), logoutResp.body());
        CONTRACT.validateResponse(OPS.get("mallLogoutMember"), new JsonObject(logoutResp.body()));
        assertEquals(401, send(env, "GET", "/api/v1/mall/members/me", mallToken1, null).statusCode());

        HttpResponse<String> login2Resp = send(env, "POST", "/api/v1/mall/auth/login", null, loginBody);
        assertEquals(200, login2Resp.statusCode(), login2Resp.body());
        String mallToken2 = new JsonObject(login2Resp.body()).getString("accessToken");

        assertEquals(401, send(env, "GET", "/api/v1/mall/members/me", adminToken, null).statusCode());
        assertEquals(401, send(env, "GET", "/api/v1/mall/admin/members", mallToken2, null).statusCode());

        HttpResponse<String> listResp = send(env, "GET", "/api/v1/mall/admin/members?mobile=" + mobile,
                adminToken, null);
        assertEquals(200, listResp.statusCode(), listResp.body());
        JsonObject page = new JsonObject(listResp.body());
        CONTRACT.validateResponse(OPS.get("mallListMembers"), page);
        assertEquals(1L, page.getLong("total"));
        assertEquals(memberId, page.getJsonArray("items").getJsonObject(0).getString("id"));

        HttpResponse<String> freezeResp = send(env, "POST", "/api/v1/mall/admin/members/" + memberId + "/status",
                adminToken, new JsonObject().put("status", "FROZEN"));
        assertEquals(200, freezeResp.statusCode(), freezeResp.body());
        JsonObject frozen = new JsonObject(freezeResp.body());
        CONTRACT.validateResponse(OPS.get("mallUpdateMemberStatus"), frozen);
        assertEquals("FROZEN", frozen.getString("status"));
        assertEquals(2L, frozen.getLong("tokenVersion"));

        assertEquals(401, send(env, "GET", "/api/v1/mall/members/me", mallToken2, null).statusCode());
        assertEquals(403, send(env, "POST", "/api/v1/mall/auth/login", null, loginBody).statusCode());
    }

    private String verifyCategoryLifecycle(TestEnvironment env, String adminToken) throws Exception {
        // Level 1 -> Level 2 -> Level 3
        HttpResponse<String> c1Resp = send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", "0").put("categoryCode", "CAT_L1").put("name", "数码电器").put("sortOrder", 1));
        assertEquals(201, c1Resp.statusCode(), c1Resp.body());
        JsonObject c1 = new JsonObject(c1Resp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminCreateCategory"), c1);
        String c1Id = c1.getString("id");
        assertEquals(1, c1.getInteger("level"));
        assertEquals("/" + c1Id + "/", c1.getString("path"));

        // Duplicate code -> 409
        assertEquals(409, send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", "0").put("categoryCode", "CAT_L1").put("name", "重复")).statusCode());

        HttpResponse<String> c2Resp = send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", c1Id).put("categoryCode", "CAT_L2").put("name", "智能手机").put("sortOrder", 2));
        assertEquals(201, c2Resp.statusCode(), c2Resp.body());
        JsonObject c2 = new JsonObject(c2Resp.body());
        String c2Id = c2.getString("id");
        assertEquals(2, c2.getInteger("level"));
        assertEquals("/" + c1Id + "/" + c2Id + "/", c2.getString("path"));

        HttpResponse<String> c3Resp = send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", c2Id).put("categoryCode", "CAT_L3").put("name", "旗舰手机").put("sortOrder", 1));
        assertEquals(201, c3Resp.statusCode(), c3Resp.body());
        JsonObject c3 = new JsonObject(c3Resp.body());
        String c3Id = c3.getString("id");
        assertEquals(3, c3.getInteger("level"));
        assertEquals("/" + c1Id + "/" + c2Id + "/" + c3Id + "/", c3.getString("path"));

        // Level 4 rejected -> 400
        assertEquals(400, send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", c3Id).put("categoryCode", "CAT_L4").put("name", "超深类目")).statusCode());

        // Disabled parent hides active child in C-end tree
        JsonObject disabledRoot = new JsonObject(send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", "0").put("categoryCode", "CAT_HIDDEN").put("name", "隐藏父类").put("sortOrder", 9)).body());
        String hiddenRootId = disabledRoot.getString("id");
        assertEquals(201, send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", hiddenRootId).put("categoryCode", "CAT_HIDDEN_CHILD").put("name", "隐藏子类")).statusCode());

        HttpResponse<String> disableResp = send(env, "PUT", "/api/v1/mall/admin/categories/" + hiddenRootId, adminToken,
                new JsonObject().put("name", "隐藏父类-停用").put("sortOrder", 9).put("status", "DISABLED").put("version", 1));
        assertEquals(200, disableResp.statusCode(), disableResp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminUpdateCategory"), new JsonObject(disableResp.body()));

        // Stale optimistic lock version -> 409
        assertEquals(409, send(env, "PUT", "/api/v1/mall/admin/categories/" + hiddenRootId, adminToken,
                new JsonObject().put("name", "旧版本冲突").put("sortOrder", 9).put("status", "ACTIVE").put("version", 1)).statusCode());

        // Admin list contains all 5 categories
        HttpResponse<String> adminCatsResp = send(env, "GET", "/api/v1/mall/admin/categories", adminToken, null);
        assertEquals(200, adminCatsResp.statusCode(), adminCatsResp.body());
        JsonObject adminCats = new JsonObject(adminCatsResp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminListCategories"), adminCats);
        assertEquals(5, adminCats.getJsonArray("items").size());

        // Storefront active tree exposes only CAT_L1 -> CAT_L2 -> CAT_L3
        HttpResponse<String> storeTreeResp = send(env, "GET", "/api/v1/mall/categories", null, null);
        assertEquals(200, storeTreeResp.statusCode(), storeTreeResp.body());
        JsonObject storeTree = new JsonObject(storeTreeResp.body());
        CONTRACT.validateResponse(OPS.get("mallListStoreCategories"), storeTree);
        JsonArray roots = storeTree.getJsonArray("items");
        assertEquals(1, roots.size());
        JsonObject rootNode = roots.getJsonObject(0);
        assertEquals(c1Id, rootNode.getString("id"));
        assertEquals(c2Id, rootNode.getJsonArray("children").getJsonObject(0).getString("id"));
        assertEquals(c3Id, rootNode.getJsonArray("children").getJsonObject(0).getJsonArray("children").getJsonObject(0).getString("id"));

        return c3Id;
    }

    private void verifyB2cProductAndInventoryFlow(TestEnvironment env, String adminToken, String categoryId)
            throws Exception {
        // Create SPU with 1 SKU (initialStock = 10)
        JsonObject createReq = new JsonObject()
                .put("spuCode", "SPU-B2C-001")
                .put("categoryId", categoryId)
                .put("title", "LedgerPhone Pro")
                .put("subtitle", "B2C 自营旗舰")
                .put("itemType", "PHYSICAL")
                .put("skus", new JsonArray().add(new JsonObject()
                        .put("skuCode", "SKU-B2C-BLK-256")
                        .put("skuName", "黑色 256G")
                        .put("spec", new JsonObject().put("color", "black").put("storage", "256G"))
                        .put("salePriceCents", 599900)
                        .put("marketPriceCents", 649900)
                        .put("costPriceCents", 480000)
                        .put("weightGrams", 210)
                        .put("initialStock", 10)));

        HttpResponse<String> createResp = send(env, "POST", "/api/v1/mall/admin/spus", adminToken, createReq);
        assertEquals(201, createResp.statusCode(), createResp.body());
        JsonObject createdDetail = new JsonObject(createResp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminCreateSpu"), createdDetail);
        JsonObject spu = createdDetail.getJsonObject("spu");
        String spuId = spu.getString("id");
        assertEquals("1", spu.getString("merchantId"));
        assertEquals("DRAFT", spu.getString("saleStatus"));
        assertEquals("NOT_SUBMITTED", spu.getString("auditStatus"));
        String sku1Id = createdDetail.getJsonArray("skus").getJsonObject(0).getString("id");

        // Storefront returns 404 while DRAFT
        assertEquals(404, send(env, "GET", "/api/v1/mall/spus/" + spuId, null, null).statusCode());

        // Add second SKU + duplicate specHash conflict (reversed key order)
        HttpResponse<String> addSkuResp = send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/skus", adminToken,
                new JsonObject()
                        .put("skuCode", "SKU-B2C-WHT-512")
                        .put("skuName", "白色 512G")
                        .put("spec", new JsonObject().put("color", "white").put("storage", "512G"))
                        .put("salePriceCents", 699900)
                        .put("initialStock", 5));
        assertEquals(201, addSkuResp.statusCode(), addSkuResp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminAddSku"), new JsonObject(addSkuResp.body()));

        assertEquals(409, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/skus", adminToken,
                new JsonObject()
                        .put("skuCode", "SKU-B2C-DUP-SPEC")
                        .put("skuName", "重复规格")
                        .put("spec", new JsonObject().put("storage", "256G").put("color", "black"))
                        .put("salePriceCents", 599900)).statusCode());

        // Publish -> B2C AUTO_APPROVED -> ON_SALE + APPROVED
        HttpResponse<String> publishResp = send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish", adminToken, null);
        assertEquals(200, publishResp.statusCode(), publishResp.body());
        JsonObject published = new JsonObject(publishResp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminPublishSpu"), published);
        assertEquals("ON_SALE", published.getJsonObject("spu").getString("saleStatus"));
        assertEquals("APPROVED", published.getJsonObject("spu").getString("auditStatus"));
        assertEquals("SYSTEM", published.getJsonObject("spu").getString("auditedBy"));
        assertEquals(599900L, published.getJsonObject("spu").getLong("minPriceCents"));
        assertEquals(699900L, published.getJsonObject("spu").getLong("maxPriceCents"));

        // Storefront immediately visible
        HttpResponse<String> storeListResp = send(env, "GET", "/api/v1/mall/spus?categoryId=" + categoryId, null, null);
        assertEquals(200, storeListResp.statusCode(), storeListResp.body());
        JsonObject storePage = new JsonObject(storeListResp.body());
        CONTRACT.validateResponse(OPS.get("mallListStoreSpus"), storePage);
        assertEquals(1L, storePage.getLong("total"));

        HttpResponse<String> storeDetailResp = send(env, "GET", "/api/v1/mall/spus/" + spuId, null, null);
        assertEquals(200, storeDetailResp.statusCode(), storeDetailResp.body());
        JsonObject storeDetail = new JsonObject(storeDetailResp.body());
        CONTRACT.validateResponse(OPS.get("mallGetStoreSpuDetail"), storeDetail);
        assertEquals(2, storeDetail.getJsonArray("skus").size());
        assertEquals(10L, storeDetail.getJsonArray("skus").getJsonObject(0).getLong("availableQty"));
        assertFalse(storeDetail.getJsonArray("skus").getJsonObject(0).containsKey("reservedQty"));

        // Inventory adjust + idempotent replay + negative stock 409 + logs
        JsonObject adjustReq = new JsonObject()
                .put("deltaQty", 5)
                .put("idempotencyKey", "b2c-adj-001")
                .put("bizNo", "ADJ-1")
                .put("remark", "补货入库");
        HttpResponse<String> adj1Resp = send(env, "POST", "/api/v1/mall/admin/inventory/" + sku1Id + "/adjust",
                adminToken, adjustReq);
        assertEquals(200, adj1Resp.statusCode(), adj1Resp.body());
        JsonObject adj1 = new JsonObject(adj1Resp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminAdjustInventory"), adj1);
        assertFalse(adj1.getBoolean("idempotentReplay"));
        assertEquals(15L, adj1.getJsonObject("inventory").getLong("availableQty"));

        HttpResponse<String> adjReplayResp = send(env, "POST", "/api/v1/mall/admin/inventory/" + sku1Id + "/adjust",
                adminToken, adjustReq);
        assertEquals(200, adjReplayResp.statusCode(), adjReplayResp.body());
        JsonObject adjReplay = new JsonObject(adjReplayResp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminAdjustInventory"), adjReplay);
        assertTrue(adjReplay.getBoolean("idempotentReplay"));
        assertEquals(15L, adjReplay.getJsonObject("inventory").getLong("availableQty"));

        assertEquals(409, send(env, "POST", "/api/v1/mall/admin/inventory/" + sku1Id + "/adjust",
                adminToken, new JsonObject().put("deltaQty", -16).put("idempotencyKey", "b2c-adj-over")).statusCode());

        HttpResponse<String> invGetResp = send(env, "GET", "/api/v1/mall/admin/inventory/" + sku1Id, adminToken, null);
        assertEquals(200, invGetResp.statusCode(), invGetResp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminGetInventory"), new JsonObject(invGetResp.body()));

        HttpResponse<String> logsResp = send(env, "GET", "/api/v1/mall/admin/inventory/" + sku1Id + "/logs",
                adminToken, null);
        assertEquals(200, logsResp.statusCode(), logsResp.body());
        JsonObject logs = new JsonObject(logsResp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminListInventoryLogs"), logs);
        assertEquals(2L, logs.getLong("total"));

        // Edit while ON_SALE rejected 409
        long currentVersion = published.getJsonObject("spu").getLong("version");
        assertEquals(409, send(env, "PUT", "/api/v1/mall/admin/spus/" + spuId, adminToken,
                new JsonObject()
                        .put("categoryId", categoryId)
                        .put("title", "Attempt Edit While On Sale")
                        .put("itemType", "PHYSICAL")
                        .put("version", currentVersion)).statusCode());

        // Off-sale -> edit title (resets auditStatus to NOT_SUBMITTED) -> ON_SALE rejected 409 -> publish restores ON_SALE
        HttpResponse<String> offResp = send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/sale-status",
                adminToken, new JsonObject().put("saleStatus", "OFF_SALE"));
        assertEquals(200, offResp.statusCode(), offResp.body());
        long offVersion = new JsonObject(offResp.body()).getJsonObject("spu").getLong("version");

        HttpResponse<String> editResp = send(env, "PUT", "/api/v1/mall/admin/spus/" + spuId, adminToken,
                new JsonObject()
                        .put("categoryId", categoryId)
                        .put("title", "LedgerPhone Pro Max")
                        .put("itemType", "PHYSICAL")
                        .put("version", offVersion));
        assertEquals(200, editResp.statusCode(), editResp.body());
        JsonObject edited = new JsonObject(editResp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminUpdateSpu"), edited);
        assertEquals("NOT_SUBMITTED", edited.getJsonObject("spu").getString("auditStatus"));

        assertEquals(409, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/sale-status",
                adminToken, new JsonObject().put("saleStatus", "ON_SALE")).statusCode());

        HttpResponse<String> republishResp = send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish",
                adminToken, null);
        assertEquals(200, republishResp.statusCode(), republishResp.body());
        assertEquals("ON_SALE", new JsonObject(republishResp.body()).getJsonObject("spu").getString("saleStatus"));
        assertEquals("APPROVED", new JsonObject(republishResp.body()).getJsonObject("spu").getString("auditStatus"));
        assertEquals(200, send(env, "GET", "/api/v1/mall/spus/" + spuId, null, null).statusCode());
    }

    private void verifyB2b2cProductGovernanceAndIsolation(TestEnvironment env, io.adminplatform.runtime.AppConfig cfg,
                                                          String adminToken, String categoryId) throws Exception {
        // Create SPU for merchant 2
        JsonObject createM2Req = new JsonObject()
                .put("merchantId", "2")
                .put("spuCode", "SPU-B2B2C-M2")
                .put("categoryId", categoryId)
                .put("title", "三方商家商品")
                .put("itemType", "PHYSICAL")
                .put("skus", new JsonArray().add(new JsonObject()
                        .put("skuCode", "SKU-M2-STD")
                        .put("skuName", "标准版")
                        .put("spec", new JsonObject().put("edition", "standard"))
                        .put("salePriceCents", 19900)
                        .put("initialStock", 20)));

        HttpResponse<String> createResp = send(env, "POST", "/api/v1/mall/admin/spus", adminToken, createM2Req);
        assertEquals(201, createResp.statusCode(), createResp.body());
        JsonObject created = new JsonObject(createResp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminCreateSpu"), created);
        String m2SpuId = created.getJsonObject("spu").getString("id");
        assertEquals("2", created.getJsonObject("spu").getString("merchantId"));

        // Publish -> OFF_SALE + PENDING
        HttpResponse<String> pubResp = send(env, "POST", "/api/v1/mall/admin/spus/" + m2SpuId + "/publish", adminToken, null);
        assertEquals(200, pubResp.statusCode(), pubResp.body());
        JsonObject pending = new JsonObject(pubResp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminPublishSpu"), pending);
        assertEquals("OFF_SALE", pending.getJsonObject("spu").getString("saleStatus"));
        assertEquals("PENDING", pending.getJsonObject("spu").getString("auditStatus"));

        // Storefront 404 while PENDING, and forced ON_SALE rejected 409 PRODUCT_NOT_APPROVED
        assertEquals(404, send(env, "GET", "/api/v1/mall/spus/" + m2SpuId, null, null).statusCode());
        assertEquals(409, send(env, "POST", "/api/v1/mall/admin/spus/" + m2SpuId + "/sale-status",
                adminToken, new JsonObject().put("saleStatus", "ON_SALE")).statusCode());

        // Platform admin audits APPROVED with autoOnSale=true -> C-end visible
        HttpResponse<String> auditResp = send(env, "POST", "/api/v1/mall/admin/spus/" + m2SpuId + "/audit",
                adminToken, new JsonObject().put("decision", "APPROVED").put("auditRemark", "审核通过").put("autoOnSale", true));
        assertEquals(200, auditResp.statusCode(), auditResp.body());
        JsonObject approved = new JsonObject(auditResp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminAuditSpu"), approved);
        assertEquals("ON_SALE", approved.getJsonObject("spu").getString("saleStatus"));
        assertEquals("APPROVED", approved.getJsonObject("spu").getString("auditStatus"));
        assertEquals(200, send(env, "GET", "/api/v1/mall/spus/" + m2SpuId, null, null).statusCode());

        // Admin list query verified
        HttpResponse<String> adminListResp = send(env, "GET", "/api/v1/mall/admin/spus?merchantId=2", adminToken, null);
        assertEquals(200, adminListResp.statusCode(), adminListResp.body());
        CONTRACT.validateResponse(OPS.get("mallAdminListSpus"), new JsonObject(adminListResp.body()));

        // Service-layer MERCHANT_PORTAL cross-merchant isolation & audit rejection with real MySQL Pool (size=2)
        Pool pool = MySqlPools.create(env.vertx, cfg.database());
        try {
            var scopePolicy = new B2b2cMerchantScopePolicy();
            var govPolicy = new B2b2cGovernancePolicy();
            var productService = ProductService.create(pool, scopePolicy, govPolicy);
            var inventoryService = InventoryService.create(pool, scopePolicy);

            long catIdLong = Long.parseLong(categoryId);
            MallScope adminScope = MallScope.adminPlatform("default", 1L);
            MallScope m2Scope = MallScope.merchant("default", 2L, MallChannel.MERCHANT_PORTAL, 200L);

            var m1Detail = await(productService.createSpu(adminScope, new CreateSpuCommand(
                    1L, "SPU-M1-OWNED", catIdLong, "自营商品", null, null, ItemType.PHYSICAL,
                    null, null, List.of(new CreateSkuSpec(
                            "SKU-M1-1", "默认", Map.of("v", "1"), 1000L, 1200L, 700L, 100, "DEFAULT", 10L)))));
            long m1SpuId = m1Detail.spu().id();
            long m1SkuId = m1Detail.skus().getFirst().sku().id();

            // Merchant 2 cannot read, update, add SKU, publish, change sale status, or adjust inventory of Merchant 1
            assertMallError(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    () -> await(productService.getAdminSpu(m2Scope, m1SpuId)));
            assertMallError(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    () -> await(productService.updateSpu(m2Scope, new UpdateSpuCommand(
                            m1SpuId, catIdLong, "越权修改", null, null, ItemType.PHYSICAL, null, null, 1L))));
            assertMallError(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    () -> await(productService.addSku(m2Scope, new AddSkuCommand(
                            m1SpuId, new CreateSkuSpec("SKU-X", "X", Map.of("x", "1"), 100L, 0L, 0L, 0, "DEFAULT", 1L)))));
            assertMallError(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    () -> await(productService.publishSpu(m2Scope, m1SpuId)));
            assertMallError(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    () -> await(productService.changeSaleStatus(m2Scope, m1SpuId, SaleStatus.OFF_SALE)));
            assertMallError(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    () -> await(inventoryService.getBySkuId(m2Scope, m1SkuId)));
            assertMallError(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    () -> await(inventoryService.adjustAvailable(m2Scope,
                            new AdjustInventoryCommand(m1SkuId, 5L, "cross-m2-adj", null, null))));

            // Merchant 2 creates and publishes its own SPU into PENDING, then attempts self-audit -> MERCHANT_SCOPE_DENIED
            var m2Own = await(productService.createSpu(m2Scope, new CreateSpuCommand(
                    2L, "SPU-M2-SELF-AUDIT", catIdLong, "待审商品", null, null, ItemType.PHYSICAL,
                    null, null, List.of(new CreateSkuSpec(
                            "SKU-M2-SA", "A", Map.of("a", "1"), 2000L, 0L, 0L, 0, "DEFAULT", 5L)))));
            await(productService.publishSpu(m2Scope, m2Own.spu().id()));
            assertMallError(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    () -> await(productService.auditSpu(m2Scope,
                            new AuditSpuCommand(m2Own.spu().id(), AuditDecision.APPROVED, "self", true))));
        } finally {
            pool.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    private static void assertMallError(MallErrorCode expected, ThrowingCallable action) {
        Exception thrown = assertThrows(Exception.class, action::run);
        Throwable root = thrown;
        while ((root instanceof CompletionException || root instanceof java.util.concurrent.ExecutionException)
                && root.getCause() != null) {
            root = root.getCause();
        }
        assertInstanceOf(MallException.class, root, "Unexpected cause: " + root);
        assertEquals(expected, ((MallException) root).code());
    }

    @FunctionalInterface
    private interface ThrowingCallable {
        void run() throws Exception;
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
