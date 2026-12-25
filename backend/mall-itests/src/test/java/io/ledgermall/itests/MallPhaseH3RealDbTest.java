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
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase H3:
 * public pending group list and safe share view without contact data, two-account open/share/join/pay
 * -> group success -> shipment/completion replay, group success notification with duplicate event/retry
 * idempotency, full/expired/cancelled/failed-refund visibility, and admin/merchant group record scoping.
 */
final class MallPhaseH3RealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-h3-payment-hmac-secret-32b";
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
    void pendingShareJoinSuccessNotificationAndFailureDisplay(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        try (var env = new TestEnvironment(tempDir.resolve("h3"))) {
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
            await(env.start(cfg, List.of(
                    new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String admin = loginAdmin(env);
            String catId = createCategory(env, admin, "H3_CAT", "H3拼团商品");
            String merchantToken = onboardMerchant(env, admin, "H3_MA", "H3店铺A", "h3_owner_a");
            String merchantId = merchantId(env, merchantToken);
            String skuId = createMerchantSku(env, admin, merchantToken, catId,
                    "H3_SPU_A", "H3_SKU_A", 6000L, 30L);
            String m1 = registerAndLoginMember(env, "13900339001", "H3买家1");
            String m2 = registerAndLoginMember(env, "13900339002", "H3买家2");
            String m3 = registerAndLoginMember(env, "13900339003", "H3买家3");
            String m4 = registerAndLoginMember(env, "13900339004", "H3买家4");
            long m1Id = getMyMemberId(env, m1);
            long m2Id = getMyMemberId(env, m2);
            long m3Id = getMyMemberId(env, m3);
            long m4Id = getMyMemberId(env, m4);
            for (long id : List.of(m1Id, m2Id, m3Id, m4Id)) {
                fundMemberBalance(env, id, 200_000L);
            }
            Instant now = Instant.now();
            String startAt = utc(now.minus(5, ChronoUnit.MINUTES));
            String endAt = utc(now.plus(1, ChronoUnit.DAYS));

            String activityId = createActivity(env, merchantToken, "H3周末双人团", startAt, endAt);
            String itemId = createItem(env, merchantToken, activityId, skuId,
                    4200L, 2, 10, 2, 30);

            // Member 1 opens group and pays; pending list and share view expose only safe masked fields.
            JsonObject open1 = placeGroupOrder(env, m1, "h3-open-1", itemId, null, 1);
            String groupId = open1.getJsonObject("group").getString("id");
            String groupNo = open1.getJsonObject("group").getString("groupNo");
            String payNo1 = open1.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            String orderNo1 = open1.getJsonObject("order").getJsonArray("orders").getJsonObject(0)
                    .getJsonObject("order").getString("orderNo");
            String orderItemId1 = open1.getJsonObject("order").getJsonArray("orders").getJsonObject(0)
                    .getJsonArray("items").getJsonObject(0).getString("id");
            payBalance(env, m1, payNo1);
            JsonObject pending = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/activities/" + activityId + "/groups?itemId=" + itemId
                            + "&page=1&pageSize=10", null)).body());
            CONTRACT.validateResponse(OPS.get("mallListStoreGroupBuyGroups"), pending);
            assertEquals(1L, pending.getLong("total"));
            JsonObject pendingItem = pending.getJsonArray("items").getJsonObject(0);
            assertEquals(groupNo, pendingItem.getString("groupNo"));
            assertEquals(itemId, pendingItem.getString("itemId"));
            assertEquals("H**", pendingItem.getString("leaderDisplayName"));
            assertNotNull(pending.getString("serverTime"));
            String pendingRaw = pending.encode();
            assertFalse(pendingRaw.contains("13900339001"));
            assertFalse(pendingRaw.contains("H3买家1"));
            assertFalse(pendingRaw.contains("payOrderNo"));
            assertFalse(pendingRaw.contains("memberId"));

            String shareRaw = assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/groups/" + groupNo + "/share", null)).body();
            JsonObject share = new JsonObject(shareRaw);
            CONTRACT.validateResponse(OPS.get("mallGetGroupBuyGroupShare"), share);
            assertEquals(groupId, share.getString("groupId"));
            assertEquals(activityId, share.getString("activityId"));
            assertEquals(groupNo, share.getString("groupNo"));
            assertEquals("H3周末双人团", share.getString("activityTitle"));
            assertEquals("H3商品-H3_SPU_A", share.getString("spuTitle"));
            assertEquals(4200L, share.getLong("groupPriceCents"));
            assertEquals(1, share.getInteger("joinedMembers"));
            assertEquals(1, share.getInteger("paidMembers"));
            assertEquals("PENDING", share.getString("status"));
            assertEquals("H**", share.getString("leaderDisplayName"));
            assertNotNull(share.getString("serverTime"));
            assertFalse(shareRaw.contains("13900339001"));
            assertFalse(shareRaw.contains("H3买家1"));
            assertFalse(shareRaw.contains("receiverMobile"));
            assertFalse(shareRaw.contains("payOrderNo"));
            assertFalse(shareRaw.contains("memberId"));

            // Member 2 joins from the share payload and pays; group succeeds exactly once.
            JsonObject join2 = placeGroupOrder(env, m2, "h3-join-2", itemId,
                    share.getString("groupId"), 1);
            String payNo2 = join2.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            payBalance(env, m2, payNo2);
            JsonObject success = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/groups/" + groupNo, null)).body());
            CONTRACT.validateResponse(OPS.get("mallGetGroupBuyGroup"), success);
            assertEquals("SUCCESS", success.getJsonObject("group").getString("status"));
            assertEquals(2, success.getJsonObject("group").getInteger("joinedMembers"));
            assertEquals(2, success.getJsonObject("group").getInteger("paidMembers"));
            assertNotNull(success.getJsonObject("group").getString("succeededAt"));
            for (Object raw : success.getJsonArray("participants")) {
                assertEquals("SUCCESS", ((JsonObject) raw).getString("status"));
            }
            // Pending list no longer contains the succeeded group.
            JsonObject pendingAfter = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/activities/" + activityId + "/groups?itemId=" + itemId,
                    null)).body());
            assertEquals(0L, pendingAfter.getLong("total"));

            // Group success outbox notification reaches each paid member once and survives event replay.
            waitUntil(() -> notificationCount(env, m1, "GROUP_BUY_SUCCESS", groupNo) == 1L, 12_000L);
            waitUntil(() -> notificationCount(env, m2, "GROUP_BUY_SUCCESS", groupNo) == 1L, 12_000L);
            JsonObject notifications1 = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/notifications?page=1&pageSize=20&eventType=GROUP_BUY_SUCCESS", m1, null)).body());
            CONTRACT.validateResponse(OPS.get("mallListNotifications"), notifications1);
            JsonObject notification = notifications1.getJsonArray("items").getJsonObject(0);
            assertEquals("GROUP_BUY_SUCCESS", notification.getString("eventType"));
            assertEquals(groupNo, notification.getString("bizNo"));
            assertTrue(notification.getString("content").contains("H3周末双人团"));
            assertTrue(notification.getString("content").contains(groupNo));
            // Replay payment confirmation and inject duplicate success outbox event: no duplicate inbox rows.
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + payNo1 + "/pay-balance", m1, null));
            long duplicateId = insertOutboxEvent(env, "mall.group_buy.success",
                    "GROUP_BUY_SUCCESS:REPLAY:" + UUID.randomUUID(),
                    new JsonObject().put("tenantId", "default").put("groupId", groupId)
                            .put("groupNo", groupNo).encode());
            waitUntil(() -> outboxStatus(env, duplicateId).equals("DONE"), 12_000L);
            assertEquals(1L, notificationCount(env, m1, "GROUP_BUY_SUCCESS", groupNo));
            assertEquals(1L, notificationCount(env, m2, "GROUP_BUY_SUCCESS", groupNo));
            assertEquals(0L, notificationCount(env, m3, "GROUP_BUY_SUCCESS", groupNo));

            // Successful group now allows shipment + completion; replays remain idempotent.
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + orderNo1 + "/shipments",
                    merchantToken, new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰")
                            .put("trackingNo", "H3-OK-1")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", orderItemId1).put("quantity", 1)))));
            JsonObject completed = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/orders/" + orderNo1 + "/complete", m1, null)).body());
            assertEquals("COMPLETED", completed.getJsonObject("order").getString("status"));
            JsonObject replayComplete = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/orders/" + orderNo1 + "/complete", m1, null)).body());
            assertEquals("COMPLETED", replayComplete.getJsonObject("order").getString("status"));

            // Full group rejects another member and cannot be joined.
            HttpResponse<String> fullJoin = send(env, "POST", "/api/v1/mall/group-buys/orders", m3,
                    groupOrderBody("h3-full-join", itemId, groupId, 1));
            assertEquals(409, fullJoin.statusCode(), fullJoin.body());
            assertEquals("MALL_GROUP_BUY_GROUP_CLOSED",
                    new JsonObject(fullJoin.body()).getString("errorCode"));

            // Payment cancellation: unpaid placeholder cancel releases slot/stock and is visible in mine.
            String activity2 = createActivity(env, merchantToken, "H3活动2", startAt, endAt);
            String item2 = createItem(env, merchantToken, activity2, skuId, 4000L, 3, 5, 2, 30);
            JsonObject openCancel = placeGroupOrder(env, m3, "h3-cancel-open", item2, null, 1);
            String cancelGroupNo = openCancel.getJsonObject("group").getString("groupNo");
            String cancelPayNo = openCancel.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + cancelPayNo + "/cancel", m3, null));
            JsonObject cancelShare = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/groups/" + cancelGroupNo + "/share", null)).body());
            assertEquals("PENDING", cancelShare.getString("status"));
            assertEquals(0, cancelShare.getInteger("joinedMembers"));
            JsonObject mineM3 = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/mine?page=1&pageSize=10", m3, null)).body());
            CONTRACT.validateResponse(OPS.get("mallListMyGroupBuys"), mineM3);
            assertNotNull(mineM3.getString("serverTime"));
            JsonObject cancelMine = mineM3.getJsonArray("items").stream()
                    .map(JsonObject.class::cast)
                    .filter(it -> cancelGroupNo.equals(it.getString("groupNo")))
                    .findFirst().orElseThrow();
            assertEquals("RELEASED", cancelMine.getString("participantStatus"));
            assertEquals("PENDING", cancelMine.getString("groupStatus"));
            assertEquals("BUYER_CANCELLED", cancelMine.getString("releaseReason"));

            // Expired share link: pending list excludes expired, share reports PENDING/expired then FAILED
            // after compensation, and my-groups exposes failed refund progress.
            JsonObject openExpire = placeGroupOrder(env, m4, "h3-expire-open", item2, null, 1);
            String expireGroupId = openExpire.getJsonObject("group").getString("id");
            String expireGroupNo = openExpire.getJsonObject("group").getString("groupNo");
            String expirePayNo = openExpire.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            payBalance(env, m4, expirePayNo);
            forceExpirePast(env, expireGroupNo);
            JsonObject expiredPendingList = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/activities/" + activity2 + "/groups?itemId=" + item2, null)).body());
            assertEquals(0L, expiredPendingList.getLong("total"));
            JsonObject expiredShareBefore = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/groups/" + expireGroupNo + "/share", null)).body());
            CONTRACT.validateResponse(OPS.get("mallGetGroupBuyGroupShare"), expiredShareBefore);
            assertEquals("PENDING", expiredShareBefore.getString("status"));
            assertFalse(Instant.parse(expiredShareBefore.getString("serverTime"))
                    .isBefore(Instant.parse(expiredShareBefore.getString("expiresAt"))));
            JsonObject comp = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/payment-compensate-now", admin, null)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminTriggerPaymentCompensate"), comp);
            waitUntil(() -> {
                HttpResponse<String> resp = send(env, "GET",
                        "/api/v1/mall/group-buys/groups/" + expireGroupNo + "/share", null);
                return resp.statusCode() == 200
                        && "FAILED".equals(new JsonObject(resp.body()).getString("status"));
            }, 10_000L);
            JsonObject expiredShare = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/groups/" + expireGroupNo + "/share", null)).body());
            CONTRACT.validateResponse(OPS.get("mallGetGroupBuyGroupShare"), expiredShare);
            assertEquals("FAILED", expiredShare.getString("status"));
            assertEquals("GROUP_BUY_EXPIRED", expiredShare.getString("failureReason"));
            JsonObject mineM4 = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/mine?page=1&pageSize=10", m4, null)).body());
            CONTRACT.validateResponse(OPS.get("mallListMyGroupBuys"), mineM4);
            JsonObject failedMine = mineM4.getJsonArray("items").stream()
                    .map(JsonObject.class::cast)
                    .filter(it -> expireGroupNo.equals(it.getString("groupNo")))
                    .findFirst().orElseThrow();
            assertEquals("FAILED", failedMine.getString("groupStatus"));
            assertEquals("REFUNDED", failedMine.getString("participantStatus"));
            assertNotNull(failedMine.getString("afterSaleNo"));
            assertEquals("REFUNDED", failedMine.getString("afterSaleStatus"));
            assertEquals("SUCCEEDED", failedMine.getString("refundStatusDetail"));
            assertEquals(4000L, failedMine.getLong("refundBuyerCents"));
            assertNotNull(failedMine.getString("refundedAt"));
            assertEquals(200_000L, buyerBalance(env, m4Id));
            assertEquals(item2, failedMine.getString("itemId"));
            assertNotNull(expireGroupId);

            // Admin & merchant group record pages are scoped and expose status/progress fields.
            JsonObject adminRecords = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/group-buys/groups?activityId=" + activityId + "&page=1&pageSize=20",
                    admin, null)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminListGroupBuyGroups"), adminRecords);
            assertEquals(1L, adminRecords.getLong("total"));
            assertEquals(groupNo, adminRecords.getJsonArray("items").getJsonObject(0).getString("groupNo"));
            assertEquals("SUCCESS", adminRecords.getJsonArray("items").getJsonObject(0).getString("status"));
            JsonObject adminAll = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/group-buys/groups?page=1&pageSize=20", admin, null)).body());
            assertTrue(adminAll.getLong("total") >= 3L);
            JsonObject merchantRecords = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/group-buys/groups?activityId=" + activityId + "&page=1&pageSize=20",
                    merchantToken, null)).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantListGroupBuyGroups"), merchantRecords);
            assertEquals(1L, merchantRecords.getLong("total"));
            assertEquals(groupNo, merchantRecords.getJsonArray("items").getJsonObject(0).getString("groupNo"));
            assertEquals(merchantId, merchantRecords.getJsonArray("items").getJsonObject(0).getString("merchantId"));

            ReconcileReport report = await(new LedgerFacade(env.setup)
                    .reconciliation().reconcile("mall-default"));
            assertTrue(report.balanced(), "Expected balanced ledger: " + report);
        }
    }

    private void forceExpirePast(TestEnvironment env, String groupNo) throws Exception {
        await(env.setup.preparedQuery("""
                UPDATE mall_group_buy_group
                SET created_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 10 SECOND),
                    expires_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 5 SECOND),
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = 'default' AND group_no = ?
                """).execute(Tuple.of(groupNo)));
    }

    @FunctionalInterface
    private interface ThrowingBooleanSupplier {
        boolean getAsBoolean() throws Exception;
    }

    private static void waitUntil(ThrowingBooleanSupplier condition, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100L);
        }
        fail("Condition not satisfied within " + timeoutMs + " ms");
    }

    private String createActivity(TestEnvironment env, String merchantToken, String title,
                                  String startAt, String endAt) throws Exception {
        JsonObject act = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/merchant/group-buys/activities", merchantToken, new JsonObject()
                        .put("title", title).put("startAt", startAt).put("endAt", endAt)
                        .put("buyerEntryEnabled", true).put("status", "ACTIVE"))).body());
        return act.getJsonObject("activity").getString("id");
    }

    private String createItem(TestEnvironment env, String merchantToken, String activityId, String skuId,
                              long priceCents, int groupSize, int totalStock, int purchaseLimit,
                              int validMinutes) throws Exception {
        JsonObject item = new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/merchant/group-buys/activities/" + activityId + "/items", merchantToken,
                new JsonObject().put("skuId", skuId).put("groupPriceCents", priceCents)
                        .put("groupSize", groupSize).put("totalStock", totalStock)
                        .put("purchaseLimit", purchaseLimit).put("groupValidMinutes", validMinutes)
                        .put("sortOrder", 0).put("status", "ACTIVE"))).body());
        return item.getString("id");
    }

    private static JsonObject groupOrderBody(String idemKey, String itemId, String groupId, int quantity) {
        JsonObject body = new JsonObject()
                .put("idempotencyKey", idemKey)
                .put("itemId", itemId)
                .put("quantity", quantity)
                .put("payChannel", "LEDGER_BALANCE")
                .put("receiverName", "H3买家")
                .put("receiverMobile", "13900339000")
                .put("receiverAddress", "杭州市西湖区");
        if (groupId != null) {
            body.put("groupId", groupId);
        }
        return body;
    }

    private JsonObject placeGroupOrder(TestEnvironment env, String token, String idemKey, String itemId,
                                       String groupId, int quantity) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/group-buys/orders", token,
                groupOrderBody(idemKey, itemId, groupId, quantity))).body());
    }

    private void payBalance(TestEnvironment env, String token, String payOrderNo) throws Exception {
        assertStatus(200, send(env, "POST",
                "/api/v1/mall/pay-orders/" + payOrderNo + "/pay-balance", token, null));
    }

    private long notificationCount(TestEnvironment env, String token, String eventType,
                                  String bizNo) {
        try {
            HttpResponse<String> resp = send(env, "GET",
                    "/api/v1/mall/notifications?page=1&pageSize=50&eventType=" + eventType, token);
            if (resp.statusCode() != 200) return -1L;
            return new JsonObject(resp.body()).getJsonArray("items").stream()
                    .map(JsonObject.class::cast)
                    .filter(it -> bizNo.equals(it.getString("bizNo")))
                    .count();
        } catch (Exception e) {
            return -1L;
        }
    }

    private static long insertOutboxEvent(TestEnvironment env, String topic, String bizKey, String payload)
            throws Exception {
        var res = await(env.setup.preparedQuery("""
                INSERT INTO sys_outbox_event
                    (topic, biz_key, payload, status, retry_count, max_retries, available_at, created_at, updated_at)
                VALUES (?, ?, ?, 'PENDING', 0, 8, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """).execute(Tuple.of(topic, bizKey, payload)));
        return res.property(io.vertx.mysqlclient.MySQLClient.LAST_INSERTED_ID);
    }

    private static String outboxStatus(TestEnvironment env, long id) {
        try {
            var rows = await(env.setup.preparedQuery("SELECT status FROM sys_outbox_event WHERE id = ?")
                    .execute(Tuple.of(id))).iterator();
            return rows.hasNext() ? rows.next().getString("status") : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static long buyerBalance(TestEnvironment env, long memberId) throws Exception {
        var rows = await(env.setup.preparedQuery("""
                SELECT COALESCE(MAX(balance), 0) AS balance
                FROM ledger_account
                WHERE ledger_code = 'mall-default' AND account_code = ?
                """).execute(Tuple.of(
                LedgerGateMallLedgerPort.accountCode("BUYER_BALANCE", memberId))));
        return rows.iterator().next().getLong("balance");
    }

    private static String utc(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS).toString();
    }

    private static JsonObject sku(String code, String name, long price, long stock) {
        return new JsonObject().put("skuCode", code).put("skuName", name)
                .put("spec", new JsonObject().put("color", "default"))
                .put("salePriceCents", price).put("initialStock", stock);
    }

    private String createMerchantSku(TestEnvironment env, String adminToken, String merchantToken,
                                     String categoryId, String spuCode, String skuCode,
                                     long price, long stock) throws Exception {
        var createResp = send(env, "POST", "/api/v1/mall/merchant/spus", merchantToken,
                new JsonObject().put("spuCode", spuCode).put("categoryId", categoryId)
                        .put("title", "H3商品-" + spuCode).put("itemType", "PHYSICAL")
                        .put("skus", new JsonArray().add(sku(skuCode, "标准款", price, stock))));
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
                ledgerCode, "fund-h3-" + memberIdStr + "-" + UUID.randomUUID(), TxType.GRANT,
                List.of(
                        new EntryCommand(fundingAcct.id(), "CNY", Direction.DEBIT, amountCents),
                        new EntryCommand(buyerAcct.id(), "CNY", Direction.CREDIT, amountCents)),
                "TOPUP", memberIdStr, "Seed", null, "test")));
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token)
            throws Exception {
        return send(env, method, path, token, null);
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token,
                                      JsonObject body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + env.port + path)).timeout(Duration.ofSeconds(30));
        if (token != null && !token.isBlank()) {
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

    private static HttpResponse<String> assertStatus(int expected, HttpResponse<String> response) {
        assertEquals(expected, response.statusCode(),
                "Unexpected status " + response.statusCode() + ": " + response.body());
        return response;
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        JsonObject payload = new JsonObject().put("username", "admin").put("password", env.seedPassword);
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/auth/login", null, payload)).body())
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
                        .put("idempotencyKey", "h3-app-" + UUID.randomUUID())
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
