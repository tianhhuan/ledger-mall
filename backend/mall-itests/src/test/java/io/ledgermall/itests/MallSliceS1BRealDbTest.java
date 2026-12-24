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
import io.ledger.core.model.TxType;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.extension.LedgerGateMallLedgerPort;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServer;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Request;
import io.vertx.sqlclient.Tuple;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 (MYSQL_POOL_SIZE=2) end-to-end integration tests for Slice S1-B:
 * 1) Path A: S3-compatible SigV4 object storage (streaming upload, presigned PUT, magic-bytes rejection,
 *    cloud 500 rollback), 3938-node region tree + Redis cache, 20-limit address book + default auto-promotion,
 *    order address snapshot & legacy compatibility, WebClient logistics tracking (shunfeng & shunfengkuaiyun
 *    phoneTail4 + Redis key + idempotent DELIVERED), category path prefix search + sorting + shop + favorites.
 * 2) Path B: Credential-less InMemoryObjectStorage + offline logistics mock, merchant media & tracking isolation,
 *    and third-party shop homepage & search.
 */
final class MallSliceS1BRealDbTest {
    private static final String PAYMENT_SECRET = "it-mall-payment-hmac-secret-32-bytes";
    private static final String CRYPTO_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    private static final byte[] VALID_PNG = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01
    };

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
    void pathAS3MediaRegionAddressBookLogisticsAndSearch(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");

        var s3Store = new ConcurrentHashMap<String, byte[]>();
        var s3Types = new ConcurrentHashMap<String, String>();
        var failS3Put = new AtomicBoolean(false);
        var logisticsCalls = new AtomicInteger(0);
        var capturedLogisticsRequests = new ConcurrentHashMap<String, JsonObject>();
        var deliverNow = new AtomicBoolean(false);

        Vertx mockVertx = Vertx.vertx();
        HttpServer mockUpstream = mockVertx.createHttpServer().requestHandler(req -> req.bodyHandler(buf -> {
            String path = req.path();
            if (path.startsWith("/s3/")) {
                String key = path.substring("/s3/".length());
                if (req.method() == HttpMethod.PUT) {
                    if (failS3Put.get()) {
                        req.response().setStatusCode(500).end("Mock S3 failure");
                        return;
                    }
                    String auth = req.getHeader("Authorization");
                    String sigParam = req.getParam("X-Amz-Signature");
                    assertTrue((auth != null && auth.startsWith("AWS4-HMAC-SHA256 "))
                                    || (sigParam != null && !sigParam.isBlank()),
                            "S3 PUT must carry AWS SigV4 signature");
                    s3Store.put(key, buf.getBytes());
                    String ct = req.getHeader("Content-Type");
                    s3Types.put(key, ct == null ? "application/octet-stream" : ct);
                    req.response().setStatusCode(200).end();
                } else if (req.method() == HttpMethod.GET) {
                    byte[] bytes = s3Store.get(key);
                    if (bytes == null) {
                        req.response().setStatusCode(404).end();
                    } else {
                        req.response().setStatusCode(200)
                                .putHeader("Content-Type", s3Types.getOrDefault(key, "image/png"))
                                .end(Buffer.buffer(bytes));
                    }
                } else if (req.method() == HttpMethod.DELETE) {
                    s3Store.remove(key);
                    req.response().setStatusCode(204).end();
                } else {
                    req.response().setStatusCode(405).end();
                }
                return;
            }
            if ("/logistics/query".equals(path)) {
                logisticsCalls.incrementAndGet();
                JsonObject body = buf.toJsonObject();
                String trackingNo = body.getString("trackingNo");
                capturedLogisticsRequests.put(trackingNo, body);
                boolean delivered = deliverNow.get();
                var tracks = new JsonArray();
                if (delivered) {
                    tracks.add(new JsonObject()
                            .put("occurredAt", "2026-12-07T01:30:00.000Z")
                            .put("context", "已签收，签收人：本人")
                            .put("location", "杭州市西湖区")
                            .put("statusCode", "DELIVERED"));
                }
                tracks.add(new JsonObject()
                        .put("occurredAt", "2026-12-07T00:10:00.000Z")
                        .put("context", "快件已到达杭州转运中心")
                        .put("location", "杭州")
                        .put("statusCode", "IN_TRANSIT"));
                req.response().putHeader("Content-Type", "application/json")
                        .end(new JsonObject()
                                .put("trackingState", delivered ? "DELIVERED" : "IN_TRANSIT")
                                .put("delivered", delivered)
                                .put("tracks", tracks)
                                .encode());
                return;
            }
            req.response().setStatusCode(404).end();
        }));
        int upstreamPort = mockUpstream.listen(0, "127.0.0.1").toCompletionStage().toCompletableFuture()
                .get(5, TimeUnit.SECONDS).actualPort();

        try (var env = new TestEnvironment(tempDir.resolve("s1b-path-a"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2c", b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET);
            settings.put("APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix);
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");
            settings.put("APP_MODULE_MALL_S3_ENDPOINT", "http://127.0.0.1:" + upstreamPort + "/s3");
            settings.put("APP_MODULE_MALL_S3_BUCKET", "mall-bucket");
            settings.put("APP_MODULE_MALL_S3_REGION", "cn-hangzhou");
            settings.put("APP_MODULE_MALL_S3_ACCESS_KEY", "test-ak");
            settings.put("APP_MODULE_MALL_S3_SECRET_KEY", "test-sk");
            settings.put("APP_MODULE_MALL_S3_PATH_STYLE", "true");
            settings.put("APP_MODULE_MALL_LOGISTICS_ENDPOINT", "http://127.0.0.1:" + upstreamPort + "/logistics/query");
            settings.put("APP_MODULE_MALL_LOGISTICS_API_KEY", "logi-key");

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String memberToken = registerAndLoginMember(env, "13900135678", "S1B买家");

            // 1. S3 stream upload + Magic Bytes rejection + Cloud 500 rollback
            HttpResponse<String> streamOk = sendBytes(
                    env, "POST", "/api/v1/mall/media/stream-upload?bizFolder=avatars",
                    memberToken, "image/png", "avatar.png", VALID_PNG);
            assertEquals(201, streamOk.statusCode(), streamOk.body());
            JsonObject uploadedAsset = new JsonObject(streamOk.body());
            assertEquals("S3_COMPATIBLE", uploadedAsset.getString("storageProvider"));
            assertEquals("image/png", uploadedAsset.getString("contentType"));
            assertTrue(s3Store.containsKey("mall-bucket/" + uploadedAsset.getString("objectKey")));

            // Disguised HTML claiming image/png -> 415
            HttpResponse<String> spoofedRes = sendBytes(
                    env, "POST", "/api/v1/mall/media/stream-upload",
                    memberToken, "image/png", "bad.png",
                    "<html>bad</html>".getBytes(StandardCharsets.UTF_8));
            assertEquals(415, spoofedRes.statusCode(), spoofedRes.body());

            // S3 500 failure must fail loudly AND rollback DB (no orphan row!)
            long beforeAssetCount = countRows(env, "SELECT COUNT(*) AS c FROM mall_media_asset");
            failS3Put.set(true);
            HttpResponse<String> failRes = sendBytes(
                    env, "POST", "/api/v1/mall/admin/media/stream-upload?bizFolder=products",
                    adminToken, "image/png", "spu.png", VALID_PNG);
            assertEquals(502, failRes.statusCode(), failRes.body());
            long afterAssetCount = countRows(env, "SELECT COUNT(*) AS c FROM mall_media_asset");
            assertEquals(beforeAssetCount, afterAssetCount, "DB transaction must rollback when S3 upload fails");
            failS3Put.set(false);

            // Presign + direct PUT to S3 + confirm
            JsonObject presign = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/admin/media/presign", adminToken, new JsonObject()
                            .put("fileName", "banner.png")
                            .put("contentType", "image/png")
                            .put("sizeBytes", VALID_PNG.length)
                            .put("bizFolder", "library"))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminPresignMedia"), presign);
            HttpRequest s3PutReq = HttpRequest.newBuilder(URI.create(presign.getString("uploadUrl")))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "image/png")
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(VALID_PNG))
                    .build();
            assertEquals(200, http.send(s3PutReq, HttpResponse.BodyHandlers.ofString()).statusCode());
            JsonObject confirmed = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/admin/media/confirm", adminToken, new JsonObject()
                            .put("objectKey", presign.getString("objectKey"))
                            .put("fileName", "banner.png"))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminConfirmMedia"), confirmed);
            verifyAdminLibrary(env, adminToken, confirmed, presign, uploadedAsset);

            // 2. Region tree (3938 nodes: 34/369/3535) + Redis cache
            JsonObject regionTree = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/regions/tree", null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallGetRegionTree"), regionTree);
            assertEquals(3938, regionTree.getInteger("totalNodes"));
            assertEquals(34, regionTree.getJsonArray("items").size());
            String regionCacheVal = await(env.redis.send(Request.cmd(Command.GET)
                    .arg(env.prefix + "regions:tree"))).toString();
            assertNotNull(regionCacheVal);

            JsonObject firstProv = regionTree.getJsonArray("items").getJsonObject(0);
            JsonObject firstCity = firstProv.getJsonArray("children").getJsonObject(0);
            JsonObject firstDist = firstCity.getJsonArray("children").getJsonObject(0);
            JsonObject secondProv = regionTree.getJsonArray("items").getJsonObject(1);
            JsonObject secondCity = secondProv.getJsonArray("children").getJsonObject(0);

            // 3. Express carriers (shunfeng & shunfengkuaiyun)
            JsonObject carriers = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/express-carriers", null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallListExpressCarriers"), carriers);
            Map<String, JsonObject> carrierByCode = carriers.getJsonArray("items").stream()
                    .map(JsonObject.class::cast)
                    .collect(Collectors.toMap(c -> c.getString("code"), c -> c));
            assertTrue(Boolean.TRUE.equals(carrierByCode.get("shunfeng").getBoolean("requiresPhoneTail4")));
            assertTrue(Boolean.TRUE.equals(carrierByCode.get("shunfengkuaiyun").getBoolean("requiresPhoneTail4")));

            // 4. Member address book: invalid hierarchy -> 400, default promotion, 20-limit -> 409
            assertStatus(400, send(env, "POST", "/api/v1/mall/addresses", memberToken, new JsonObject()
                    .put("receiverName", "张三")
                    .put("receiverMobile", "13900135678")
                    .put("provinceId", firstProv.getString("id"))
                    .put("cityId", secondCity.getString("id"))
                    .put("districtId", firstDist.getString("id"))
                    .put("detailAddress", "错误层级测试")));

            JsonObject addr1 = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/addresses", memberToken, new JsonObject()
                            .put("receiverName", "张三")
                            .put("receiverMobile", "13900135678")
                            .put("provinceId", firstProv.getString("id"))
                            .put("cityId", firstCity.getString("id"))
                            .put("districtId", firstDist.getString("id"))
                            .put("detailAddress", "长安街 1 号")
                            .put("isDefault", false))).body());
            assertTrue(addr1.getBoolean("isDefault"), "First address must automatically become default");

            JsonObject addr2 = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/addresses", memberToken, new JsonObject()
                            .put("receiverName", "李四")
                            .put("receiverMobile", "13900139999")
                            .put("provinceId", firstProv.getString("id"))
                            .put("cityId", firstCity.getString("id"))
                            .put("districtId", firstDist.getString("id"))
                            .put("detailAddress", "长安街 2 号")
                            .put("isDefault", true))).body());
            assertTrue(addr2.getBoolean("isDefault"));

            // Delete default addr2 -> addr1 must be auto-promoted to default in same transaction
            JsonObject afterDel = new JsonObject(assertStatus(200, send(
                    env, "DELETE", "/api/v1/mall/addresses/" + addr2.getString("id"), memberToken, null)).body());
            assertEquals(1, afterDel.getJsonArray("items").size());
            assertEquals(addr1.getString("id"), afterDel.getJsonArray("items").getJsonObject(0).getString("id"));
            assertTrue(afterDel.getJsonArray("items").getJsonObject(0).getBoolean("isDefault"));

            // Fill remaining 19 slots (total 20) then 21st must fail with 409
            for (int i = 2; i <= 20; i++) {
                assertStatus(201, send(env, "POST", "/api/v1/mall/addresses", memberToken, new JsonObject()
                        .put("receiverName", "地址" + i)
                        .put("receiverMobile", "13900135678")
                        .put("provinceId", firstProv.getString("id"))
                        .put("cityId", firstCity.getString("id"))
                        .put("districtId", firstDist.getString("id"))
                        .put("detailAddress", "街道 " + i + " 号")
                        .put("isDefault", false)));
            }
            assertStatus(409, send(env, "POST", "/api/v1/mall/addresses", memberToken, new JsonObject()
                    .put("receiverName", "第21条")
                    .put("receiverMobile", "13900135678")
                    .put("provinceId", firstProv.getString("id"))
                    .put("cityId", firstCity.getString("id"))
                    .put("districtId", firstDist.getString("id"))
                    .put("detailAddress", "超限地址")));

            // 5. Category hierarchy (L1 -> L2 -> L3) + SPUs + prefix search + sorting + shop + favorites
            String l1CatId = createCategory(env, adminToken, 0L, "L1_ELEC", "数码电器");
            String l2CatId = createCategory(env, adminToken, Long.parseLong(l1CatId), "L2_PHONE", "智能手机");
            String l3CatId = createCategory(env, adminToken, Long.parseLong(l2CatId), "L3_PRO", "旗舰手机");

            String skuCheapId = createPublishedSku(env, adminToken, l3CatId, "SPU_CHEAP", "SKU_CHEAP", 1200L, 30L, "旗舰入门版");
            String skuExpensiveId = createPublishedSku(env, adminToken, l2CatId, "SPU_EXP", "SKU_EXP", 5800L, 30L, "旗舰高配版");

            // Search by L1 categoryId -> must match both L2 and L3 SPUs via mall_category.path prefix
            JsonObject l1Search = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/spus?categoryId=" + l1CatId + "&sort=PRICE_ASC", null, null)).body());
            assertEquals(2L, l1Search.getLong("total"));
            assertEquals("SPU_CHEAP", l1Search.getJsonArray("items").getJsonObject(0).getString("spuCode"));
            assertEquals("SPU_EXP", l1Search.getJsonArray("items").getJsonObject(1).getString("spuCode"));

            JsonObject descSearch = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/spus?categoryId=" + l1CatId + "&keyword=旗舰&sort=PRICE_DESC",
                    null, null)).body());
            assertEquals(2L, descSearch.getLong("total"));
            assertEquals("SPU_EXP", descSearch.getJsonArray("items").getJsonObject(0).getString("spuCode"));

            // Shop homepage & shop SPUs for Path A self-operated merchant (id=1)
            JsonObject shopRes = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/shops/1", null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallGetStoreShop"), shopRes);
            assertEquals(2, shopRes.getInteger("onSaleSpuCount"));
            JsonObject shopSpus = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/shops/1/spus?sort=PRICE_ASC", null, null)).body());
            assertEquals(2L, shopSpus.getLong("total"));

            // Favorites idempotency
            String cheapSpuId = l1Search.getJsonArray("items").getJsonObject(0).getString("id");
            JsonObject favAdd = new JsonObject(assertStatus(200, send(
                    env, "PUT", "/api/v1/mall/favorites/" + cheapSpuId, memberToken, null)).body());
            assertTrue(favAdd.getBoolean("favorited"));
            JsonObject favList = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/favorites", memberToken, null)).body());
            assertEquals(1L, favList.getLong("total"));
            assertStatus(200, send(env, "DELETE", "/api/v1/mall/favorites/" + cheapSpuId, memberToken, null));
            JsonObject favStatusAfter = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/favorites/" + cheapSpuId, memberToken, null)).body());
            assertFalse(favStatusAfter.getBoolean("favorited"));

            // 6. Fund buyer balance BEFORE LEDGER_BALANCE hold, then place order using addressId -> verify snapshot + balance pay + split shipments
            long memberId = getMyMemberId(env, memberToken);
            fundMemberBalance(env, adminToken, memberId, 20_000L);
            JsonObject placed = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/orders", memberToken, new JsonObject()
                            .put("idempotencyKey", "s1b-addr-ord-1")
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("addressId", addr1.getString("id"))
                            .put("items", new JsonArray()
                                    .add(new JsonObject().put("skuId", skuCheapId).put("quantity", 1))
                                    .add(new JsonObject().put("skuId", skuExpensiveId).put("quantity", 1))))).body());
            JsonObject payOrder = placed.getJsonObject("payOrder");
            JsonObject order = placed.getJsonArray("orders").getJsonObject(0).getJsonObject("order");
            assertEquals(addr1.getString("id"), order.getString("receiverAddressId"));
            assertEquals(firstProv.getString("name"), order.getString("receiverProvince"));
            assertEquals("13900135678", order.getString("receiverMobile"));

            // Confirm balance payment
            String orderNo = order.getString("orderNo");
            String payOrderNo = payOrder.getString("payOrderNo");
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + payOrderNo + "/pay-balance",
                    memberToken, null));

            JsonObject orderDetail = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/orders/" + orderNo, memberToken, null)).body());
            JsonArray orderItems = orderDetail.getJsonArray("items");
            String item1Id = orderItems.getJsonObject(0).getString("id");
            String item2Id = orderItems.getJsonObject(1).getString("id");

            // Ship item1 with shunfeng, item2 with shunfengkuaiyun
            JsonObject shp1 = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/admin/orders/" + orderNo + "/shipments", adminToken, new JsonObject()
                            .put("carrierCode", "shunfeng")
                            .put("carrierName", "顺丰速运")
                            .put("trackingNo", "SF_TRACK_001")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", item1Id).put("quantity", 1))))).body())
                    .getJsonObject("shipment");
            JsonObject shp2 = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/admin/orders/" + orderNo + "/shipments", adminToken, new JsonObject()
                            .put("carrierCode", "shunfengkuaiyun")
                            .put("carrierName", "顺丰快运")
                            .put("trackingNo", "SFK_TRACK_002")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", item2Id).put("quantity", 1))))).body())
                    .getJsonObject("shipment");

            // Query tracks (IN_TRANSIT) -> verify phoneTail4=5678 and Redis keys
            JsonObject trk1 = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/orders/" + orderNo + "/shipments/" + shp1.getString("shipmentNo") + "/tracks",
                    memberToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallGetMyShipmentTracks"), trk1);
            assertEquals("5678", trk1.getString("phoneTail4"));
            assertFalse(trk1.getBoolean("cacheHit"));
            assertEquals(env.prefix + "logistics:shunfeng:SF_TRACK_001:5678", trk1.getString("cacheKey"));
            assertEquals("5678", capturedLogisticsRequests.get("SF_TRACK_001").getString("phoneTail4"));
            assertNotNull(await(env.redis.send(Request.cmd(Command.GET).arg(trk1.getString("cacheKey")))));

            // Second call must hit Redis cache without calling upstream
            int callsBeforeCache = logisticsCalls.get();
            JsonObject trk1Cached = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/orders/" + orderNo + "/shipments/" + shp1.getString("shipmentNo") + "/tracks",
                    memberToken, null)).body());
            assertTrue(trk1Cached.getBoolean("cacheHit"));
            assertEquals(callsBeforeCache, logisticsCalls.get());

            // Now upstream delivers -> refresh=true for both shunfeng and shunfengkuaiyun -> idempotent DELIVERED
            deliverNow.set(true);
            JsonObject trk1Delivered = new JsonObject(assertStatus(200, send(
                    env, "GET",
                    "/api/v1/mall/orders/" + orderNo + "/shipments/" + shp1.getString("shipmentNo") + "/tracks?refresh=true",
                    memberToken, null)).body());
            assertTrue(trk1Delivered.getBoolean("delivered"));
            assertEquals("DELIVERED", trk1Delivered.getString("shipmentStatus"));
            assertNotNull(trk1Delivered.getString("deliveredAt"));

            JsonObject trk2Delivered = new JsonObject(assertStatus(200, send(
                    env, "GET",
                    "/api/v1/mall/admin/orders/" + orderNo + "/shipments/" + shp2.getString("shipmentNo") + "/tracks",
                    adminToken, null)).body());
            assertEquals("5678", trk2Delivered.getString("phoneTail4"));
            assertEquals("DELIVERED", trk2Delivered.getString("shipmentStatus"));
            assertEquals(env.prefix + "logistics:shunfengkuaiyun:SFK_TRACK_002:5678",
                    trk2Delivered.getString("cacheKey"));
            assertEquals("5678", capturedLogisticsRequests.get("SFK_TRACK_002").getString("phoneTail4"));

            // Repeat query stays DELIVERED idempotently
            JsonObject trk2Repeat = new JsonObject(assertStatus(200, send(
                    env, "GET",
                    "/api/v1/mall/orders/" + orderNo + "/shipments/" + shp2.getString("shipmentNo") + "/tracks",
                    memberToken, null)).body());
            assertEquals("DELIVERED", trk2Repeat.getString("shipmentStatus"));
        } finally {
            mockUpstream.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            mockVertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void pathBOfflineStorageShopSearchAndMerchantLogisticsIsolation(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");

        try (var env = new TestEnvironment(tempDir.resolve("s1b-path-b"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2b2c", b2b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            // Start Path B WITHOUT S3 or logistics endpoint -> verifies offline dev/test defaults!
            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET);
            settings.put("APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix);
            settings.put("APP_MODULE_MALL_MERCHANT_JWT_SECRET", "merchant-jwt-secret-" + env.suffix + "-" + env.suffix);
            settings.put("APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", CRYPTO_KEY);
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String catId = createCategory(env, adminToken, 0L, "B2B2C_CAT", "联营分类");

            // Onboard merchant A & merchant B
            String merchantAToken = onboardAndLoginMerchant(env, adminToken, "M_S1B_A", "S1B优选店A", "s1b_owner_a");
            String merchantBToken = onboardAndLoginMerchant(env, adminToken, "M_S1B_B", "S1B优选店B", "s1b_owner_b");
            JsonObject meA = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/merchant/me", merchantAToken, null)).body());
            String merchantAId = meA.getJsonObject("merchant").getString("merchantId");

            // Merchant offline InMemoryObjectStorage streaming upload + public GET + presign/confirm
            HttpResponse<String> mUploadRes = sendBytes(
                    env, "POST", "/api/v1/mall/merchant/media/stream-upload?bizFolder=shop",
                    merchantAToken, "image/png", "shop-logo.png", VALID_PNG);
            assertEquals(201, mUploadRes.statusCode(), mUploadRes.body());
            JsonObject mAsset = new JsonObject(mUploadRes.body());
            assertEquals("IN_MEMORY", mAsset.getString("storageProvider"));
            HttpResponse<byte[]> readBack = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port + mAsset.getString("url")))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, readBack.statusCode());
            assertArrayEquals(VALID_PNG, readBack.body());

            // Merchant presign + offline PUT + confirm
            JsonObject mPresign = new JsonObject(assertStatus(200, send(
                    env, "POST", "/api/v1/mall/merchant/media/presign", merchantAToken, new JsonObject()
                            .put("fileName", "spu-cover.png")
                            .put("contentType", "image/png")
                            .put("sizeBytes", VALID_PNG.length)
                            .put("bizFolder", "spu"))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantPresignMedia"), mPresign);
            HttpResponse<String> putOffline = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port + mPresign.getString("uploadUrl")))
                            .header("Content-Type", "image/png")
                            .PUT(HttpRequest.BodyPublishers.ofByteArray(VALID_PNG)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, putOffline.statusCode());
            JsonObject mConfirm = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/merchant/media/confirm", merchantAToken, new JsonObject()
                            .put("objectKey", mPresign.getString("objectKey"))
                            .put("fileName", "spu-cover.png"))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantConfirmMedia"), mConfirm);

            // Private uploads and the existing spu flow do not opt in to a public library.
            String library = "/api/v1/mall/merchant/media/library";
            assertEquals(0, new JsonObject(assertStatus(200, send(env, "GET", library, merchantAToken, null))
                    .body()).getJsonArray("items").size());
            JsonObject ticket = new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/media/presign",
                    merchantAToken, new JsonObject().put("fileName", "summer.png").put("contentType", "image/png")
                            .put("sizeBytes", VALID_PNG.length).put("bizFolder", "library"))).body());
            assertEquals(200, http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port + ticket.getString("uploadUrl")))
                    .header("Content-Type", "image/png").PUT(HttpRequest.BodyPublishers.ofByteArray(VALID_PNG)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            JsonObject confirm = new JsonObject().put("fileName", "summer.png").put("objectKey", ticket.getString("objectKey"));
            String confirmPath = "/api/v1/mall/merchant/media/confirm";
            assertStatus(403, send(env, "POST", confirmPath, merchantBToken, confirm));
            JsonObject own = new JsonObject(assertStatus(201, send(env, "POST", confirmPath, merchantAToken, confirm)).body());
            assertStatus(403, send(env, "POST", confirmPath, merchantAToken, confirm.copy().put("objectKey",
                    "library/merchant-" + merchantAId + "/../" + mAsset.getString("objectKey"))));
            String item = library + "/" + own.getString("id");
            assertStatus(404, send(env, "PUT", item, merchantBToken, new JsonObject().put("category", "other")));
            assertStatus(404, send(env, "DELETE", item, merchantBToken, null));
            assertStatus(404, send(env, "DELETE", item.replace("merchant", "admin"), adminToken, null));
            assertEquals(0, new JsonObject(assertStatus(200, send(env, "GET", library, merchantBToken, null))
                    .body()).getJsonArray("items").size());
            JsonObject page = new JsonObject(assertStatus(200, send(env, "GET", library, merchantAToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantListMediaLibrary"), page);
            assertEquals(own.getString("id"), page.getJsonArray("items").getJsonObject(0).getString("id"));
            JsonObject fake = new JsonObject().put("spuCode", "G1").put("categoryId", catId).put("title", "G1")
                    .put("itemType", "PHYSICAL").put("mainImageUrl", own.getString("url"))
                    .put("skus", new JsonArray().add(new JsonObject().put("skuCode", "G1_SKU").put("skuName", "G1")
                            .put("spec", new JsonObject().put("color", "red")).put("salePriceCents", 100L).put("initialStock", 1L)));
            assertStatus(404, send(env, "POST", "/api/v1/mall/merchant/spus", merchantBToken, fake));
            assertStatus(404, send(env, "POST", "/api/v1/mall/admin/spus", adminToken, fake));
            assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/spus", merchantAToken, fake));
            assertStatus(409, send(env, "DELETE", item, merchantAToken, null));

            // Merchant creates & publishes SPU -> shop homepage & shop SPUs work!
            JsonObject mSpu = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/merchant/spus", merchantAToken, new JsonObject()
                            .put("spuCode", "MSPU_1")
                            .put("categoryId", catId)
                            .put("title", "商户精选商品")
                            .put("mainImageUrl", mConfirm.getString("url"))
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(new JsonObject()
                                    .put("skuCode", "MSKU_1")
                                    .put("skuName", "标准款")
                                    .put("spec", new JsonObject().put("颜色", "曜石黑"))
                                    .put("salePriceCents", 3000L)
                                    .put("initialStock", 10L))))).body());
            String mSpuId = mSpu.getJsonObject("spu").getString("id");
            String mSkuId = mSpu.getJsonArray("skus").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + mSpuId + "/publish",
                    merchantAToken, null));
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + mSpuId + "/audit",
                    adminToken, new JsonObject().put("decision", "APPROVED").put("autoOnSale", true)));

            JsonObject shopPage = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/shops/" + merchantAId, null, null)).body());
            assertEquals("S1B优选店A", shopPage.getString("merchantName"));
            assertEquals(1, shopPage.getInteger("onSaleSpuCount"));
            JsonObject shopSpus = new JsonObject(assertStatus(200, send(
                    env, "GET", "/api/v1/mall/shops/" + merchantAId + "/spus", null, null)).body());
            assertEquals(1L, shopSpus.getLong("total"));

            // Buyer places legacy-style order without addressId (verifies backward compatibility!) -> pays -> merchant ships -> offline DELIVERED
            String memberToken = registerAndLoginMember(env, "13800134321", "B2B2C买家");
            long memberId = getMyMemberId(env, memberToken);
            fundMemberBalance(env, adminToken, memberId, 10_000L);
            JsonObject placed = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/orders", memberToken, new JsonObject()
                            .put("idempotencyKey", "s1b-b2b2c-legacy-ord")
                            .put("payChannel", "LEDGER_BALANCE")
                            .put("receiverName", "王五")
                            .put("receiverMobile", "13800134321")
                            .put("receiverAddress", "上海市浦东新区张江路 100 号")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("skuId", mSkuId).put("quantity", 1))))).body());
            String payOrderNo = placed.getJsonObject("payOrder").getString("payOrderNo");
            JsonObject order = placed.getJsonArray("orders").getJsonObject(0).getJsonObject("order");
            String orderNo = order.getString("orderNo");
            String orderItemId = placed.getJsonArray("orders").getJsonObject(0)
                    .getJsonArray("items").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/pay-orders/" + payOrderNo + "/pay-balance",
                    memberToken, null));

            JsonObject shp = new JsonObject(assertStatus(201, send(
                    env, "POST", "/api/v1/mall/merchant/orders/" + orderNo + "/shipments", merchantAToken,
                    new JsonObject()
                            .put("carrierCode", "shunfengkuaiyun")
                            .put("carrierName", "顺丰快运")
                            .put("trackingNo", "SFK999_DELIVERED")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", orderItemId).put("quantity", 1))))).body())
                    .getJsonObject("shipment");

            JsonObject merchantTracks = new JsonObject(assertStatus(200, send(
                    env, "GET",
                    "/api/v1/mall/merchant/orders/" + orderNo + "/shipments/" + shp.getString("shipmentNo") + "/tracks",
                    merchantAToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantGetShipmentTracks"), merchantTracks);
            assertEquals("4321", merchantTracks.getString("phoneTail4"));
            assertTrue(merchantTracks.getBoolean("delivered"));
            assertEquals("DELIVERED", merchantTracks.getString("shipmentStatus"));

            // Merchant B must be forbidden from querying Merchant A's shipment tracks
            assertStatus(403, send(
                    env, "GET",
                    "/api/v1/mall/merchant/orders/" + orderNo + "/shipments/" + shp.getString("shipmentNo") + "/tracks",
                    merchantBToken, null));
        }
    }

    // ---- Helpers ----

    private void verifyArticles(TestEnvironment env, String token, String url, String item, String privateUrl) throws Exception {
        String categories = "/api/v1/mall/admin/article-categories";
        String admin = "/api/v1/mall/admin/articles";
        String published = "/api/v1/mall/articles";
        String category = new JsonObject(assertStatus(200, send(env, "POST", categories, token,
                new JsonObject().put("name", "G2"))).body()).getString("id");
        JsonObject image = new JsonObject().put("tag", "img").put("text", "cover").put("url", privateUrl);
        JsonObject draft = new JsonObject().put("title", "G2 notice").put("categoryId", category).put("kind", "NOTICE")
                .put("spuId", "999999").put("blocks", new JsonArray().add(image)
                        .add(new JsonObject().put("tag", "a").put("text", "<script>bad</script>").put("url", "javascript:alert(1)"))
                        .add(new JsonObject().put("tag", "a").put("text", "safe").put("url", "https://example.org/help")));
        assertStatus(400, send(env, "POST", admin, token, draft));
        image.put("url", "https://example.org/foreign.png");
        assertStatus(400, send(env, "POST", admin, token, draft));
        image.put("url", url).put("tag", "script");
        assertStatus(400, send(env, "POST", admin, token, draft));
        image.put("tag", "img");
        JsonObject saved = new JsonObject(assertStatus(200, send(env, "POST", admin, token, draft)).body());
        CONTRACT_A.validateResponse(OPS_A.get("mallAdminSaveArticle"), saved);
        String id = saved.getString("id");
        String detail = published + "/" + id;
        String state = admin + "/" + id + "/status";
        assertStatus(409, send(env, "DELETE", categories + "/" + category, token, null));
        assertStatus(409, send(env, "DELETE", item, token, null));
        assertStatus(404, send(env, "GET", detail, null, null));
        assertEquals(0, new JsonObject(assertStatus(200, send(env, "GET", published, null, null)).body()).getJsonArray("items").size());
        JsonObject publish = new JsonObject().put("status", "PUBLISHED").put("version", 1);
        assertStatus(200, send(env, "PUT", state, token, publish));
        assertStatus(409, send(env, "PUT", state, token, publish));
        HttpResponse<String> response = assertStatus(200, send(env, "GET", detail, null, null));
        assertTrue(response.headers().firstValue("Cache-Control").orElseThrow().contains("no-store"));
        JsonObject visible = new JsonObject(response.body());
        CONTRACT_A.validateResponse(OPS_A.get("mallGetArticle"), visible);
        assertFalse(visible.containsKey("spuId"));
        assertTrue(visible.getBoolean("productUnavailable"));
        assertFalse(response.body().contains("javascript:"));
        assertFalse(response.body().contains("<script>"));
        assertEquals("https://example.org/help", visible.getJsonArray("blocks").getJsonObject(2).getString("url"));
        String filter = published + "?kind=NOTICE&categoryId=" + category;
        JsonObject page = new JsonObject(assertStatus(200, send(env, "GET", filter, null, null)).body());
        CONTRACT_A.validateResponse(OPS_A.get("mallListArticles"), page);
        assertEquals(1, page.getJsonArray("items").size());
        assertEquals(0, new JsonObject(assertStatus(200, send(env, "GET", filter + "&page=2", null, null)).body()).getJsonArray("items").size());
        assertEquals(0, new JsonObject(assertStatus(200, send(env, "GET", published + "?kind=HELP", null, null)).body()).getJsonArray("items").size());
        draft.put("id", id).put("version", 2);
        assertStatus(409, send(env, "POST", admin, token, draft));
        assertStatus(200, send(env, "PUT", state, token, new JsonObject().put("status", "OFFLINE").put("version", 2)));
        assertStatus(404, send(env, "GET", detail, null, null));
        assertEquals(0, new JsonObject(assertStatus(200, send(env, "GET", filter, null, null)).body()).getJsonArray("items").size());
        draft.getJsonArray("blocks").remove(0);
        assertStatus(200, send(env, "POST", admin, token, draft.put("version", 3)));
    }

    private void verifyAdminLibrary(TestEnvironment env, String token, JsonObject asset, JsonObject ticket,
                                    JsonObject member) throws Exception {
        String library = "/api/v1/mall/admin/media/library";
        String item = library + "/" + asset.getString("id");
        String slots = "/api/v1/mall/admin/ops/slots";
        JsonObject category = new JsonObject().put("category", "campaign");
        assertStatus(404, send(env, "PUT", library + "/" + member.getString("id"), token, category));
        assertStatus(200, send(env, "PUT", item, token, category));
        JsonObject page = new JsonObject(assertStatus(200, send(env, "GET", library + "?keyword=bann&category=campaign", token, null)).body());
        CONTRACT_A.validateResponse(OPS_A.get("mallAdminListMediaLibrary"), page);
        assertEquals(1, page.getJsonArray("items").size());
        String url = page.getJsonArray("items").getJsonObject(0).getString("url");
        assertEquals(asset.getString("url"), url);
        assertFalse(url.contains("?"));
        JsonObject banner = new JsonObject().put("title", "G1").put("slotType", "BANNER");
        assertStatus(400, send(env, "POST", slots, token, banner.put("imageUrl", ticket.getString("uploadUrl"))));
        assertStatus(404, send(env, "POST", slots, token, banner.put("imageUrl", member.getString("url"))));
        assertStatus(404, send(env, "POST", slots, token, banner.put("imageUrl", url + "fake")));
        JsonObject created = new JsonObject(assertStatus(201, send(env, "POST", slots, token, banner.put("imageUrl", url))).body());
        assertEquals(url, created.getString("imageUrl"));
        JsonObject used = new JsonObject(assertStatus(200, send(env, "GET", library, token, null)).body());
        assertEquals(1, used.getJsonArray("items").size());
        assertEquals(1, used.getJsonArray("items").getJsonObject(0).getInteger("references"));
        assertStatus(409, send(env, "DELETE", item, token, null));
        assertStatus(200, send(env, "DELETE", slots + "/" + created.getString("id"), token, null));
        verifyArticles(env, token, url, item, member.getString("url"));
        assertStatus(200, send(env, "DELETE", item, token, null));
        assertStatus(404, send(env, "POST", slots, token, banner));
        assertStatus(404, send(env, "POST", "/api/v1/mall/admin/media/confirm", token,
                new JsonObject().put("objectKey", asset.getString("objectKey")).put("fileName", "banner.png")));
        assertEquals(0, new JsonObject(assertStatus(200, send(env, "GET", library, token, null)).body()).getJsonArray("items").size());
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token, JsonObject body)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port + path))
                .timeout(Duration.ofSeconds(15));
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

    private HttpResponse<String> sendBytes(TestEnvironment env, String method, String path, String token,
                                           String contentType, String fileName, byte[] data) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.port + path))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", contentType)
                .header("X-File-Name", fileName);
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
        builder.method(method, HttpRequest.BodyPublishers.ofByteArray(data));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> assertStatus(int expected, HttpResponse<String> response) {
        assertEquals(expected, response.statusCode(), "Unexpected status " + response.statusCode() + ": " + response.body());
        return response;
    }

    private static long countRows(TestEnvironment env, String sql) throws Exception {
        return await(env.setup.query(sql).execute()).iterator().next().getLong("c");
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        JsonObject res = new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/auth/login", null, new JsonObject()
                        .put("username", "admin")
                        .put("password", env.seedPassword))).body());
        return res.getString("accessToken");
    }

    private String registerAndLoginMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile)
                .put("password", "Pass123456!")
                .put("nickname", nickname)
                .put("channel", "H5")));
        JsonObject res = new JsonObject(assertStatus(200, send(
                env, "POST", "/api/v1/mall/auth/login", null, new JsonObject()
                        .put("mobile", mobile)
                        .put("password", "Pass123456!")
                        .put("channel", "H5"))).body());
        return res.getString("accessToken");
    }

    private String onboardAndLoginMerchant(TestEnvironment env, String adminToken, String code,
                                           String name, String username) throws Exception {
        JsonObject app = new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/mall/b2b2c/onboarding/applications", null, new JsonObject()
                        .put("idempotencyKey", "app-" + UUID.randomUUID())
                        .put("merchantCode", code)
                        .put("merchantName", name)
                        .put("businessLicenseNo", "LIC-" + code)
                        .put("contactName", "联系人")
                        .put("contactMobile", "13800138000")
                        .put("settlementBankName", "招商银行")
                        .put("settlementBankAccountHolder", name)
                        .put("settlementBankAccountNo", "6214830011223344")
                        .put("ownerUsername", username)
                        .put("ownerPassword", "Merchant123!"))).body());
        String appNo = app.getJsonObject("application").getString("applicationNo");
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/merchants/applications/" + appNo + "/review",
                adminToken, new JsonObject().put("decision", "APPROVE").put("reviewRemark", "ok")));
        JsonObject login = new JsonObject(assertStatus(200, send(
                env, "POST", "/api/v1/mall/merchant/auth/login", null, new JsonObject()
                        .put("username", username)
                        .put("password", "Merchant123!"))).body());
        return login.getString("accessToken");
    }

    private String createCategory(TestEnvironment env, String adminToken, long parentId, String code, String name)
            throws Exception {
        JsonObject res = new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/mall/admin/categories", adminToken, new JsonObject()
                        .put("parentId", Long.toUnsignedString(parentId))
                        .put("categoryCode", code)
                        .put("name", name)
                        .put("sortOrder", 1))).body());
        return res.getString("id");
    }

    private String createPublishedSku(TestEnvironment env, String adminToken, String catId, String spuCode,
                                      String skuCode, long priceCents, long stock, String title) throws Exception {
        JsonObject spu = new JsonObject(assertStatus(201, send(
                env, "POST", "/api/v1/mall/admin/spus", adminToken, new JsonObject()
                        .put("spuCode", spuCode)
                        .put("categoryId", catId)
                        .put("title", title)
                        .put("itemType", "PHYSICAL")
                        .put("skus", new JsonArray().add(new JsonObject()
                                .put("skuCode", skuCode)
                                .put("skuName", "标准")
                                .put("spec", new JsonObject().put("版本", "标准"))
                                .put("salePriceCents", priceCents)
                                .put("initialStock", stock))))).body());
        String spuId = spu.getJsonObject("spu").getString("id");
        String skuId = spu.getJsonArray("skus").getJsonObject(0).getString("id");
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish", adminToken, null));
        return skuId;
    }

    private long getMyMemberId(TestEnvironment env, String memberToken) throws Exception {
        return Long.parseLong(new JsonObject(assertStatus(200, send(
                env, "GET", "/api/v1/mall/members/me", memberToken, null)).body()).getString("id"));
    }

    private void fundMemberBalance(TestEnvironment env, String adminToken, long memberId, long amountCents)
            throws Exception {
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
                ledgerCode, "fund-s1b-" + memberIdStr + "-" + UUID.randomUUID(), TxType.GRANT,
                List.of(
                        new EntryCommand(fundingAcct.id(), "CNY", Direction.DEBIT, amountCents),
                        new EntryCommand(buyerAcct.id(), "CNY", Direction.CREDIT, amountCents)),
                "TOPUP", memberIdStr, "Seed", null, "test")));
    }
}
