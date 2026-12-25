package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledger.core.LedgerFacade;
import io.ledger.core.command.CreateAccountCommand;
import io.ledger.core.command.EntryCommand;
import io.ledger.core.command.PostTxCommand;
import io.ledger.core.command.RegisterAssetCommand;
import io.ledger.core.model.Account;
import io.ledger.core.model.AccountType;
import io.ledger.core.model.Direction;
import io.ledger.core.model.OverdraftPolicy;
import io.ledger.core.model.ReconcileReport;
import io.ledger.core.model.TxType;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.extension.LedgerGateMallLedgerPort;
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
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase H1:
 * platform/merchant group-buy activity and SKU configuration, buyer entry disabled by default,
 * open/join group, unpaid placeholder release, purchase limit, same-store/activity/SKU binding,
 * concurrent last-slot + last-stock contention without oversell/overfill, idempotent payment
 * counting and one-time group success, shipment/settlement gating while pending, post-success
 * fulfillment and normal/seckill zero-regression.
 */
final class MallPhaseH1RealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-h1-payment-hmac-secret-32b";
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
    void groupBuyConfigStateMachineConcurrencyGatesAndRegression(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        try (var env = new TestEnvironment(tempDir.resolve("h1"))) {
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
            String catId = createCategory(env, admin, "H1_CAT", "H1拼团商品");
            String merchantAToken = onboardMerchant(env, admin, "H1_MA", "H1店铺A", "h1_owner_a");
            String merchantBToken = onboardMerchant(env, admin, "H1_MB", "H1店铺B", "h1_owner_b");
            String merchantAId = merchantId(env, merchantAToken);
            String merchantBId = merchantId(env, merchantBToken);

            String skuA = createMerchantSku(env, admin, merchantAToken, catId, "H1_SPU_A", "H1_SKU_A", 5000L);
            String skuB = createMerchantSku(env, admin, merchantBToken, catId, "H1_SPU_B", "H1_SKU_B", 6000L);

            String m1 = registerAndLoginMember(env, "13900131001", "H1买家1");
            String m2 = registerAndLoginMember(env, "13900131002", "H1买家2");
            String m3 = registerAndLoginMember(env, "13900131003", "H1买家3");
            String m4 = registerAndLoginMember(env, "13900131004", "H1买家4");
            String m5 = registerAndLoginMember(env, "13900131005", "H1买家5");
            for (String token : List.of(m1, m2, m3, m4, m5)) {
                fundMemberBalance(env, getMyMemberId(env, token), 200_000L);
            }

            Instant now = Instant.now();
            String startAt = utc(now.minus(5, ChronoUnit.MINUTES));
            String endAt = utc(now.plus(1, ChronoUnit.DAYS));

            // Platform admin creates a platform-wide activity with buyer entry closed by default
            JsonObject platformAct = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/group-buys/activities", admin, new JsonObject()
                            .put("merchantId", "0")
                            .put("title", "H1平台拼团")
                            .put("startAt", startAt)
                            .put("endAt", endAt)
                            .put("status", "ACTIVE"))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminCreateGroupBuyActivity"), platformAct);
            String platformActivityId = platformAct.getJsonObject("activity").getString("id");
            assertFalse(platformAct.getJsonObject("activity").getBoolean("buyerEntryEnabled"));
            assertEquals("0", platformAct.getJsonObject("activity").getString("merchantId"));
            JsonObject platformItem = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/group-buys/activities/" + platformActivityId + "/items", admin,
                    new JsonObject().put("skuId", skuB).put("groupPriceCents", 4500L)
                            .put("groupSize", 2).put("totalStock", 5).put("purchaseLimit", 2)
                            .put("groupValidMinutes", 10).put("sortOrder", 1).put("status", "ACTIVE"))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminUpsertGroupBuyItem"), platformItem);
            JsonObject platformUpdated = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/admin/group-buys/activities/" + platformActivityId, admin,
                    new JsonObject().put("title", "H1平台拼团v2").put("buyerEntryEnabled", false)
                            .put("status", "ACTIVE").put("version", 1))).body());
            assertEquals(2L, platformUpdated.getJsonObject("activity").getLong("version"));
            assertFalse(platformUpdated.getJsonObject("activity").getBoolean("buyerEntryEnabled"));

            // Merchant A creates its own activity; buyer entry defaults to closed
            JsonObject actA = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/group-buys/activities", merchantAToken, new JsonObject()
                            .put("title", "H1店铺A拼团")
                            .put("startAt", startAt)
                            .put("endAt", endAt)
                            .put("status", "ACTIVE"))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantCreateGroupBuyActivity"), actA);
            String activityAId = actA.getJsonObject("activity").getString("id");
            long actAVersion = actA.getJsonObject("activity").getLong("version");
            assertFalse(actA.getJsonObject("activity").getBoolean("buyerEntryEnabled"));
            assertEquals(merchantAId, actA.getJsonObject("activity").getString("merchantId"));

            // Merchant A configures SKU group price/count/limit/validity/stock
            JsonObject itemA = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/group-buys/activities/" + activityAId + "/items", merchantAToken,
                    new JsonObject().put("skuId", skuA).put("groupPriceCents", 3500L)
                            .put("groupSize", 3).put("totalStock", 3).put("purchaseLimit", 2)
                            .put("groupValidMinutes", 10).put("sortOrder", 0).put("status", "ACTIVE"))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantUpsertGroupBuyItem"), itemA);
            String itemAId = itemA.getString("id");
            assertEquals(3, itemA.getInteger("groupSize"));
            assertEquals(3, itemA.getInteger("remainingStock"));

            // Merchant B cannot edit merchant A's activity or bind its own SKU into A's activity
            HttpResponse<String> crossEdit = send(env, "PUT",
                    "/api/v1/mall/merchant/group-buys/activities/" + activityAId, merchantBToken,
                    new JsonObject().put("buyerEntryEnabled", true).put("version", actAVersion));
            assertEquals(403, crossEdit.statusCode(), crossEdit.body());
            HttpResponse<String> crossItem = send(env, "POST",
                    "/api/v1/mall/merchant/group-buys/activities/" + activityAId + "/items", merchantBToken,
                    new JsonObject().put("skuId", skuB).put("groupPriceCents", 4000L)
                            .put("groupSize", 2).put("totalStock", 5).put("purchaseLimit", 1)
                            .put("groupValidMinutes", 10).put("status", "ACTIVE"));
            assertEquals(403, crossItem.statusCode(), crossItem.body());
            assertEquals("MALL_MERCHANT_SCOPE_DENIED", new JsonObject(crossItem.body()).getString("errorCode"));

            // Merchant B creates its own enabled activity for cross-store join mismatch checks
            JsonObject actB = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/group-buys/activities", merchantBToken, new JsonObject()
                            .put("title", "H1店铺B拼团")
                            .put("startAt", startAt)
                            .put("endAt", endAt)
                            .put("buyerEntryEnabled", true)
                            .put("status", "ACTIVE"))).body());
            String activityBId = actB.getJsonObject("activity").getString("id");
            assertTrue(actB.getJsonObject("activity").getBoolean("buyerEntryEnabled"));
            JsonObject itemB = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/group-buys/activities/" + activityBId + "/items", merchantBToken,
                    new JsonObject().put("skuId", skuB).put("groupPriceCents", 4000L)
                            .put("groupSize", 2).put("totalStock", 5).put("purchaseLimit", 2)
                            .put("groupValidMinutes", 10).put("status", "ACTIVE"))).body());
            String itemBId = itemB.getString("id");

            // Merchant A list is scoped; admin list sees all merchants
            JsonObject mA = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/group-buys/activities", merchantAToken)).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantListGroupBuyActivities"), mA);
            assertEquals(1L, mA.getLong("total"));
            assertEquals(activityAId, mA.getJsonArray("items").getJsonObject(0).getString("id"));
            JsonObject adminList = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/group-buys/activities?merchantId=" + merchantAId, admin)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminListGroupBuyActivities"), adminList);
            assertEquals(1L, adminList.getLong("total"));

            // Buyer entry defaults closed: store list hides disabled activities and ordering is rejected
            JsonObject storeBefore = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/activities", null)).body());
            CONTRACT.validateResponse(OPS.get("mallListStoreGroupBuyActivities"), storeBefore);
            assertEquals(1, storeBefore.getJsonArray("items").size());
            assertEquals(activityBId, storeBefore.getJsonArray("items").getJsonObject(0)
                    .getJsonObject("activity").getString("id"));
            HttpResponse<String> disabledPlace = send(env, "POST", "/api/v1/mall/group-buys/orders", m1,
                    groupOrderBody("h1-disabled", itemAId, null, 1));
            assertEquals(409, disabledPlace.statusCode(), disabledPlace.body());
            assertEquals("MALL_GROUP_BUY_ENTRY_DISABLED", new JsonObject(disabledPlace.body()).getString("errorCode"));

            // Merchant A explicitly opens buyer entry
            JsonObject enabledA = new JsonObject(assertStatus(200, send(env, "PUT",
                    "/api/v1/mall/merchant/group-buys/activities/" + activityAId, merchantAToken,
                    new JsonObject().put("buyerEntryEnabled", true).put("version", actAVersion))).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantUpdateGroupBuyActivity"), enabledA);
            assertTrue(enabledA.getJsonObject("activity").getBoolean("buyerEntryEnabled"));
            assertEquals(2L, enabledA.getJsonObject("activity").getLong("version"));
            // Platform activity remains disabled and hidden from storefront
            JsonObject storeAfter = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/activities", null)).body());
            assertEquals(2, storeAfter.getJsonArray("items").size());
            assertTrue(storeAfter.getJsonArray("items").stream()
                    .map(o -> ((JsonObject) o).getJsonObject("activity").getString("id"))
                    .collect(Collectors.toSet()).containsAll(List.of(activityAId, activityBId)));
            JsonObject storeDetail = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/activities/" + activityAId, null)).body());
            CONTRACT.validateResponse(OPS.get("mallGetStoreGroupBuyActivity"), storeDetail);
            assertEquals(1, storeDetail.getJsonArray("items").size());

            // 1) Member1 opens a group with unpaid payment placeholder (stock 3 -> 2)
            JsonObject openRes = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/group-buys/orders", m1,
                    groupOrderBody("h1-open", itemAId, null, 1))).body());
            CONTRACT.validateResponse(OPS.get("mallPlaceGroupBuyOrder"), openRes);
            String groupId = openRes.getJsonObject("group").getString("id");
            String groupNo = openRes.getJsonObject("group").getString("groupNo");
            String openPayNo = openRes.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            String orderNoM1 = openRes.getJsonObject("order").getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            assertEquals("GROUP_BUY", openRes.getJsonObject("order").getJsonObject("payOrder")
                    .getString("orderType"));
            assertEquals(3500L, openRes.getJsonObject("order").getJsonObject("payOrder")
                    .getLong("goodsAmountCents"));
            assertEquals("PENDING", openRes.getJsonObject("group").getString("status"));
            assertEquals(3, openRes.getJsonObject("group").getInteger("requiredMembers"));
            assertEquals(1, openRes.getJsonObject("group").getInteger("joinedMembers"));
            assertEquals(0, openRes.getJsonObject("group").getInteger("paidMembers"));
            assertEquals("RESERVED", openRes.getJsonObject("participant").getString("status"));
            assertTrue(openRes.getJsonObject("participant").getBoolean("leader"));
            assertEquals(3500L, openRes.getJsonObject("order").getJsonArray("orders").getJsonObject(0)
                    .getJsonArray("items").getJsonObject(0).getLong("unitPriceCents"));
            assertEquals(2L, countRows(env,
                    "SELECT remaining_stock AS c FROM mall_group_buy_item WHERE id = ?", Long.parseLong(itemAId)));

            JsonObject groupPublic = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/groups/" + groupNo, null)).body());
            CONTRACT.validateResponse(OPS.get("mallGetGroupBuyGroup"), groupPublic);
            assertEquals(1, groupPublic.getJsonArray("participants").size());

            // Duplicate join by same member rejected without consuming stock
            HttpResponse<String> dupJoin = send(env, "POST", "/api/v1/mall/group-buys/orders", m1,
                    groupOrderBody("h1-dup-join", itemAId, groupId, 1));
            assertEquals(409, dupJoin.statusCode(), dupJoin.body());
            assertEquals("MALL_GROUP_BUY_ALREADY_JOINED", new JsonObject(dupJoin.body()).getString("errorCode"));
            assertEquals(2L, countRows(env,
                    "SELECT remaining_stock AS c FROM mall_group_buy_item WHERE id = ?", Long.parseLong(itemAId)));

            // Member2 joins -> full member slots reserved but no one paid -> still PENDING
            JsonObject join2 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/group-buys/orders", m2,
                    groupOrderBody("h1-join4", itemAId, groupId, 1))).body());
            String payNoM2 = join2.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            assertEquals(2, join2.getJsonObject("group").getInteger("joinedMembers"));
            assertEquals(0, join2.getJsonObject("group").getInteger("paidMembers"));
            assertEquals(1L, countRows(env,
                    "SELECT remaining_stock AS c FROM mall_group_buy_item WHERE id = ?", Long.parseLong(itemAId)));

            // Unpaid placeholder release rule: cancel returns slot + stock; released member cannot count
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + payNoM2 + "/cancel", m2, null));
            assertEquals("RELEASED", queryString(env,
                    "SELECT status FROM mall_group_buy_participant WHERE pay_order_no = ?", payNoM2));
            JsonObject afterRelease = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/groups/" + groupNo, null)).body());
            assertEquals(1, afterRelease.getJsonObject("group").getInteger("joinedMembers"));
            assertEquals(0, afterRelease.getJsonObject("group").getInteger("paidMembers"));
            assertEquals(2L, countRows(env,
                    "SELECT remaining_stock AS c FROM mall_group_buy_item WHERE id = ?", Long.parseLong(itemAId)));

            // Member3 takes the released slot
            JsonObject join3 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/group-buys/orders", m3,
                    groupOrderBody("h1-join3", itemAId, groupId, 1))).body());
            String payNoM3 = join3.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            String orderNoM3 = join3.getJsonObject("order").getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            assertEquals(2, join3.getJsonObject("group").getInteger("joinedMembers"));
            assertEquals(1L, countRows(env,
                    "SELECT remaining_stock AS c FROM mall_group_buy_item WHERE id = ?", Long.parseLong(itemAId)));

            // Purchase limit (2) rejects member1 buying more on the same item and rolls back stock/group
            HttpResponse<String> limitHit = send(env, "POST", "/api/v1/mall/group-buys/orders", m1,
                    groupOrderBody("h1-limit", itemAId, null, 2));
            assertEquals(409, limitHit.statusCode(), limitHit.body());
            assertEquals("MALL_GROUP_BUY_LIMIT_EXCEEDED", new JsonObject(limitHit.body()).getString("errorCode"));
            assertEquals(1L, countRows(env,
                    "SELECT remaining_stock AS c FROM mall_group_buy_item WHERE id = ?", Long.parseLong(itemAId)));
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_group_buy_group WHERE tenant_id = 'default' AND leader_member_id = "
                            + getMyMemberId(env, m1)));
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_group_buy_participant WHERE tenant_id = 'default' AND member_id = "
                            + getMyMemberId(env, m3)));

            // Same-store/activity/SKU binding: joining group A with merchant B's item fails and changes nothing
            HttpResponse<String> mismatch = send(env, "POST", "/api/v1/mall/group-buys/orders", m4,
                    groupOrderBody("h1-mismatch", itemBId, groupId, 1));
            assertEquals(404, mismatch.statusCode(), mismatch.body());
            assertEquals("MALL_GROUP_BUY_GROUP_NOT_FOUND", new JsonObject(mismatch.body()).getString("errorCode"));
            assertEquals(5L, countRows(env,
                    "SELECT remaining_stock AS c FROM mall_group_buy_item WHERE id = ?", Long.parseLong(itemBId)));
            assertEquals(2, new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/groups/" + groupNo, null)).body())
                    .getJsonObject("group").getInteger("joinedMembers"));

            // 2) Concurrent last-slot + last-stock contention: two buyers race for one remaining slot
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                CompletableFuture<HttpResponse<String>> f4 = CompletableFuture.supplyAsync(() -> {
                    try {
                        return send(env, "POST", "/api/v1/mall/group-buys/orders", m4,
                                groupOrderBody("h1-race4", itemAId, groupId, 1));
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }, pool);
                CompletableFuture<HttpResponse<String>> f5 = CompletableFuture.supplyAsync(() -> {
                    try {
                        return send(env, "POST", "/api/v1/mall/group-buys/orders", m5,
                                groupOrderBody("h1-race5", itemAId, groupId, 1));
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }, pool);
                HttpResponse<String> r4 = f4.get();
                HttpResponse<String> r5 = f5.get();
                int ok = (r4.statusCode() == 201 ? 1 : 0) + (r5.statusCode() == 201 ? 1 : 0);
                int conflict = (r4.statusCode() == 409 ? 1 : 0) + (r5.statusCode() == 409 ? 1 : 0);
                assertEquals(1, ok, "exactly one buyer must win the last slot: " + r4.body() + " / " + r5.body());
                assertEquals(1, conflict, "the other buyer must be rejected: " + r4.body() + " / " + r5.body());
                JsonObject winner = new JsonObject(r4.statusCode() == 201 ? r4.body() : r5.body());
                assertEquals(3, winner.getJsonObject("group").getInteger("joinedMembers"));
            } finally {
                pool.shutdownNow();
            }
            JsonObject fullGroup = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/groups/" + groupNo, null)).body());
            assertEquals(3, fullGroup.getJsonObject("group").getInteger("joinedMembers"));
            assertEquals(3, fullGroup.getJsonObject("group").getInteger("requiredMembers"));
            assertEquals(0, fullGroup.getJsonObject("group").getInteger("paidMembers"));
            assertEquals(0L, countRows(env,
                    "SELECT remaining_stock AS c FROM mall_group_buy_item WHERE id = ?", Long.parseLong(itemAId)));
            assertEquals(3L, countRows(env, """
                    SELECT COUNT(*) AS c FROM mall_group_buy_participant
                    WHERE tenant_id = 'default' AND group_id = ?
                      AND status IN ('RESERVED', 'PAID', 'SUCCESS')
                    """, Long.parseLong(groupId)));
            long m3MemberId = getMyMemberId(env, m3);
            long m4MemberId = getMyMemberId(env, m4);
            long winnerMemberId = fullGroup.getJsonArray("participants").stream()
                    .map(o -> (JsonObject) o)
                    .filter(p -> "RESERVED".equals(p.getString("status")) && !p.getBoolean("leader"))
                    .map(p -> Long.parseLong(p.getString("memberId")))
                    .filter(id -> id != m3MemberId)
                    .findFirst().orElseThrow();
            String winnerToken = winnerMemberId == m4MemberId ? m4 : m5;

            // 3) Pending group gates: pay one member -> still PENDING, shipment & settlement blocked
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + openPayNo + "/pay-balance", m1, null));
            JsonObject pendingAfterPay1 = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/groups/" + groupNo, null)).body());
            assertEquals("PENDING", pendingAfterPay1.getJsonObject("group").getString("status"));
            assertEquals(1, pendingAfterPay1.getJsonObject("group").getInteger("paidMembers"));
            assertEquals("PAID", queryString(env,
                    "SELECT status FROM mall_group_buy_participant WHERE pay_order_no = ?", openPayNo));
            // Duplicate payment event is idempotent and not double-counted
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + openPayNo + "/pay-balance", m1, null));
            assertEquals(1L, countRows(env,
                    "SELECT paid_members AS c FROM mall_group_buy_group WHERE id = ?", Long.parseLong(groupId)));

            HttpResponse<String> pendingShip = send(env, "POST",
                    "/api/v1/mall/merchant/orders/" + orderNoM1 + "/shipments", merchantAToken,
                    new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰")
                            .put("trackingNo", "H1-PENDING")
                            .put("items", new JsonArray().add(new JsonObject().put("orderItemId",
                                    openRes.getJsonObject("order").getJsonArray("orders").getJsonObject(0)
                                            .getJsonArray("items").getJsonObject(0).getString("id"))
                                    .put("quantity", 1))));
            assertEquals(409, pendingShip.statusCode(), pendingShip.body());
            assertEquals("MALL_GROUP_BUY_NOT_READY",
                    new JsonObject(pendingShip.body()).getString("errorCode"));
            HttpResponse<String> pendingComplete = send(env, "POST",
                    "/api/v1/mall/orders/" + orderNoM1 + "/complete", m1, null);
            assertEquals(409, pendingComplete.statusCode(), pendingComplete.body());
            assertEquals("MALL_GROUP_BUY_NOT_READY",
                    new JsonObject(pendingComplete.body()).getString("errorCode"));
            assertEquals(0L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_shipment WHERE order_no = ?", orderNoM1));

            // Pay second member -> still PENDING
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + payNoM3 + "/pay-balance", m3, null));
            assertEquals("PENDING", queryString(env,
                    "SELECT status FROM mall_group_buy_group WHERE id = ?", Long.parseLong(groupId)));
            assertEquals(2L, countRows(env,
                    "SELECT paid_members AS c FROM mall_group_buy_group WHERE id = ?", Long.parseLong(groupId)));

            // Pay winner -> paid=3 triggers one-time SUCCESS for all paid members
            String winnerPayNo = queryString(env,
                    "SELECT pay_order_no FROM mall_group_buy_participant WHERE group_id = ? AND member_id = ?",
                    Long.parseLong(groupId), winnerMemberId);
            String winnerOrderNo = queryString(env,
                    "SELECT order_no FROM mall_order WHERE pay_order_no = ?", winnerPayNo);
            String winnerOrderItemId = queryString(env,
                    "SELECT id FROM mall_order_item WHERE pay_order_no = ?", winnerPayNo);
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + winnerPayNo + "/pay-balance",
                    winnerToken, null));
            JsonObject succeeded = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/groups/" + groupNo, null)).body());
            assertEquals("SUCCESS", succeeded.getJsonObject("group").getString("status"));
            assertNotNull(succeeded.getJsonObject("group").getString("succeededAt"));
            assertEquals(3, succeeded.getJsonObject("group").getInteger("joinedMembers"));
            assertEquals(3, succeeded.getJsonObject("group").getInteger("paidMembers"));
            for (Object raw : succeeded.getJsonArray("participants")) {
                JsonObject p = (JsonObject) raw;
                if (!"RELEASED".equals(p.getString("status"))) {
                    assertEquals("SUCCESS", p.getString("status"));
                }
            }
            // Repeated payment callback / balance confirmation remains idempotent
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + winnerPayNo + "/pay-balance",
                    winnerToken, null));
            assertEquals(3L, countRows(env,
                    "SELECT paid_members AS c FROM mall_group_buy_group WHERE id = ?", Long.parseLong(groupId)));
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_group_buy_group WHERE tenant_id = 'default' AND group_no = ?",
                    groupNo));

            // 4) After group success shipment + completion settlement are allowed
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + orderNoM1 + "/shipments",
                    merchantAToken, new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰")
                            .put("trackingNo", "H1-OK-1")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", openRes.getJsonObject("order").getJsonArray("orders")
                                            .getJsonObject(0).getJsonArray("items").getJsonObject(0).getString("id"))
                                    .put("quantity", 1)))));
            JsonObject completedM1 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/orders/" + orderNoM1 + "/complete", m1, null)).body());
            assertEquals("COMPLETED", completedM1.getJsonObject("order").getString("status"));
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + winnerOrderNo + "/shipments",
                    merchantAToken, new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰")
                            .put("trackingNo", "H1-OK-3")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", winnerOrderItemId).put("quantity", 1)))));

            // 5) Normal order and seckill paths are not gated by group-buy logic (zero regression)
            JsonObject normalOrder = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/orders", m4, new JsonObject()
                            .put("idempotencyKey", "h1-normal")
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("receiverName", "H1买家4").put("receiverMobile", "13900131004")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("skuId", skuA).put("quantity", 1))))).body());
            String normalPayNo = normalOrder.getJsonObject("payOrder").getString("payOrderNo");
            assertEquals("NORMAL", normalOrder.getJsonObject("payOrder").getString("orderType"));
            String normalOrderNo = normalOrder.getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            String normalItemId = normalOrder.getJsonArray("orders").getJsonObject(0)
                    .getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + normalPayNo + "/pay-balance",
                    m4, null));
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + normalOrderNo + "/shipments",
                    merchantAToken, new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰")
                            .put("trackingNo", "H1-NORMAL")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", normalItemId).put("quantity", 1)))));
            assertEquals("COMPLETED", new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/orders/" + normalOrderNo + "/complete", m4, null)).body())
                    .getJsonObject("order").getString("status"));

            JsonObject seckillAct = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/seckill/activities", merchantAToken, new JsonObject()
                            .put("title", "H1回归秒杀").put("startAt", startAt).put("endAt", endAt)
                            .put("status", "ACTIVE"))).body());
            String seckillActId = seckillAct.getJsonObject("activity").getString("id");
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/seckill/activities/" + seckillActId + "/items", merchantAToken,
                    new JsonObject().put("skuId", skuA).put("seckillPriceCents", 2500L)
                            .put("totalStock", 2).put("onceLimit", 1).put("userTotalLimit", 1)
                            .put("status", "ACTIVE")));
            JsonObject seckillOrder = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/seckill/orders", m4, new JsonObject()
                            .put("idempotencyKey", "h1-seckill")
                            .put("activityId", seckillActId).put("skuId", skuA).put("quantity", 1)
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("receiverName", "H1买家4").put("receiverMobile", "13900131004")
                            .put("receiverAddress", "杭州市西湖区"))).body());
            String seckillPayNo = seckillOrder.getJsonObject("payOrder").getString("payOrderNo");
            assertEquals("SECKILL", seckillOrder.getJsonObject("payOrder").getString("orderType"));
            String seckillOrderNo = seckillOrder.getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            String seckillItemId = seckillOrder.getJsonArray("orders").getJsonObject(0)
                    .getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + seckillPayNo + "/pay-balance",
                    m4, null));
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + seckillOrderNo + "/shipments",
                    merchantAToken, new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰")
                            .put("trackingNo", "H1-SECKILL")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", seckillItemId).put("quantity", 1)))));
            assertEquals("COMPLETED", new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/orders/" + seckillOrderNo + "/complete", m4, null)).body())
                    .getJsonObject("order").getString("status"));

            // 6) Ledger reconciliation remains balanced after group-buy and regression flows
            ReconcileReport report = await(new LedgerFacade(env.setup).reconciliation().reconcile("mall-default"));
            assertTrue(report.balanced(), "Expected balanced ledger: " + report);
        }
    }

    private static JsonObject groupOrderBody(String idemKey, String itemId, String groupId, int quantity) {
        JsonObject body = new JsonObject()
                .put("idempotencyKey", idemKey)
                .put("itemId", itemId)
                .put("quantity", quantity)
                .put("payChannel", "LEDGER_BALANCE")
                .put("receiverName", "H1买家")
                .put("receiverMobile", "13900131000")
                .put("receiverAddress", "杭州市西湖区");
        if (groupId != null) {
            body.put("groupId", groupId);
        }
        return body;
    }

    private static JsonObject sku(String code, String name, long price, long stock) {
        return new JsonObject().put("skuCode", code).put("skuName", name)
                .put("spec", new JsonObject().put("color", "default"))
                .put("salePriceCents", price).put("initialStock", stock);
    }

    private String createMerchantSku(TestEnvironment env, String adminToken, String merchantToken,
                                     String categoryId, String spuCode, String skuCode, long price) throws Exception {
        var createResp = send(env, "POST", "/api/v1/mall/merchant/spus", merchantToken,
                new JsonObject().put("spuCode", spuCode).put("categoryId", categoryId)
                        .put("title", "H1商品-" + spuCode).put("itemType", "PHYSICAL")
                        .put("skus", new JsonArray().add(sku(skuCode, "标准款", price, 20))));
        JsonObject spu = new JsonObject(assertStatus(201, createResp).body());
        String spuId = spu.getJsonObject("spu").getString("id");
        String skuId = spu.getJsonArray("skus").getJsonObject(0).getString("id");
        assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuId + "/publish",
                merchantToken, null));
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/audit", adminToken,
                new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));
        return skuId;
    }

    private String merchantId(TestEnvironment env, String token) throws Exception {
        return new JsonObject(assertStatus(200, send(env, "GET", "/api/v1/mall/merchant/me", token)).body())
                .getJsonObject("merchant").getString("merchantId");
    }

    private String registerAndLoginMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile).put("password", "Pass123456!")
                .put("nickname", nickname).put("channel", "H5")));
        return new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/auth/login", null, new JsonObject()
                .put("mobile", mobile).put("password", "Pass123456!").put("channel", "H5"))).body())
                .getString("accessToken");
    }

    private long getMyMemberId(TestEnvironment env, String token) throws Exception {
        return Long.parseLong(new JsonObject(assertStatus(200, send(env, "GET",
                "/api/v1/mall/members/me", token)).body()).getString("id"));
    }

    private void fundMemberBalance(TestEnvironment env, long memberId, long amountCents) throws Exception {
        LedgerFacade ledger = new LedgerFacade(env.setup);
        String ledgerCode = "mall-default";
        String memberIdStr = Long.toUnsignedString(memberId);
        await(ledger.assets().registerAsset(new RegisterAssetCommand("CNY", "Chinese Yuan", 2, "¥")));
        Account fundingAcct = await(ledger.accounts().createOrGetAccount(new CreateAccountCommand(
                ledgerCode, "MALL:FUNDING:1", "Funding", "CNY",
                AccountType.ASSET, Direction.DEBIT, "PLATFORM", "1", OverdraftPolicy.ALLOW, null)));
        Account buyerAcct = await(ledger.accounts().createOrGetAccount(new CreateAccountCommand(
                ledgerCode, LedgerGateMallLedgerPort.accountCode("BUYER_BALANCE", memberId),
                "Buyer Balance", "CNY",
                AccountType.LIABILITY, Direction.CREDIT, "MEMBER", memberIdStr, OverdraftPolicy.FORBID, null)));
        await(ledger.posting().postTransaction(new PostTxCommand(
                ledgerCode, "fund-h1-" + memberIdStr + "-" + UUID.randomUUID(), TxType.GRANT,
                List.of(
                        new EntryCommand(fundingAcct.id(), "CNY", Direction.DEBIT, amountCents),
                        new EntryCommand(buyerAcct.id(), "CNY", Direction.CREDIT, amountCents)),
                "TOPUP", memberIdStr, "Seed", null, "test")));
    }

    private static long countRows(TestEnvironment env, String sql, Object... args) throws Exception {
        var rows = await(env.setup.preparedQuery(sql).execute(Tuple.wrap(args))).iterator();
        return rows.next().getLong("c");
    }

    private static String queryString(TestEnvironment env, String sql, Object... args) throws Exception {
        var rows = await(env.setup.preparedQuery(sql).execute(Tuple.wrap(args))).iterator();
        if (!rows.hasNext()) {
            return null;
        }
        Object value = rows.next().getValue(0);
        return value == null ? null : String.valueOf(value);
    }

    private static String utc(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS).toString();
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token)
            throws Exception {
        return send(env, method, path, token, null);
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token,
                                      JsonObject body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + env.port + path)).timeout(Duration.ofSeconds(30));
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
        assertEquals(expected, response.statusCode(),
                "Unexpected status " + response.statusCode() + ": " + response.body());
        return response;
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword))).body())
                .getString("accessToken");
    }

    private String createCategory(TestEnvironment env, String adminToken, String code, String name)
            throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", "0").put("categoryCode", code).put("name", name))).body())
                .getString("id");
    }

    private String onboardMerchant(TestEnvironment env, String adminToken, String code,
                                   String name, String username) throws Exception {
        JsonObject app = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/b2b2c/onboarding/applications", null, new JsonObject()
                        .put("idempotencyKey", "h1-app-" + UUID.randomUUID())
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
