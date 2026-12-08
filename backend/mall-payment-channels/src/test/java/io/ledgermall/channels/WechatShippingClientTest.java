package io.ledgermall.channels;

import static org.junit.jupiter.api.Assertions.*;

import io.ledgermall.channels.WechatShippingClient.UploadShippingCommand;
import io.ledgermall.channels.WechatShippingClient.UploadShippingResult;
import io.ledgermall.channels.WechatShippingClient.WechatMiniAppShippingConfig;
import io.ledgermall.core.spi.MallCachePort;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.json.JsonObject;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

final class WechatShippingClientTest {
    private static Vertx vertx;

    @BeforeAll
    static void init() {
        vertx = Vertx.vertx();
    }

    @AfterAll
    static void shutdown() throws Exception {
        if (vertx != null) {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void mapsExpressCompanyCodesAndMasksPhoneAndTruncatesItemDesc() {
        assertEquals("SF", WechatShippingClient.mapExpressCompany("shunfeng"));
        assertEquals("YTO", WechatShippingClient.mapExpressCompany("yuantong"));
        assertEquals("ZTO", WechatShippingClient.mapExpressCompany("zhongtong"));
        assertEquals("STO", WechatShippingClient.mapExpressCompany("shentong"));
        assertEquals("YD", WechatShippingClient.mapExpressCompany("yunda"));
        assertEquals("JD", WechatShippingClient.mapExpressCompany("jd"));
        assertEquals("JT", WechatShippingClient.mapExpressCompany("jtexpress"));
        assertEquals("EMS", WechatShippingClient.mapExpressCompany("ems"));
        assertEquals("YZPY", WechatShippingClient.mapExpressCompany("youzhengguonei"));
        assertEquals("DBL", WechatShippingClient.mapExpressCompany("debangwuliu"));
        assertEquals("HTKY", WechatShippingClient.mapExpressCompany("huitongkuaidi"));
        assertEquals("OTHERS", WechatShippingClient.mapExpressCompany("unknown_carrier_xyz"));
        assertEquals("OTHERS", WechatShippingClient.mapExpressCompany(null));

        assertEquals("138****5678", WechatShippingClient.maskReceiverMobile("13812345678"));
        assertEquals("13***78", WechatShippingClient.maskReceiverMobile("1345678"));
        assertEquals("****", WechatShippingClient.maskReceiverMobile("1234"));
        assertEquals("", WechatShippingClient.maskReceiverMobile(" "));

        String longTitle = "超长商品标题".repeat(30);
        String desc = WechatShippingClient.buildItemDesc(List.of(longTitle));
        assertTrue(desc.length() <= 120);
        assertTrue(desc.endsWith("..."));
    }

    @Test
    void cachesAccessTokenWithPrefixAndRefreshesOnExpiredToken() throws Exception {
        var tokenHits = new AtomicInteger(0);
        var uploadHits = new AtomicInteger(0);
        var failFirstWithExpiredToken = new AtomicInteger(1);
        var lastUploadPayload = new AtomicReference<JsonObject>();

        HttpServer server = vertx.createHttpServer()
                .requestHandler(req -> {
                    if ("/cgi-bin/token".equals(req.path())) {
                        int n = tokenHits.incrementAndGet();
                        req.response()
                                .putHeader("Content-Type", "application/json")
                                .end(new JsonObject()
                                        .put("access_token", "wx_token_" + n)
                                        .put("expires_in", 7200)
                                        .encode());
                        return;
                    }
                    if ("/wxa/sec/order/upload_shipping_info".equals(req.path())) {
                        req.bodyHandler(buf -> {
                            uploadHits.incrementAndGet();
                            lastUploadPayload.set(buf.toJsonObject());
                            String tokenParam = req.getParam("access_token");
                            if (failFirstWithExpiredToken.getAndSet(0) > 0 && "wx_token_1".equals(tokenParam)) {
                                req.response()
                                        .putHeader("Content-Type", "application/json")
                                        .end(new JsonObject()
                                                .put("errcode", 40001)
                                                .put("errmsg", "invalid credential")
                                                .encode());
                                return;
                            }
                            req.response()
                                    .putHeader("Content-Type", "application/json")
                                    .end(new JsonObject()
                                            .put("errcode", 0)
                                            .put("errmsg", "ok")
                                            .encode());
                        });
                        return;
                    }
                    req.response().setStatusCode(404).end();
                })
                .listen(0, "127.0.0.1")
                .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);

        try {
            var cacheMap = new ConcurrentHashMap<String, String>();
            MallCachePort cachePort = new MallCachePort() {
                @Override
                public String prefix() {
                    return "test_wx_ship:";
                }

                @Override
                public Future<String> get(String key) {
                    return Future.succeededFuture(cacheMap.get(key));
                }

                @Override
                public Future<Void> set(String key, String value, long ttlSeconds) {
                    cacheMap.put(key, value);
                    return Future.succeededFuture();
                }

                @Override
                public Future<Void> delete(String key) {
                    cacheMap.remove(key);
                    return Future.succeededFuture();
                }
            };

            var config = new WechatMiniAppShippingConfig(
                    "wx_mini_app_001", "wx_secret_001", "1900000109",
                    "http://127.0.0.1:" + server.actualPort());
            var client = new WechatShippingClient(vertx, config, cachePort);

            var cmd = new UploadShippingCommand(
                    "4200001234567890",
                    "PAY20261208001",
                    "oUpF8uMuAJO_M2pxb1Q9zNjWeS6o",
                    "shunfeng",
                    "SF1234567890",
                    "13812345678",
                    "测试商品(默认规格) x1",
                    true);

            // First call: gets token_1, gets 40001, deletes cache, gets token_2, succeeds!
            UploadShippingResult res1 = client.uploadShippingInfo(cmd)
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(res1.success());
            assertEquals(0, res1.errcode());
            assertEquals(2, tokenHits.get());
            assertEquals(2, uploadHits.get());
            assertEquals("wx_token_2", cacheMap.get("test_wx_ship:wechat:miniapp:access_token:wx_mini_app_001"));

            JsonObject sent = lastUploadPayload.get();
            assertNotNull(sent);
            assertEquals(2, sent.getJsonObject("order_key").getInteger("order_number_type"));
            assertEquals("4200001234567890", sent.getJsonObject("order_key").getString("transaction_id"));
            assertEquals(1, sent.getInteger("logistics_type"));
            assertEquals(1, sent.getInteger("delivery_mode"));
            assertEquals("oUpF8uMuAJO_M2pxb1Q9zNjWeS6o", sent.getJsonObject("payer").getString("openid"));
            var shipItem = sent.getJsonArray("shipping_list").getJsonObject(0);
            assertEquals("SF", shipItem.getString("express_company"));
            assertEquals("SF1234567890", shipItem.getString("tracking_no"));
            assertEquals("138****5678", shipItem.getJsonObject("contact").getString("receiver_contact"));

            // Second call: uses cached wx_token_2, so tokenHits stays 2!
            UploadShippingResult res2 = client.uploadShippingInfo(cmd)
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(res2.success());
            assertEquals(2, tokenHits.get());
            assertEquals(3, uploadHits.get());
        } finally {
            server.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }
}
