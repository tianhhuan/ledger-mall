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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase H4 operational analytics:
 * fixed cross-day refund sample, multi-merchant split pay order, failed/succeeded group-buy,
 * coupon issue/redemption, real browse funnel events (not order-derived), duplicate/late events,
 * idempotent historical recomputation, dataUpdatedAt, and admin/merchant tenant isolation.
 */
final class MallPhaseH4RealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-h4-payment-hmac-secret-32b";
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
    void dailyReportReconcilesCrossDayRefundSplitOrderFailedGroupFunnelAndIsolation(@TempDir Path tempDir)
            throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        try (var env = new TestEnvironment(tempDir.resolve("h4"))) {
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
            String catId = createCategory(env, admin, "H4_CAT", "H4经营分析");
            String merchantA = onboardMerchant(env, admin, "H4_MA", "H4店铺A", "h4_owner_a");
            String merchantB = onboardMerchant(env, admin, "H4_MB", "H4店铺B", "h4_owner_b");
            String merchantAId = merchantId(env, merchantA);
            String merchantBId = merchantId(env, merchantB);
            String skuA = createMerchantSku(env, admin, merchantA, catId,
                    "H4_SPU_A", "H4_SKU_A", 3000L, 50L);
            String skuB = createMerchantSku(env, admin, merchantB, catId,
                    "H4_SPU_B", "H4_SKU_B", 2000L, 50L);

            String m1 = registerAndLoginMember(env, "13900449001", "H4会员甲");
            String m2 = registerAndLoginMember(env, "13900449002", "H4会员乙");
            String m3 = registerAndLoginMember(env, "13900449003", "H4会员丙");
            long m1Id = getMyMemberId(env, m1);
            long m2Id = getMyMemberId(env, m2);
            long m3Id = getMyMemberId(env, m3);
            for (long id : List.of(m1Id, m2Id, m3Id)) {
                fundMemberBalance(env, id, 200_000L);
            }

            // Merchant A coupon so merchant-scoped coupon issue/redemption is visible only to A.
            String couponTemplateId = createMerchantCoupon(env, merchantA, "H4_MA_COUPON", "H4店铺满减券", 500L);

            // Day-1 sample: cross-merchant split pay order (A 3000 + B 2000),
            // member 1 second A order (3000 - 500 coupon = 2500), member 2 B order 2000.
            String m1CouponNo = claimCoupon(env, m1, couponTemplateId);
            JsonObject split = placeOrder(env, m1, "h4-m1-split", List.of(
                    line(skuA, 1), line(skuB, 1)), null);
            String splitPayNo = split.getJsonObject("payOrder").getString("payOrderNo");
            assertEquals(5000L, split.getJsonObject("payOrder").getLong("payAmountCents"));
            assertEquals(2, split.getJsonArray("orders").size());
            payBalance(env, m1, splitPayNo);

            JsonObject m1Second = placeOrder(env, m1, "h4-m1-a2", List.of(line(skuA, 1)), m1CouponNo);
            String m1SecondPayNo = m1Second.getJsonObject("payOrder").getString("payOrderNo");
            assertEquals(2500L, m1Second.getJsonObject("payOrder").getLong("payAmountCents"));
            payBalance(env, m1, m1SecondPayNo);

            JsonObject m2Order = placeOrder(env, m2, "h4-m2-b1", List.of(line(skuB, 1)), null);
            String m2PayNo = m2Order.getJsonObject("payOrder").getString("payOrderNo");
            JsonObject m2OrderNode = m2Order.getJsonArray("orders").getJsonObject(0).getJsonObject("order");
            String m2OrderNo = m2OrderNode.getString("orderNo");
            String m2OrderItemId = m2Order.getJsonArray("orders").getJsonObject(0)
                    .getJsonArray("items").getJsonObject(0).getString("id");
            payBalance(env, m2, m2PayNo);

            // Shift day-1 paid flow, ORDER_PAID funnel events and coupon issue/use to yesterday.
            await(env.setup.query("""
                    UPDATE mall_order
                    SET paid_at = DATE_SUB(paid_at, INTERVAL 1 DAY),
                        updated_at = DATE_SUB(updated_at, INTERVAL 1 DAY)
                    WHERE tenant_id = 'default' AND paid_at IS NOT NULL
                    """).execute());
            await(env.setup.query("""
                    UPDATE mall_pay_order
                    SET paid_at = DATE_SUB(paid_at, INTERVAL 1 DAY),
                        updated_at = DATE_SUB(updated_at, INTERVAL 1 DAY)
                    WHERE tenant_id = 'default' AND paid_at IS NOT NULL
                    """).execute());
            await(env.setup.query("""
                    UPDATE mall_analytics_event
                    SET occurred_at = DATE_SUB(occurred_at, INTERVAL 1 DAY),
                        received_at = DATE_SUB(received_at, INTERVAL 1 DAY)
                    WHERE tenant_id = 'default' AND event_type = 'ORDER_PAID'
                    """).execute());
            await(env.setup.preparedQuery("""
                    UPDATE mall_user_coupon
                    SET created_at = DATE_SUB(created_at, INTERVAL 1 DAY),
                        used_at = DATE_SUB(used_at, INTERVAL 1 DAY),
                        updated_at = DATE_SUB(updated_at, INTERVAL 1 DAY)
                    WHERE tenant_id = 'default' AND coupon_no = ?
                    """).execute(Tuple.of(m1CouponNo)));

            // Day-2 cross-day refund for member 2's day-1 B order (2000 cents).
            JsonObject asApplied = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/after-sales", m2, new JsonObject()
                            .put("idempotencyKey", "h4-refund-1")
                            .put("orderNo", m2OrderNo)
                            .put("afterSaleType", "REFUND_ONLY")
                            .put("reasonCode", "QUALITY_ISSUE")
                            .put("description", "跨日退款样例")
                            .put("refundShippingCents", 0)
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", m2OrderItemId).put("quantity", 1))))).body());
            String asNo = asApplied.getJsonObject("afterSale").getString("afterSaleNo");
            JsonObject asDone = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/merchant/after-sales/" + asNo + "/review", merchantB,
                    new JsonObject().put("decision", "APPROVE").put("remark", "同意退款"))).body());
            assertEquals("REFUNDED", asDone.getJsonObject("afterSale").getString("status"));

            // Day-2 group-buy: one failed unpaid group (expired) + one succeeded two-member group.
            Instant now = Instant.now();
            String actId = createActivity(env, merchantA, "H4成团率活动",
                    utc(now.minus(5, ChronoUnit.MINUTES)), utc(now.plus(1, ChronoUnit.DAYS)));
            String groupItemId = createGroupItem(env, merchantA, actId, skuA,
                    1000L, 2, 10, 3, 30);
            JsonObject openFailed = placeGroupOrder(env, m1, "h4-g-fail", groupItemId, null, 1);
            String failedGroupNo = openFailed.getJsonObject("group").getString("groupNo");
            await(env.setup.preparedQuery("""
                    UPDATE mall_group_buy_group
                    SET created_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 10 SECOND),
                        expires_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 5 SECOND),
                        updated_at = UTC_TIMESTAMP(3)
                    WHERE tenant_id = 'default' AND group_no = ?
                    """).execute(Tuple.of(failedGroupNo)));
            compensateUntilFailed(env, admin, failedGroupNo);

            JsonObject openSuccess = placeGroupOrder(env, m1, "h4-g-ok-open", groupItemId, null, 1);
            String successGroupNo = openSuccess.getJsonObject("group").getString("groupNo");
            String successGroupId = openSuccess.getJsonObject("group").getString("id");
            String gPay1 = openSuccess.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            payBalance(env, m1, gPay1);
            JsonObject joinSuccess = placeGroupOrder(env, m3, "h4-g-ok-join", groupItemId, successGroupId, 1);
            String gPay2 = joinSuccess.getJsonObject("order").getJsonObject("payOrder").getString("payOrderNo");
            payBalance(env, m3, gPay2);
            JsonObject groupDetail = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/group-buys/groups/" + successGroupNo, null)).body());
            assertEquals("SUCCESS", groupDetail.getJsonObject("group").getString("status"));
            assertNotNull(successGroupNo);

            // Real browse funnel beacon events (day-1 occurredAt), including duplicate replay.
            Instant day1 = now.minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS);
            JsonObject viewEvent = new JsonObject().put("eventId", "h4-view-anon-b")
                    .put("eventType", "PRODUCT_VIEW").put("visitorId", "H4-VISITOR-B")
                    .put("skuId", skuB).put("occurredAt", day1.toString());
            JsonObject firstEvent = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/analytics/events", null, viewEvent)).body());
            CONTRACT.validateResponse(OPS.get("mallRecordAnalyticsEvent"), firstEvent);
            assertFalse(firstEvent.getBoolean("duplicate"));
            assertEquals(merchantBId, firstEvent.getString("merchantId"));
            JsonObject duplicateEvent = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/analytics/events", null, viewEvent)).body());
            assertTrue(duplicateEvent.getBoolean("duplicate"));
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_analytics_event WHERE tenant_id = 'default' AND event_id = 'h4-view-anon-b'"));

            postMemberEvent(env, m1, "h4-view-m1-a", "PRODUCT_VIEW", skuA, day1);
            postMemberEvent(env, m1, "h4-cart-m1-a", "ADD_TO_CART", skuA, day1);
            postMemberEvent(env, m1, "h4-checkout-m1-a", "CHECKOUT_START", skuA, day1);

            String from = utc(now.minus(2, ChronoUnit.DAYS));
            String to = utc(now.plus(1, ChronoUnit.DAYS));
            Instant beforeReport = Instant.now().minusSeconds(1);
            JsonObject adminReport = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/analytics/report?from=" + from + "&to=" + to,
                    admin, null)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminGetAnalyticsReport"), adminReport);

            // Platform totals reconcile with pay_order / after_sale flow tables.
            long paidFlow = queryLong(env, """
                    SELECT COALESCE(SUM(pay_amount_cents), 0) AS v
                    FROM mall_pay_order WHERE tenant_id = 'default' AND status = 'PAID'
                    """);
            long refundFlow = queryLong(env, """
                    SELECT COALESCE(SUM(refund_buyer_cents), 0) AS v
                    FROM mall_after_sale
                    WHERE tenant_id = 'default' AND status = 'REFUNDED'
                    """);
            long paidOrderRows = queryLong(env, """
                    SELECT COUNT(*) AS v FROM mall_order
                    WHERE tenant_id = 'default' AND status NOT IN ('PENDING_PAYMENT', 'CLOSED')
                      AND paid_at IS NOT NULL
                    """);
            assertEquals(11_500L, paidFlow);
            assertEquals(11_500L, adminReport.getLong("paidGmvCents"));
            assertEquals(2_000L, refundFlow);
            assertEquals(2_000L, adminReport.getLong("refundTotalCents"));
            assertEquals(9_500L, adminReport.getLong("netTurnoverCents"));
            assertEquals(paidOrderRows, adminReport.getLong("paidOrderCount"));
            assertEquals(6L, adminReport.getLong("paidOrderCount"));
            assertEquals(11_500L, adminReport.getLong("itemPayableCents"));
            assertEquals(1L, adminReport.getLong("refundCount"));
            assertEquals(3L, adminReport.getLong("paidMemberCount"));
            assertEquals(1L, adminReport.getLong("repeatMemberCount"));
            assertEquals(3333L, adminReport.getLong("repeatPurchaseRateBps"));
            assertEquals(1L, adminReport.getLong("couponIssuedCount"));
            assertEquals(1L, adminReport.getLong("couponUsedCount"));
            assertEquals(10_000L, adminReport.getLong("couponRedemptionRateBps"));
            assertEquals(2L, adminReport.getLong("groupCreatedCount"));
            assertEquals(1L, adminReport.getLong("groupSucceededCount"));
            assertEquals(1L, adminReport.getLong("groupFailedCount"));
            assertEquals(5_000L, adminReport.getLong("groupSuccessRateBps"));
            assertNotNull(adminReport.getString("dataUpdatedAt"));
            assertTrue(Instant.parse(adminReport.getString("dataUpdatedAt")).isAfter(beforeReport));

            JsonArray daily = adminReport.getJsonArray("daily");
            assertEquals(2, daily.size());
            String day1Date = day1.atOffset(java.time.ZoneOffset.UTC).toLocalDate().toString();
            String day2Date = now.atOffset(java.time.ZoneOffset.UTC).toLocalDate().toString();
            JsonObject day1Point = daily.stream().map(JsonObject.class::cast)
                    .filter(p -> day1Date.equals(p.getString("date"))).findFirst().orElseThrow();
            JsonObject day2Point = daily.stream().map(JsonObject.class::cast)
                    .filter(p -> day2Date.equals(p.getString("date"))).findFirst().orElseThrow();
            assertEquals(9_500L, day1Point.getLong("paidGmvCents"));
            assertEquals(0L, day1Point.getLong("refundTotalCents"));
            assertEquals(9_500L, day1Point.getLong("netTurnoverCents"));
            assertEquals(4L, day1Point.getLong("paidOrderCount"));
            assertEquals(2L, day1Point.getLong("paidMemberCount"));
            assertEquals(1L, day1Point.getLong("repeatMemberCount"));
            assertEquals(1L, day1Point.getLong("couponIssuedCount"));
            assertEquals(1L, day1Point.getLong("couponUsedCount"));
            assertEquals(2L, day1Point.getLong("productViewVisitors"));
            assertEquals(1L, day1Point.getLong("addToCartVisitors"));
            assertEquals(1L, day1Point.getLong("checkoutVisitors"));
            assertEquals(2L, day1Point.getLong("paidVisitors"));
            // Funnel is explicitly event-derived, not order count.
            assertNotEquals(day1Point.getLong("paidOrderCount"), day1Point.getLong("paidVisitors"));
            assertEquals(2_000L, day2Point.getLong("paidGmvCents"));
            assertEquals(2_000L, day2Point.getLong("refundTotalCents"));
            assertEquals(0L, day2Point.getLong("netTurnoverCents"));
            assertEquals(2L, day2Point.getLong("paidOrderCount"));
            assertEquals(1L, day2Point.getLong("refundCount"));
            assertEquals(2L, day2Point.getLong("groupCreatedCount"));
            assertEquals(1L, day2Point.getLong("groupSucceededCount"));
            assertEquals(1L, day2Point.getLong("groupFailedCount"));
            assertEquals(2L, day2Point.getLong("paidVisitors"));

            // Rankings: product, repeat member, coupon redemption, group-buy success rate.
            JsonArray productRanking = adminReport.getJsonArray("productRanking");
            assertEquals(2, productRanking.size());
            assertEquals("H4商品-H4_SPU_A", productRanking.getJsonObject(0).getString("spuTitle"));
            assertEquals(7_500L, productRanking.getJsonObject(0).getLong("payableAmountCents"));
            JsonObject topMember = adminReport.getJsonArray("memberRanking").getJsonObject(0);
            assertEquals(Long.toUnsignedString(m1Id), topMember.getString("memberId"));
            assertEquals(8_500L, topMember.getLong("paidGmvCents"));
            assertTrue(topMember.getBoolean("repeatPurchaser"));
            JsonObject couponRank = adminReport.getJsonArray("couponRanking").getJsonObject(0);
            assertEquals(couponTemplateId, couponRank.getString("templateId"));
            assertEquals(1L, couponRank.getLong("issuedCount"));
            assertEquals(1L, couponRank.getLong("usedCount"));
            assertEquals(10_000L, couponRank.getLong("redemptionRateBps"));
            JsonObject groupRank = adminReport.getJsonArray("groupBuyRanking").getJsonObject(0);
            assertEquals(actId, groupRank.getString("activityId"));
            assertEquals(2L, groupRank.getLong("createdGroups"));
            assertEquals(1L, groupRank.getLong("succeededGroups"));
            assertEquals(1L, groupRank.getLong("failedGroups"));
            assertEquals(5_000L, groupRank.getLong("successRateBps"));

            // Late browse event backdated to day-1 + duplicate payment replay + double historical recompute.
            assertStatus(200, send(env, "POST",
                    "/api/v1/mall/pay-orders/" + splitPayNo + "/pay-balance", m1, null));
            JsonObject lateEvent = new JsonObject().put("eventId", "h4-late-view-a")
                    .put("eventType", "PRODUCT_VIEW").put("visitorId", "H4-LATE-VISITOR")
                    .put("skuId", skuA).put("occurredAt", day1.toString());
            JsonObject lateRes = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/analytics/events", null, lateEvent)).body());
            assertFalse(lateRes.getBoolean("duplicate"));

            JsonObject recompute1 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/analytics/recompute", admin, new JsonObject()
                            .put("from", from).put("to", to))).body());
            CONTRACT.validateResponse(OPS.get("mallAdminRecomputeAnalytics"), recompute1);
            assertTrue(recompute1.getInteger("recomputedRows") >= 2);
            assertNotNull(recompute1.getString("dataUpdatedAt"));
            JsonObject recompute2 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/analytics/recompute", admin, new JsonObject()
                            .put("from", from).put("to", to))).body());
            assertEquals(recompute1.getInteger("recomputedRows"), recompute2.getInteger("recomputedRows"));

            JsonObject afterLate = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/analytics/report?from=" + from + "&to=" + to,
                    admin, null)).body());
            assertEquals(11_500L, afterLate.getLong("paidGmvCents"));
            assertEquals(2_000L, afterLate.getLong("refundTotalCents"));
            assertEquals(3L, afterLate.getJsonArray("daily").stream().map(JsonObject.class::cast)
                    .filter(p -> day1Date.equals(p.getString("date"))).findFirst().orElseThrow()
                    .getLong("productViewVisitors"));
            assertEquals(3L, afterLate.getJsonObject("funnel").getLong("productViewVisitors"));
            assertEquals(1L, afterLate.getJsonObject("funnel").getLong("addToCartVisitors"));
            assertEquals(1L, afterLate.getJsonObject("funnel").getLong("checkoutVisitors"));
            assertEquals(3L, afterLate.getJsonObject("funnel").getLong("paidVisitors"));
            assertEquals(1L, countRows(env, """
                    SELECT COUNT(*) AS c FROM mall_analytics_daily
                    WHERE tenant_id = 'default' AND merchant_id = 0 AND stat_date = '""" + day1Date + "'"));

            // Admin merchant filter and Merchant self-service report enforce tenant/merchant isolation.
            JsonObject adminMerchantA = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/analytics/report?from=" + from + "&to=" + to
                            + "&merchantId=" + merchantAId, admin, null)).body());
            CONTRACT.validateResponse(OPS.get("mallAdminGetAnalyticsReport"), adminMerchantA);
            assertEquals(merchantAId, adminMerchantA.getString("merchantId"));
            assertEquals(7_500L, adminMerchantA.getLong("paidGmvCents"));
            assertEquals(0L, adminMerchantA.getLong("refundTotalCents"));
            assertEquals(4L, adminMerchantA.getLong("paidOrderCount"));
            assertEquals(2L, adminMerchantA.getLong("paidMemberCount"));
            assertEquals(1L, adminMerchantA.getLong("repeatMemberCount"));
            assertEquals(5_000L, adminMerchantA.getLong("repeatPurchaseRateBps"));
            assertEquals(1L, adminMerchantA.getLong("couponIssuedCount"));
            assertEquals(1L, adminMerchantA.getLong("couponUsedCount"));
            assertEquals(5_000L, adminMerchantA.getLong("groupSuccessRateBps"));
            assertEquals(2L, adminMerchantA.getJsonObject("funnel").getLong("productViewVisitors"));

            JsonObject merchantAReport = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/analytics/report?from=" + from + "&to=" + to,
                    merchantA, null)).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantGetAnalyticsReport"), merchantAReport);
            assertEquals(merchantAId, merchantAReport.getString("merchantId"));
            assertEquals(adminMerchantA.getLong("paidGmvCents"), merchantAReport.getLong("paidGmvCents"));
            assertEquals(adminMerchantA.getLong("refundTotalCents"), merchantAReport.getLong("refundTotalCents"));
            assertEquals(adminMerchantA.getLong("couponUsedCount"), merchantAReport.getLong("couponUsedCount"));
            assertEquals(adminMerchantA.getLong("groupSuccessRateBps"), merchantAReport.getLong("groupSuccessRateBps"));

            JsonObject merchantBReport = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/merchant/analytics/report?from=" + from + "&to=" + to,
                    merchantB, null)).body());
            CONTRACT.validateResponse(OPS.get("mallMerchantGetAnalyticsReport"), merchantBReport);
            assertEquals(merchantBId, merchantBReport.getString("merchantId"));
            assertEquals(4_000L, merchantBReport.getLong("paidGmvCents"));
            assertEquals(2_000L, merchantBReport.getLong("refundTotalCents"));
            assertEquals(2_000L, merchantBReport.getLong("netTurnoverCents"));
            assertEquals(2L, merchantBReport.getLong("paidOrderCount"));
            assertEquals(2L, merchantBReport.getLong("paidMemberCount"));
            assertEquals(0L, merchantBReport.getLong("repeatMemberCount"));
            assertEquals(0L, merchantBReport.getLong("couponIssuedCount"));
            assertEquals(0L, merchantBReport.getLong("couponUsedCount"));
            assertEquals(0L, merchantBReport.getLong("groupCreatedCount"));
            assertEquals(0L, merchantBReport.getLong("groupSucceededCount"));
            assertEquals(0L, merchantBReport.getLong("groupFailedCount"));
            assertEquals(1L, merchantBReport.getJsonObject("funnel").getLong("productViewVisitors"));
            assertEquals(2L, merchantBReport.getJsonObject("funnel").getLong("paidVisitors"));
            assertEquals(1, merchantBReport.getJsonArray("productRanking").size());
            assertEquals("H4商品-H4_SPU_B",
                    merchantBReport.getJsonArray("productRanking").getJsonObject(0).getString("spuTitle"));
            assertEquals(0, merchantBReport.getJsonArray("groupBuyRanking").size());

            // Invalid/missing event fields validation and cross-tenant isolation via merchant scope.
            assertStatus(400, send(env, "POST", "/api/v1/mall/analytics/events", null,
                    new JsonObject().put("eventId", "h4-bad").put("eventType", "PRODUCT_VIEW")));
            assertEquals(401, send(env, "GET",
                    "/api/v1/mall/merchant/analytics/report?from=" + from + "&to=" + to,
                    admin, null).statusCode());

            ReconcileReport ledgerReport = await(new LedgerFacade(env.setup)
                    .reconciliation().reconcile("mall-default"));
            assertTrue(ledgerReport.balanced(), "Expected balanced ledger: " + ledgerReport);
        }
    }

    private JsonObject line(String skuId, int quantity) {
        return new JsonObject().put("skuId", skuId).put("quantity", quantity);
    }

    private JsonObject placeOrder(TestEnvironment env, String token, String idemKey,
                                  List<JsonObject> lines, String couponNo) throws Exception {
        JsonObject body = new JsonObject()
                .put("idempotencyKey", idemKey)
                .put("payChannel", "LEDGER_BALANCE")
                .put("receiverName", "H4买家")
                .put("receiverMobile", "13900449000")
                .put("receiverAddress", "杭州市西湖区文三路1号")
                .put("items", new JsonArray(new ArrayList<>(lines)));
        if (couponNo != null) {
            body.put("couponNo", couponNo);
        }
        return new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/orders", token, body)).body());
    }

    private String createMerchantCoupon(TestEnvironment env, String merchantToken, String code,
                                        String name, long discountCents) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/merchant/coupon-templates", merchantToken, new JsonObject()
                        .put("templateCode", code)
                        .put("name", name)
                        .put("discountType", "FIXED_AMOUNT")
                        .put("fundingParty", "MERCHANT")
                        .put("platformShareBps", 0)
                        .put("thresholdCents", 0)
                        .put("discountValue", discountCents)
                        .put("totalQuota", 10)
                        .put("perMemberLimit", 2)
                        .put("validFrom", "2026-01-01T00:00:00.000Z")
                        .put("validTo", "2030-01-01T00:00:00.000Z"))).body()).getString("id");
    }

    private String claimCoupon(TestEnvironment env, String memberToken, String templateId) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/coupons/" + templateId + "/claim", memberToken, null)).body())
                .getString("couponNo");
    }

    private void postMemberEvent(TestEnvironment env, String token, String eventId, String eventType,
                                 String skuId, Instant occurredAt) throws Exception {
        JsonObject body = new JsonObject()
                .put("eventId", eventId)
                .put("eventType", eventType)
                .put("skuId", skuId)
                .put("occurredAt", occurredAt.toString());
        JsonObject result = new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/analytics/events", token, body)).body());
        CONTRACT.validateResponse(OPS.get("mallRecordAnalyticsEvent"), result);
        assertFalse(result.getBoolean("duplicate"));
    }

    private void compensateUntilFailed(TestEnvironment env, String admin, String groupNo) throws Exception {
        long deadline = System.currentTimeMillis() + 12_000L;
        while (System.currentTimeMillis() < deadline) {
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/payment-compensate-now", admin, null));
            String status = queryString(env,
                    "SELECT status FROM mall_group_buy_group WHERE tenant_id = 'default' AND group_no = ?",
                    groupNo);
            if ("FAILED".equals(status)) {
                return;
            }
            Thread.sleep(150L);
        }
        fail("Failed group-buy group did not converge to FAILED: " + groupNo);
    }

    private String createActivity(TestEnvironment env, String merchantToken, String title,
                                  String startAt, String endAt) throws Exception {
        JsonObject act = new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/merchant/group-buys/activities", merchantToken, new JsonObject()
                        .put("title", title).put("startAt", startAt).put("endAt", endAt)
                        .put("buyerEntryEnabled", true).put("status", "ACTIVE"))).body());
        return act.getJsonObject("activity").getString("id");
    }

    private String createGroupItem(TestEnvironment env, String merchantToken, String activityId,
                                   String skuId, long priceCents, int groupSize, int totalStock,
                                   int purchaseLimit, int validMinutes) throws Exception {
        JsonObject item = new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/merchant/group-buys/activities/" + activityId + "/items", merchantToken,
                new JsonObject().put("skuId", skuId).put("groupPriceCents", priceCents)
                        .put("groupSize", groupSize).put("totalStock", totalStock)
                        .put("purchaseLimit", purchaseLimit).put("groupValidMinutes", validMinutes)
                        .put("sortOrder", 0).put("status", "ACTIVE"))).body());
        return item.getString("id");
    }

    private JsonObject placeGroupOrder(TestEnvironment env, String token, String idemKey,
                                       String itemId, String groupId, int quantity) throws Exception {
        JsonObject body = new JsonObject()
                .put("idempotencyKey", idemKey)
                .put("itemId", itemId)
                .put("quantity", quantity)
                .put("payChannel", "LEDGER_BALANCE")
                .put("receiverName", "H4拼团买家")
                .put("receiverMobile", "13900449000")
                .put("receiverAddress", "杭州市西湖区文三路1号");
        if (groupId != null) {
            body.put("groupId", groupId);
        }
        return new JsonObject(assertStatus(201, send(env, "POST",
                "/api/v1/mall/group-buys/orders", token, body)).body());
    }

    private void payBalance(TestEnvironment env, String token, String payOrderNo) throws Exception {
        assertStatus(200, send(env, "POST",
                "/api/v1/mall/pay-orders/" + payOrderNo + "/pay-balance", token, null));
    }

    private static long countRows(TestEnvironment env, String sql) throws Exception {
        var rows = await(env.setup.query(sql).execute()).iterator();
        return rows.hasNext() ? rows.next().getLong("c") : 0L;
    }

    private static long queryLong(TestEnvironment env, String sql) throws Exception {
        var rows = await(env.setup.query(sql).execute()).iterator();
        return rows.hasNext() ? rows.next().getLong("v") : 0L;
    }

    private static String queryString(TestEnvironment env, String sql, Object... args) {
        try {
            var rows = await(env.setup.preparedQuery(sql).execute(Tuple.from(args))).iterator();
            return rows.hasNext() ? rows.next().getString(0) : null;
        } catch (Exception e) {
            return null;
        }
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
                        .put("title", "H4商品-" + spuCode).put("itemType", "PHYSICAL")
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
                ledgerCode, "fund-h4-" + memberIdStr + "-" + UUID.randomUUID(), TxType.GRANT,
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
                        .put("idempotencyKey", "h4-app-" + UUID.randomUUID())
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
