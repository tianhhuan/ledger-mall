package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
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
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 integration suite for Phase E3:
 * multi-parcel tracking, evidence upload, after-sale apply/replay/cancel/return/refund,
 * completed-order review & my reviews, and cross-member isolation.
 */
final class MallPhaseE3RealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-payment-hmac-secret-32-bytes";
    private static final byte[] VALID_PNG = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01
    };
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
    void multiParcelEvidenceAfterSaleRefundReviewAndIsolation(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");
        try (var env = new TestEnvironment(tempDir.resolve("e3-path-a"))) {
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
            String memberA = registerAndLoginMember(env, "13900136001", "E3买家A");
            String memberB = registerAndLoginMember(env, "13900136002", "E3买家B");
            String catId = createCategory(env, adminToken, "E3_CAT", "E3售后分类");
            JsonObject spu = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/spus",
                    adminToken, new JsonObject()
                            .put("spuCode", "SPU-E3-1")
                            .put("categoryId", catId)
                            .put("title", "E3多包裹套装")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray()
                                    .add(new JsonObject().put("skuCode", "SKU-E3-A").put("skuName", "主机")
                                            .put("spec", new JsonObject().put("part", "host"))
                                            .put("salePriceCents", 10000).put("initialStock", 10))
                                    .add(new JsonObject().put("skuCode", "SKU-E3-B").put("skuName", "配件")
                                            .put("spec", new JsonObject().put("part", "acc"))
                                            .put("salePriceCents", 5000).put("initialStock", 10))))).body());
            String spuId = spu.getJsonObject("spu").getString("id");
            String skuA = spu.getJsonArray("skus").getJsonObject(0).getString("id");
            String skuB = spu.getJsonArray("skus").getJsonObject(1).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish", adminToken, null));

            // Place and pay order with 2 order items
            JsonObject placed = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberA, new JsonObject()
                            .put("idempotencyKey", "e3-order-1")
                            .put("payChannel", "MOCK_GATEWAY")
                            .put("receiverName", "买家A")
                            .put("receiverMobile", "13900136001")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray()
                                    .add(new JsonObject().put("skuId", skuA).put("quantity", 1))
                                    .add(new JsonObject().put("skuId", skuB).put("quantity", 1))))).body());
            String payNo = placed.getJsonObject("payOrder").getString("payOrderNo");
            String orderNo = placed.getJsonArray("orders").getJsonObject(0).getJsonObject("order").getString("orderNo");
            assertStatus(200, sendSignedCallback(env, "MOCK_GATEWAY", new JsonObject()
                    .put("payOrderNo", payNo)
                    .put("gatewayTradeNo", "GW-E3-001")
                    .put("paidAmountCents", 15000L)
                    .put("currency", "CNY")
                    .put("status", "SUCCEEDED")));
            JsonObject detail = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/orders/" + orderNo, memberA, null)).body());
            JsonArray items = detail.getJsonArray("items");
            String itemA = findBySku(items, skuA).getString("id");
            String itemB = findBySku(items, skuB).getString("id");

            // Two parcels: each order item associated independently
            JsonObject ship1 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/orders/" + orderNo + "/shipments", adminToken, new JsonObject()
                            .put("carrierCode", "SF").put("carrierName", "顺丰速运").put("trackingNo", "SF-E3-1")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", itemA).put("quantity", 1))))).body());
            JsonObject ship2 = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/admin/orders/" + orderNo + "/shipments", adminToken, new JsonObject()
                            .put("carrierCode", "YTO").put("carrierName", "圆通速递").put("trackingNo", "YT-E3-2")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", itemB).put("quantity", 1))))).body());
            String shipmentNo1 = ship1.getJsonObject("shipment").getString("shipmentNo");
            String shipmentNo2 = ship2.getJsonObject("shipment").getString("shipmentNo");
            JsonObject shipments = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/orders/" + orderNo + "/shipments", memberA, null)).body());
            assertEquals(2, shipments.getJsonArray("items").size());
            assertEquals(itemA, findShipmentItemOrderItemId(shipments, shipmentNo1));
            assertEquals(itemB, findShipmentItemOrderItemId(shipments, shipmentNo2));
            JsonObject tracks = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/orders/" + orderNo + "/shipments/" + shipmentNo1 + "/tracks", memberA, null)).body());
            CONTRACT.validateResponse(OPS.get("mallGetMyShipmentTracks"), tracks);
            assertEquals(shipmentNo1, tracks.getString("shipmentNo"));
            assertFalse(tracks.getJsonArray("tracks").isEmpty());

            // Complete order -> review item B and query my reviews
            assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + orderNo + "/complete", memberA, null));
            JsonObject review = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/orders/" + orderNo + "/reviews", memberA, new JsonObject()
                            .put("orderItemId", itemB).put("rating", 5).put("content", "配件很好用"))).body());
            assertEquals("配件很好用", review.getString("content"));
            assertStatus(409, send(env, "POST", "/api/v1/mall/orders/" + orderNo + "/reviews", memberA,
                    new JsonObject().put("orderItemId", itemB).put("rating", 4)));
            JsonObject myReviews = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/reviews/me?orderNo=" + orderNo, memberA, null)).body());
            assertEquals(1, myReviews.getJsonArray("items").size());

            // Upload evidence then apply after-sale; duplicate idempotency replay does not create another record
            HttpResponse<String> upload = sendBytes(env, "POST",
                    "/api/v1/mall/media/stream-upload?bizFolder=after-sales", memberA, "image/png", "proof.png", VALID_PNG);
            assertEquals(201, upload.statusCode(), upload.body());
            String evidenceUrl = new JsonObject(upload.body()).getString("url");
            JsonObject applyBody = new JsonObject()
                    .put("idempotencyKey", "e3-as-1")
                    .put("orderNo", orderNo)
                    .put("afterSaleType", "RETURN_REFUND")
                    .put("reasonCode", "QUALITY_ISSUE")
                    .put("description", "主机故障")
                    .put("evidenceUrls", new JsonArray().add(evidenceUrl))
                    .put("items", new JsonArray().add(new JsonObject()
                            .put("orderItemId", itemA).put("quantity", 1)));
            JsonObject applied = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/after-sales", memberA, applyBody)).body());
            CONTRACT.validateResponse(OPS.get("mallApplyAfterSale"), applied);
            String asNo = applied.getJsonObject("afterSale").getString("afterSaleNo");
            assertEquals(evidenceUrl, applied.getJsonObject("afterSale").getJsonArray("evidenceUrls").getString(0));
            JsonObject replay = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/after-sales", memberA, applyBody)).body());
            assertTrue(replay.getBoolean("idempotentReplay"));
            assertEquals(asNo, replay.getJsonObject("afterSale").getString("afterSaleNo"));
            assertEquals(1L, countRows(env,
                    "SELECT COUNT(*) AS c FROM mall_after_sale WHERE order_no = ? AND idempotency_key = 'e3-as-1'",
                    orderNo));

            // Other member cannot read order or after-sale
            assertStatus(404, send(env, "GET", "/api/v1/mall/orders/" + orderNo, memberB, null));
            assertStatus(404, send(env, "GET", "/api/v1/mall/after-sales/" + asNo, memberB, null));

            // Cancel -> new application -> approve -> return shipment -> confirm receipt -> refunded
            JsonObject cancelled = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/after-sales/" + asNo + "/cancel", memberA, null)).body());
            assertEquals("CANCELLED", cancelled.getJsonObject("afterSale").getString("status"));
            String secondNo = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/after-sales",
                    memberA, applyBody.copy().put("idempotencyKey", "e3-as-2"))).body())
                    .getJsonObject("afterSale").getString("afterSaleNo");
            JsonObject approved = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/after-sales/" + secondNo + "/arbitrate", adminToken,
                    new JsonObject().put("decision", "APPROVE").put("remark", "同意退货"))).body());
            assertEquals("WAIT_BUYER_RETURN", approved.getJsonObject("afterSale").getString("status"));
            JsonObject returned = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/after-sales/" + secondNo + "/return-shipment", memberA,
                    new JsonObject().put("returnCarrierCode", "SF").put("returnTrackingNo", "SF-RET-E3-2"))).body());
            assertEquals("BUYER_RETURNED", returned.getJsonObject("afterSale").getString("status"));
            assertEquals("SF-RET-E3-2", returned.getJsonObject("afterSale").getString("returnTrackingNo"));
            JsonObject confirmed = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/after-sales/" + secondNo + "/confirm-receipt", adminToken,
                    new JsonObject().put("restockOnRefund", true).put("remark", "收到退货"))).body());
            assertEquals("REFUNDED", confirmed.getJsonObject("afterSale").getString("status"));
            assertNotNull(confirmed.getJsonObject("afterSale").getString("refundedAt"));
            assertEquals(10000L, confirmed.getJsonObject("afterSale").getLong("refundBuyerCents"));
            assertTrue(confirmed.getJsonArray("logs").size() >= 4);
            JsonObject detailAfter = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/after-sales/" + secondNo, memberA, null)).body());
            CONTRACT.validateResponse(OPS.get("mallGetMyAfterSale"), detailAfter);
            assertEquals("REFUNDED", detailAfter.getJsonObject("afterSale").getString("status"));
        }
    }

    private static JsonObject findBySku(JsonArray items, String skuId) {
        for (int i = 0; i < items.size(); i++) {
            JsonObject item = items.getJsonObject(i);
            if (skuId.equals(item.getString("skuId"))) return item;
        }
        throw new AssertionError("Order item not found for sku " + skuId);
    }

    private static String findShipmentItemOrderItemId(JsonObject shipments, String shipmentNo) {
        JsonArray list = shipments.getJsonArray("items");
        for (int i = 0; i < list.size(); i++) {
            JsonObject parcel = list.getJsonObject(i);
            if (shipmentNo.equals(parcel.getJsonObject("shipment").getString("shipmentNo"))) {
                return parcel.getJsonArray("items").getJsonObject(0).getString("orderItemId");
            }
        }
        throw new AssertionError("Shipment not found: " + shipmentNo);
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token,
                                      JsonObject body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + env.port + path)).timeout(Duration.ofSeconds(15));
        if (token != null && !token.isBlank()) builder.header("Authorization", "Bearer " + token);
        if (body != null) {
            builder.header("Content-Type", "application/json").method(method,
                    HttpRequest.BodyPublishers.ofString(body.encode()));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> sendBytes(TestEnvironment env, String method, String path, String token,
                                           String contentType, String fileName, byte[] data) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + env.port + path)).timeout(Duration.ofSeconds(15))
                .header("Content-Type", contentType).header("X-File-Name", fileName)
                .method(method, HttpRequest.BodyPublishers.ofByteArray(data));
        if (token != null && !token.isBlank()) builder.header("Authorization", "Bearer " + token);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> sendSignedCallback(TestEnvironment env, String channel, JsonObject payload)
            throws Exception {
        String rawBody = payload.encode();
        String sig = MockPaymentGateway.sign(PAYMENT_SECRET, rawBody);
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port
                        + "/api/v1/mall/payments/callback/" + channel))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header(MockPaymentGateway.SIGNATURE_HEADER, sig)
                .POST(HttpRequest.BodyPublishers.ofString(rawBody))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> assertStatus(int expected, HttpResponse<String> response) {
        assertEquals(expected, response.statusCode(), response.body());
        return response;
    }

    private static long countRows(TestEnvironment env, String sql, Object param) throws Exception {
        var rows = await(env.setup.preparedQuery(sql).execute(io.vertx.sqlclient.Tuple.of(param))).iterator();
        return rows.next().getLong("c");
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword))).body())
                .getString("accessToken");
    }

    private String registerAndLoginMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile).put("password", "Pass123456!").put("nickname", nickname)
                .put("channel", "H5")));
        return new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/auth/login", null,
                new JsonObject().put("mobile", mobile).put("password", "Pass123456!")
                        .put("channel", "H5"))).body()).getString("accessToken");
    }

    private String createCategory(TestEnvironment env, String adminToken, String code, String name) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", "0").put("categoryCode", code).put("name", name))).body())
                .getString("id");
    }
}
