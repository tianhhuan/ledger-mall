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
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 (MYSQL_POOL_SIZE=2) integration suite verifying Slice S0:
 * A1: Freezing a member immediately kicks out online Redis sessions without DB polling;
 * A3: Unified admin realm guard across MallHttpHandlers, B2cHttpHandlers, and B2b2cHttpHandlers;
 * B1-B6: Full merchant self-service endpoints, FORCE_OFF_SHELF rectification workflow,
 *        role gates, GovernancePolicy enforcement, and cross-merchant 403 isolation;
 * C1: Public coupon template listing (active, non-expired, quota remaining) and claiming.
 */
final class MallSliceS0RealDbTest {
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);
    private static final String PAYMENT_SECRET = "it-mall-payment-hmac-secret-32-bytes";
    private static final String CRYPTO_KEY = Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
    private static final Contract CONTRACT_A = Contract.load(List.of(
            "META-INF/contracts/mall-core.json",
            "META-INF/contracts/mall-b2c.json"));
    private static final Map<String, Contract.Operation> OPS_A = CONTRACT_A.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));

    private static final Contract CONTRACT_B = Contract.load(List.of(
            "META-INF/contracts/mall-core.json",
            "META-INF/contracts/mall-b2b2c.json"));
    private static final Map<String, Contract.Operation> OPS_B = CONTRACT_B.operations().stream()
            .collect(Collectors.toMap(Contract.Operation::id, op -> op));

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Test
    void test1PathAFreezeKickoutCrossRealmAndPublicCouponTemplates(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");

        try (var env = new TestEnvironment(tempDir.resolve("s0-path-a"))) {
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
            String memberToken = registerAndLoginMember(env, "13700137001", "S0PathA买家");
            JsonObject me = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/members/me", memberToken, null)).body());
            String memberId = me.getString("id");

            // A3: Cross-realm 401 checks in Path A
            assertStatus(401, send(env, "GET", "/api/v1/mall/admin/members", memberToken, null));
            assertStatus(401, send(env, "GET", "/api/v1/mall/admin/b2c/tiers", memberToken, null));
            assertStatus(401, send(env, "GET", "/api/v1/mall/cart", adminToken, null));
            assertStatus(401, send(env, "GET", "/api/v1/mall/b2c/loyalty/me", adminToken, null));

            // A1: Freezing member kicks out active session immediately via min_ver
            JsonObject frozenMember = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/members/" + memberId + "/status", adminToken,
                    new JsonObject().put("status", "FROZEN"))).body());
            assertEquals("FROZEN", frozenMember.getString("status"));
            assertTrue(frozenMember.getLong("tokenVersion") >= 2L);
            assertStatus(401, send(env, "GET", "/api/v1/mall/members/me", memberToken, null));

            // Unfreeze member and verify fresh login works
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/members/" + memberId + "/status", adminToken,
                    new JsonObject().put("status", "ACTIVE")));
            String freshMemberToken = loginMember(env, "13700137001");
            assertStatus(200, send(env, "GET", "/api/v1/mall/members/me", freshMemberToken, null));

            // C1: Public coupon templates listing excludes expired and exhausted templates
            Instant now = Instant.now();
            JsonObject activeTpl = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/coupon-templates", adminToken, new JsonObject()
                            .put("templateCode", "S0_PUBLIC_ACTIVE")
                            .put("name", "S0公开有效券")
                            .put("discountType", "FIXED_AMOUNT")
                            .put("fundingParty", "MERCHANT")
                            .put("platformShareBps", 0)
                            .put("thresholdCents", 2000)
                            .put("discountValue", 300)
                            .put("maxDiscountCents", 0)
                            .put("totalQuota", 10)
                            .put("perMemberLimit", 2)
                            .put("validFrom", utc(now.minus(1, ChronoUnit.HOURS)))
                            .put("validTo", utc(now.plus(7, ChronoUnit.DAYS))))).body());
            String activeTplId = activeTpl.getString("id");

            // Expired template
            assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/coupon-templates", adminToken, new JsonObject()
                            .put("templateCode", "S0_PUBLIC_EXPIRED")
                            .put("name", "S0已过期券")
                            .put("discountType", "FIXED_AMOUNT")
                            .put("fundingParty", "MERCHANT")
                            .put("platformShareBps", 0)
                            .put("thresholdCents", 1000)
                            .put("discountValue", 200)
                            .put("maxDiscountCents", 0)
                            .put("totalQuota", 10)
                            .put("perMemberLimit", 1)
                            .put("validFrom", utc(now.minus(3, ChronoUnit.DAYS)))
                            .put("validTo", utc(now.minus(1, ChronoUnit.HOURS)))));

            // Exhausted template (quota=1, claimed once)
            JsonObject limitedTpl = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/coupon-templates", adminToken, new JsonObject()
                            .put("templateCode", "S0_PUBLIC_EXHAUSTED")
                            .put("name", "S0领完券")
                            .put("discountType", "FIXED_AMOUNT")
                            .put("fundingParty", "MERCHANT")
                            .put("platformShareBps", 0)
                            .put("thresholdCents", 1000)
                            .put("discountValue", 200)
                            .put("maxDiscountCents", 0)
                            .put("totalQuota", 1)
                            .put("perMemberLimit", 1)
                            .put("validFrom", utc(now.minus(1, ChronoUnit.HOURS)))
                            .put("validTo", utc(now.plus(7, ChronoUnit.DAYS))))).body());
            assertStatus(201, send(env, "POST",
                    "/api/v1/mall/coupons/" + limitedTpl.getString("id") + "/claim",
                    freshMemberToken, null));

            // Public GET without token
            JsonObject publicList = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/coupons/templates?page=1&pageSize=20", null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallListCouponTemplates"), publicList);
            assertEquals(1L, publicList.getLong("total"));
            assertEquals("S0_PUBLIC_ACTIVE", publicList.getJsonArray("items").getJsonObject(0).getString("templateCode"));

            // Member claims from listed template
            assertStatus(201, send(env, "POST",
                    "/api/v1/mall/coupons/" + activeTplId + "/claim", freshMemberToken, null));
        }
    }

    @Test
    void test2PathBCrossRealmMerchantSelfServiceAndForceOffShelf(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        try (var env = new TestEnvironment(tempDir.resolve("s0-path-b"))) {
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
                    "APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", CRYPTO_KEY,
                    "APP_MODULE_MALL_BCRYPT_COST", "4"));
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String catId = createCategory(env, adminToken, "CAT_S0_B", "S0自服务类目");
            String memberToken = registerAndLoginMember(env, "13700137002", "S0PathB买家");

            String merchantAId = onboardAndApproveMerchant(
                    env, adminToken, "MCH_S0_A", "LIC-S0-A", "s0_alpha_owner", "AlphaPass123!", 800);
            onboardAndApproveMerchant(
                    env, adminToken, "MCH_S0_B", "LIC-S0-B", "s0_beta_owner", "BetaPass123!", 800);

            String merchantAToken = loginMerchant(env, "s0_alpha_owner", "AlphaPass123!");
            String merchantBToken = loginMerchant(env, "s0_beta_owner", "BetaPass123!");

            // Create a FINANCE sub-operator for Merchant A to verify role gate (403 MALL_MERCHANT_ROLE_FORBIDDEN)
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/operators", merchantAToken, new JsonObject()
                    .put("username", "s0_alpha_fin")
                    .put("password", "FinPass123!")
                    .put("displayName", "财务专员")
                    .put("roleCode", "FINANCE")));
            String merchantAFinToken = loginMerchant(env, "s0_alpha_fin", "FinPass123!");

            // A3: Cross-realm 401 checks across all three realms
            assertStatus(401, send(env, "GET", "/api/v1/mall/admin/members", memberToken, null));
            assertStatus(401, send(env, "GET", "/api/v1/mall/admin/merchants", memberToken, null));
            assertStatus(401, send(env, "GET", "/api/v1/mall/merchant/me", memberToken, null));

            assertStatus(401, send(env, "GET", "/api/v1/mall/admin/members", merchantAToken, null));
            assertStatus(401, send(env, "GET", "/api/v1/mall/admin/merchants", merchantAToken, null));
            assertStatus(401, send(env, "GET", "/api/v1/mall/cart", merchantAToken, null));

            assertStatus(401, send(env, "GET", "/api/v1/mall/merchant/me", adminToken, null));

            // B3: Shipping templates (create ignoring body merchantId, list, update, cross-merchant 403, role gate)
            assertStatus(403, send(env, "POST", "/api/v1/mall/merchant/shipping-templates", merchantAFinToken,
                    new JsonObject()
                            .put("templateCode", "TPL_FIN_FORBIDDEN")
                            .put("name", "Forbidden")
                            .put("chargeType", "BY_QTY")
                            .put("rules", new JsonArray().add(new JsonObject()
                                    .put("regionCode", "DEFAULT").put("firstUnit", 1).put("firstFeeCents", 500)
                                    .put("extraUnit", 1).put("extraFeeCents", 200)))));

            JsonObject tplCreated = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/shipping-templates", merchantAToken, new JsonObject()
                            .put("merchantId", "999999")
                            .put("templateCode", "MCH_A_SHIP_1")
                            .put("name", "阿尔法运费模板")
                            .put("chargeType", "BY_QTY")
                            .put("freeThresholdCents", 20_000)
                            .put("rules", new JsonArray().add(new JsonObject()
                                    .put("regionCode", "DEFAULT").put("firstUnit", 1).put("firstFeeCents", 800)
                                    .put("extraUnit", 1).put("extraFeeCents", 200))))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantCreateShippingTemplate"), tplCreated);
            assertEquals(merchantAId, tplCreated.getJsonObject("template").getString("merchantId"));
            String shipTplId = tplCreated.getJsonObject("template").getString("id");
            long shipTplVer = tplCreated.getJsonObject("template").getLong("version");

            JsonObject tplList = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/shipping-templates?page=1&pageSize=20", merchantAToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantListShippingTemplates"), tplList);
            assertEquals(1L, tplList.getLong("total"));

            JsonObject tplUpdated = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/merchant/shipping-templates/" + shipTplId, merchantAToken, new JsonObject()
                            .put("name", "阿尔法运费模板v2")
                            .put("chargeType", "BY_QTY")
                            .put("freeThresholdCents", 30_000)
                            .put("status", "ACTIVE")
                            .put("version", shipTplVer)
                            .put("rules", new JsonArray().add(new JsonObject()
                                    .put("regionCode", "DEFAULT").put("firstUnit", 1).put("firstFeeCents", 600)
                                    .put("extraUnit", 1).put("extraFeeCents", 100))))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantUpdateShippingTemplate"), tplUpdated);
            assertEquals("阿尔法运费模板v2", tplUpdated.getJsonObject("template").getString("name"));

            // Cross-merchant update rejected
            assertStatus(403, send(env, "PUT",
                    "/api/v1/mall/merchant/shipping-templates/" + shipTplId, merchantBToken, new JsonObject()
                            .put("name", "Hacked")
                            .put("chargeType", "BY_QTY")
                            .put("freeThresholdCents", 0)
                            .put("status", "ACTIVE")
                            .put("version", 2)
                            .put("rules", new JsonArray().add(new JsonObject()
                                    .put("regionCode", "DEFAULT").put("firstUnit", 1).put("firstFeeCents", 0)
                                    .put("extraUnit", 1).put("extraFeeCents", 0)))));

            // B1: SPU create, get, update, addSku, publish, audit, changeSaleStatus, FORCE_OFF_SHELF & rectification
            JsonObject spuCreated = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/spus", merchantAToken, new JsonObject()
                            .put("merchantId", "999999")
                            .put("spuCode", "SPU-S0-1")
                            .put("categoryId", catId)
                            .put("title", "S0自服务商品")
                            .put("itemType", "PHYSICAL")
                            .put("shippingTemplateId", shipTplId)
                            .put("skus", new JsonArray().add(new JsonObject()
                                    .put("skuCode", "SKU-S0-1")
                                    .put("skuName", "基础款")
                                    .put("spec", new JsonObject().put("color", "black"))
                                    .put("salePriceCents", 5_000L)
                                    .put("initialStock", 10))))).body());
            String spuId = spuCreated.getJsonObject("spu").getString("id");
            String sku1Id = spuCreated.getJsonArray("skus").getJsonObject(0).getString("id");

            JsonObject spuGot = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/spus/" + spuId, merchantAToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantGetSpu"), spuGot);
            assertEquals(1, spuGot.getJsonArray("skus").size());
            assertStatus(403, send(env, "GET", "/api/v1/mall/merchant/spus/" + spuId, merchantBToken, null));

            // Add second SKU
            JsonObject sku2Resp = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/spus/" + spuId + "/skus", merchantAToken, new JsonObject()
                            .put("skuCode", "SKU-S0-2")
                            .put("skuName", "尊享款")
                            .put("spec", new JsonObject().put("color", "white"))
                            .put("salePriceCents", 8_000L)
                            .put("initialStock", 10))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantAddSku"), sku2Resp);
            String sku2Id = sku2Resp.getString("id");

            // B2: Inventory get, adjust (with idempotent replay), logs + cross-merchant 403
            JsonObject invBefore = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/inventory/" + sku1Id, merchantAToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantGetInventory"), invBefore);
            assertEquals(10L, invBefore.getLong("availableQty"));
            assertStatus(403, send(env, "GET", "/api/v1/mall/merchant/inventory/" + sku1Id, merchantBToken, null));

            JsonObject invAdj = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/inventory/" + sku1Id + "/adjust", merchantAToken, new JsonObject()
                            .put("idempotencyKey", "mch-adj-1")
                            .put("deltaQty", 5)
                            .put("remark", "补货5件"))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantAdjustInventory"), invAdj);
            assertFalse(invAdj.getBoolean("idempotentReplay"));
            assertEquals(15L, invAdj.getJsonObject("inventory").getLong("availableQty"));

            JsonObject invAdjReplay = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/inventory/" + sku1Id + "/adjust", merchantAToken, new JsonObject()
                            .put("idempotencyKey", "mch-adj-1")
                            .put("deltaQty", 5)
                            .put("remark", "补货5件"))).body());
            assertTrue(invAdjReplay.getBoolean("idempotentReplay"));
            assertEquals(15L, invAdjReplay.getJsonObject("inventory").getLong("availableQty"));

            JsonObject invLogs = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/inventory/" + sku1Id + "/logs?page=1&pageSize=10",
                    merchantAToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantListInventoryLogs"), invLogs);
            assertTrue(invLogs.getLong("total") >= 2L);

            // Publish -> Admin Approve -> Merchant OFF_SALE -> Merchant ON_SALE -> Admin FORCE_OFF_SHELF
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/spus/" + spuId + "/publish", merchantAToken, null));
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/spus/" + spuId + "/audit", adminToken,
                    new JsonObject().put("decision", "APPROVED").put("auditRemark", "首次审核通过")));

            // Merchant cannot set FORCE_OFF_SHELF (rejected by contract/handler)
            HttpResponse<String> mchForceDeny = send(env, "POST",
                    "/api/v1/mall/merchant/spus/" + spuId + "/sale-status", merchantAToken,
                    new JsonObject().put("saleStatus", "FORCE_OFF_SHELF"));
            assertTrue(mchForceDeny.statusCode() == 400 || mchForceDeny.statusCode() == 403,
                    "Expected 400 or 403 for merchant FORCE_OFF_SHELF, got " + mchForceDeny.statusCode());

            // Merchant OFF_SALE then ON_SALE
            JsonObject offSale = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/spus/" + spuId + "/sale-status", merchantAToken,
                    new JsonObject().put("saleStatus", "OFF_SALE"))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantChangeSpuSaleStatus"), offSale);
            assertEquals("OFF_SALE", offSale.getJsonObject("spu").getString("saleStatus"));

            JsonObject onSale = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/spus/" + spuId + "/sale-status", merchantAToken,
                    new JsonObject().put("saleStatus", "ON_SALE"))).body());
            assertEquals("ON_SALE", onSale.getJsonObject("spu").getString("saleStatus"));

            // Platform sets FORCE_OFF_SHELF
            JsonObject forced = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/spus/" + spuId + "/sale-status", adminToken,
                    new JsonObject().put("saleStatus", "FORCE_OFF_SHELF"))).body());
            assertEquals("FORCE_OFF_SHELF", forced.getJsonObject("spu").getString("saleStatus"));
            long forcedVer = forced.getJsonObject("spu").getLong("version");

            // While FORCE_OFF_SHELF: merchant cannot changeSaleStatus(ON_SALE / OFF_SALE) or publishSpu directly
            assertStatus(409, send(env, "POST",
                    "/api/v1/mall/merchant/spus/" + spuId + "/sale-status", merchantAToken,
                    new JsonObject().put("saleStatus", "ON_SALE")));
            assertStatus(409, send(env, "POST",
                    "/api/v1/mall/merchant/spus/" + spuId + "/sale-status", merchantAToken,
                    new JsonObject().put("saleStatus", "OFF_SALE")));
            assertStatus(409, send(env, "POST",
                    "/api/v1/mall/merchant/spus/" + spuId + "/publish", merchantAToken, null));

            // Merchant rectifies via updateSpu (even without changing title/category/itemType!)
            JsonObject rectified = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/merchant/spus/" + spuId, merchantAToken, new JsonObject()
                            .put("categoryId", catId)
                            .put("title", "S0自服务商品")
                            .put("subtitle", "已按平台要求完成整改")
                            .put("itemType", "PHYSICAL")
                            .put("shippingTemplateId", shipTplId)
                            .put("version", forcedVer))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantUpdateSpu"), rectified);
            assertEquals("OFF_SALE", rectified.getJsonObject("spu").getString("saleStatus"));
            assertEquals("NOT_SUBMITTED", rectified.getJsonObject("spu").getString("auditStatus"));
            assertNull(rectified.getJsonObject("spu").getString("auditRemark"));
            assertNull(rectified.getJsonObject("spu").getString("auditedBy"));
            assertNull(rectified.getJsonObject("spu").getString("auditedAt"));

            // Re-publish -> PENDING -> Admin APPROVE -> ON_SALE
            JsonObject republished = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/spus/" + spuId + "/publish", merchantAToken, null)).body());
            assertEquals("PENDING", republished.getJsonObject("spu").getString("auditStatus"));
            JsonObject reapproved = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/spus/" + spuId + "/audit", adminToken,
                    new JsonObject().put("decision", "APPROVED").put("auditRemark", "整改复审通过"))).body());
            assertEquals("ON_SALE", reapproved.getJsonObject("spu").getString("saleStatus"));
            assertEquals("APPROVED", reapproved.getJsonObject("spu").getString("auditStatus"));

            // B4: Merchant coupon templates (MERCHANT + 0 only, ignore merchantId in body, reject PLATFORM/SHARED/non-zero)
            Instant now = Instant.now();
            assertStatus(403, send(env, "POST", "/api/v1/mall/merchant/coupon-templates", merchantAToken,
                    new JsonObject()
                            .put("templateCode", "MCH_PLAT_REJECT")
                            .put("name", "越权平台券")
                            .put("discountType", "FIXED_AMOUNT")
                            .put("fundingParty", "PLATFORM")
                            .put("platformShareBps", 10_000)
                            .put("thresholdCents", 1000)
                            .put("discountValue", 200)
                            .put("totalQuota", 10)
                            .put("validFrom", utc(now.minus(1, ChronoUnit.HOURS)))
                            .put("validTo", utc(now.plus(7, ChronoUnit.DAYS)))));

            assertStatus(400, send(env, "POST", "/api/v1/mall/merchant/coupon-templates", merchantAToken,
                    new JsonObject()
                            .put("templateCode", "MCH_BPS_REJECT")
                            .put("name", "非法分摊比例")
                            .put("discountType", "FIXED_AMOUNT")
                            .put("fundingParty", "MERCHANT")
                            .put("platformShareBps", 500)
                            .put("thresholdCents", 1000)
                            .put("discountValue", 200)
                            .put("totalQuota", 10)
                            .put("validFrom", utc(now.minus(1, ChronoUnit.HOURS)))
                            .put("validTo", utc(now.plus(7, ChronoUnit.DAYS)))));

            JsonObject mchCoupon = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/coupon-templates", merchantAToken, new JsonObject()
                            .put("merchantId", "999999")
                            .put("templateCode", "MCH_A_CPN_1")
                            .put("name", "阿尔法店铺满减券")
                            .put("discountType", "FIXED_AMOUNT")
                            .put("fundingParty", "MERCHANT")
                            .put("platformShareBps", 0)
                            .put("thresholdCents", 4000)
                            .put("discountValue", 500)
                            .put("maxDiscountCents", 0)
                            .put("totalQuota", 20)
                            .put("perMemberLimit", 2)
                            .put("validFrom", utc(now.minus(1, ChronoUnit.HOURS)))
                            .put("validTo", utc(now.plus(7, ChronoUnit.DAYS))))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantCreateCouponTemplate"), mchCoupon);
            assertEquals(merchantAId, mchCoupon.getString("merchantId"));
            assertEquals("MERCHANT", mchCoupon.getString("fundingParty"));
            assertEquals(0, mchCoupon.getInteger("platformShareBps"));

            JsonObject mchCouponList = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/coupon-templates?page=1&pageSize=20", merchantAToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantListCouponTemplates"), mchCouponList);
            assertEquals(1L, mchCouponList.getLong("total"));

            // Public coupon list exposes merchant coupon too
            JsonObject publicCouponsB = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/coupons/templates?page=1&pageSize=20", null, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallListCouponTemplates"), publicCouponsB);
            assertEquals(1L, publicCouponsB.getLong("total"));

            // B5: Place 2-SKU order -> merchant getOrder -> split shipment x2 -> listOrderShipments
            JsonObject placed = placeAndPayCustomOrder(env, memberToken, "s0-b5-ord-1", new JsonObject()
                    .put("idempotencyKey", "s0-b5-ord-1")
                    .put("fromCart", false)
                    .put("payChannel", MockPaymentGateway.CHANNEL_CODE)
                    .put("receiverName", "王五")
                    .put("receiverMobile", "13700137002")
                    .put("receiverAddress", "杭州市西湖区1号")
                    .put("items", new JsonArray()
                            .add(new JsonObject().put("skuId", sku1Id).put("quantity", 1))
                            .add(new JsonObject().put("skuId", sku2Id).put("quantity", 1))));
            JsonObject placedOrder = placed.getJsonArray("orders").getJsonObject(0);
            String orderNo = placedOrder.getJsonObject("order").getString("orderNo");

            JsonObject mchOrderDetail = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/orders/" + orderNo, merchantAToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantGetOrder"), mchOrderDetail);
            assertEquals(2, mchOrderDetail.getJsonArray("items").size());
            assertStatus(403, send(env, "GET", "/api/v1/mall/merchant/orders/" + orderNo, merchantBToken, null));

            String orderItem1Id = mchOrderDetail.getJsonArray("items").getJsonObject(0).getString("id");
            String orderItem2Id = mchOrderDetail.getJsonArray("items").getJsonObject(1).getString("id");

            // Split shipment 1 -> PARTIALLY_SHIPPED
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + orderNo + "/shipments",
                    merchantAToken, new JsonObject()
                            .put("carrierCode", "SF").put("carrierName", "顺丰")
                            .put("trackingNo", "SF-S0-SPLIT-1")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", orderItem1Id).put("quantity", 1)))));

            // Split shipment 2 -> SHIPPED
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + orderNo + "/shipments",
                    merchantAToken, new JsonObject()
                            .put("carrierCode", "YD").put("carrierName", "韵达")
                            .put("trackingNo", "YD-S0-SPLIT-2")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", orderItem2Id).put("quantity", 1)))));

            JsonObject shipments = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/orders/" + orderNo + "/shipments", merchantAToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantListOrderShipments"), shipments);
            assertEquals(2, shipments.getJsonArray("items").size());
            assertStatus(403, send(env, "GET",
                    "/api/v1/mall/merchant/orders/" + orderNo + "/shipments", merchantBToken, null));

            // B6: RETURN_REFUND after-sale -> merchant APPROVE (WAIT_BUYER_RETURN) -> buyer return shipment
            //     -> merchant confirm-receipt -> REFUNDED + restock
            JsonObject asApplied = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/after-sales",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "s0-b6-ret-1")
                            .put("orderNo", orderNo)
                            .put("afterSaleType", "RETURN_REFUND")
                            .put("reasonCode", "NOT_LIKED")
                            .put("refundShippingCents", 0)
                            .put("restockOnRefund", true)
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", orderItem1Id).put("quantity", 1))))).body());
            String afterSaleNo = asApplied.getJsonObject("afterSale").getString("afterSaleNo");

            JsonObject asReviewed = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/after-sales/" + afterSaleNo + "/review", merchantAToken,
                    new JsonObject().put("decision", "APPROVE").put("remark", "请寄回退货"))).body());
            assertEquals("WAIT_BUYER_RETURN", asReviewed.getJsonObject("afterSale").getString("status"));

            JsonObject asReturned = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/after-sales/" + afterSaleNo + "/return-shipment", memberToken,
                    new JsonObject().put("returnCarrierCode", "ZTO").put("returnTrackingNo", "ZTO-RET-001"))).body());
            assertEquals("BUYER_RETURNED", asReturned.getJsonObject("afterSale").getString("status"));

            assertStatus(403, send(env, "POST",
                    "/api/v1/mall/merchant/after-sales/" + afterSaleNo + "/confirm-receipt", merchantBToken,
                    new JsonObject().put("restockOnRefund", true).put("remark", "Cross merchant")));

            JsonObject asConfirmed = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/after-sales/" + afterSaleNo + "/confirm-receipt", merchantAToken,
                    new JsonObject().put("restockOnRefund", true).put("remark", "已收货确认退款"))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantConfirmReturnReceipt"), asConfirmed);
            assertEquals("REFUNDED", asConfirmed.getJsonObject("afterSale").getString("status"));

            // Verify sku1 restocked from 14 -> 15
            JsonObject invAfterRestock = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/inventory/" + sku1Id, merchantAToken, null)).body());
            assertEquals(15L, invAfterRestock.getLong("availableQty"));
        }
    }

    private String onboardAndApproveMerchant(TestEnvironment env, String adminToken, String code,
                                             String licenseNo, String username, String password,
                                             int approvedBps) throws Exception {
        JsonObject appResp = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/b2b2c/onboarding/applications", null, new JsonObject()
                        .put("idempotencyKey", "app-" + code)
                        .put("merchantCode", code)
                        .put("merchantName", "店铺-" + code)
                        .put("businessLicenseNo", licenseNo)
                        .put("contactName", "联系人")
                        .put("contactMobile", "13900001111")
                        .put("settlementBankName", "工商银行")
                        .put("settlementBankAccountHolder", "收款户")
                        .put("settlementBankAccountNo", "6222021234567890999")
                        .put("ownerUsername", username)
                        .put("ownerPassword", password)
                        .put("requestedCommissionBps", approvedBps))).body());
        String appNo = appResp.getJsonObject("application").getString("applicationNo");
        JsonObject revResp = new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/admin/merchants/applications/" + appNo + "/review", adminToken,
                new JsonObject().put("decision", "APPROVE").put("overrideCommissionBps", approvedBps))).body());
        return revResp.getString("approvedMerchantId");
    }

    private JsonObject placeAndPayCustomOrder(TestEnvironment env, String memberToken, String idemKey,
                                              JsonObject req) throws Exception {
        JsonObject placed = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/orders", memberToken, req)).body());
        JsonObject payOrder = placed.getJsonObject("payOrder");
        String payOrderNo = payOrder.getString("payOrderNo");
        long payAmount = payOrder.getLong("payAmountCents");

        String rawBody = new JsonObject()
                .put("payOrderNo", payOrderNo)
                .put("gatewayTradeNo", "GW-" + idemKey + "-" + UUID.randomUUID().toString().substring(0, 8))
                .put("paidAmountCents", payAmount)
                .put("status", "SUCCEEDED")
                .encode();
        String sig = MockPaymentGateway.sign(PAYMENT_SECRET, rawBody);
        HttpResponse<String> cbResp = http.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + env.port
                                + "/api/v1/mall/payments/callback/" + MockPaymentGateway.CHANNEL_CODE))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header(MockPaymentGateway.SIGNATURE_HEADER, sig)
                .POST(HttpRequest.BodyPublishers.ofString(rawBody))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, cbResp.statusCode(), cbResp.body());
        return placed;
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        HttpResponse<String> resp = assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword)));
        return new JsonObject(resp.body()).getString("accessToken");
    }

    private String loginMerchant(TestEnvironment env, String username, String password) throws Exception {
        HttpResponse<String> resp = assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/auth/login", null,
                new JsonObject().put("username", username).put("password", password)));
        return new JsonObject(resp.body()).getString("accessToken");
    }

    private String registerAndLoginMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile).put("password", "Secret123!").put("nickname", nickname).put("channel", "H5")));
        return loginMember(env, mobile);
    }

    private String loginMember(TestEnvironment env, String mobile) throws Exception {
        HttpResponse<String> login = assertStatus(200, send(env, "POST", "/api/v1/mall/auth/login", null,
                new JsonObject().put("mobile", mobile).put("password", "Secret123!").put("channel", "H5")));
        return new JsonObject(login.body()).getString("accessToken");
    }

    private String createCategory(TestEnvironment env, String adminToken, String code, String name) throws Exception {
        JsonObject resp = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/categories",
                adminToken, new JsonObject().put("parentId", "0").put("categoryCode", code).put("name", name))).body());
        return resp.getString("id");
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
            builder.method(method, HttpRequest.BodyPublishers.ofString(body.encode()));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> assertStatus(int expected, HttpResponse<String> resp) {
        assertEquals(expected, resp.statusCode(),
                "Expected HTTP " + expected + " but got " + resp.statusCode() + ": " + resp.body());
        return resp;
    }

    private static String utc(Instant instant) {
        return UTC_MILLIS.format(instant.truncatedTo(ChronoUnit.MILLIS));
    }
}
