package io.ledgermall.itests;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

import io.adminplatform.api.OutboxEvent;
import io.adminplatform.api.OutboxPublishRequest;
import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.infra.BizIdGenerator;
import io.adminplatform.persistence.OutboxRepository;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2c.B2cMerchantScopePolicy;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.channels.WechatShippingClient;
import io.ledgermall.channels.WechatShippingClient.WechatMiniAppShippingConfig;
import io.ledgermall.core.command.CreateShipmentCommand;
import io.ledgermall.core.command.CreateShipmentItemInput;
import io.ledgermall.core.internal.DefaultShipmentService;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.ShipmentDetail;
import io.ledgermall.core.service.ShipmentService;
import io.ledgermall.core.spi.MallCachePort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.extension.MallExtension;
import io.ledgermall.extension.MallOutboxOpsService;
import io.ledgermall.extension.MallWechatShippingOutboxHandler;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.json.JsonObject;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Request;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Real MySQL 8.4 + Redis 7.4 integration tests for WeChat MiniProgram shipping upload:
 * 1) ShipmentService publishes mall.wechat.shipping.upload Outbox event for WECHAT_PAY orders
 *    without blocking the shipment transaction even when WeChat API is failing.
 * 2) Failed upload records FAILED status & retry log, and is visible in Admin Outbox Ops (A4).
 * 3) Retry succeeds when WeChat API recovers, caches access_token in Redis with REDIS_KEY_PREFIX,
 *    maps carrier code to WeChat express_company, masks receiver phone, and is idempotent on re-delivery.
 */
final class MallWechatShippingRealDbTest {

    @Test
    void wechatPayShipmentOutboxUploadRetryAndIdempotency(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");

        Vertx vertx = Vertx.vertx();
        AtomicInteger wechatErrCode = new AtomicInteger(50001);
        AtomicInteger uploadHits = new AtomicInteger(0);
        AtomicInteger tokenHits = new AtomicInteger(0);
        AtomicReference<JsonObject> lastPayload = new AtomicReference<>();

        HttpServer mockWechatServer = vertx.createHttpServer()
                .requestHandler(req -> {
                    if ("/cgi-bin/token".equals(req.path())) {
                        int n = tokenHits.incrementAndGet();
                        req.response()
                                .putHeader("Content-Type", "application/json")
                                .end(new JsonObject()
                                        .put("access_token", "realdb_wx_token_" + n)
                                        .put("expires_in", 7200)
                                        .encode());
                        return;
                    }
                    if ("/wxa/sec/order/upload_shipping_info".equals(req.path())) {
                        req.bodyHandler(buf -> {
                            uploadHits.incrementAndGet();
                            lastPayload.set(buf.toJsonObject());
                            int code = wechatErrCode.get();
                            req.response()
                                    .putHeader("Content-Type", "application/json")
                                    .end(new JsonObject()
                                            .put("errcode", code)
                                            .put("errmsg", code == 0 ? "ok" : "wechat upstream busy")
                                            .encode());
                        });
                        return;
                    }
                    req.response().setStatusCode(404).end();
                })
                .listen(0, "127.0.0.1")
                .toCompletionStage()
                .toCompletableFuture()
                .get(10, TimeUnit.SECONDS);

        String redisPrefix = "it_d3_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + ":";
        String mockWechatBase = "http://127.0.0.1:" + mockWechatServer.actualPort();

        try (var env = new TestEnvironment(tempDir.resolve("d3-wx-ship"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2c", b2cMigrations);

            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_JWT_SECRET", "it-mall-d3-member-jwt-secret-32b!");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", "it-mall-d3-payment-hmac-secret-32b");
            settings.put("CRYPTO_MASTER_KEY", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
            settings.put("APP_MODULE_MALL_LEDGER_CODE", "mall-default");
            settings.put("APP_MODULE_MALL_WECHAT_MINIAPP_APP_ID", "wx_d3_miniapp_001");
            settings.put("APP_MODULE_MALL_WECHAT_MINIAPP_APP_SECRET", "wx_d3_secret_001");
            settings.put("APP_MODULE_MALL_WECHAT_MCH_ID", "1900000109");
            settings.put("APP_MODULE_MALL_WECHAT_API_BASE_URL", mockWechatBase);
            settings.put("REDIS_KEY_PREFIX", redisPrefix);

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallExtension(), new MallB2cExtension())));

            // Seed member OAuth binding, paid WECHAT_PAY order, and order item
            long memberId = 9001L;
            long merchantId = 1L;
            String payOrderNo = "PAY_D3_001";
            String orderNo = "ORD_D3_001";
            String openId = "oD3_OpenId_Test_001";
            String wxTxId = "42000020261208001";

            await(env.setup.preparedQuery("""
                    INSERT INTO mall_member_oauth_binding
                        (tenant_id, member_id, provider, app_id, open_id)
                    VALUES ('default', ?, 'WECHAT_MINIAPP', 'wx_d3_miniapp_001', ?)
                    """).execute(Tuple.of(memberId, openId)));

            await(env.setup.preparedQuery("""
                    INSERT INTO mall_pay_order (
                        tenant_id, pay_order_no, idempotency_key, member_id, order_type, currency,
                        goods_amount_cents, shipping_amount_cents, total_discount_cents,
                        platform_discount_cents, merchant_discount_cents, pay_amount_cents,
                        pay_channel, trade_type, gateway_trade_no, status, expires_at, paid_at
                    ) VALUES (
                        'default', ?, 'idem-d3-001', ?, 'NORMAL', 'CNY',
                        10000, 0, 0, 0, 0, 10000,
                        'WECHAT_PAY', 'JSAPI', ?, 'PAID',
                        DATE_ADD(UTC_TIMESTAMP(3), INTERVAL 30 MINUTE), UTC_TIMESTAMP(3)
                    )
                    """).execute(Tuple.of(payOrderNo, memberId, wxTxId)));

            Row payRow = await(env.setup.preparedQuery(
                    "SELECT id FROM mall_pay_order WHERE tenant_id = 'default' AND pay_order_no = ?")
                    .execute(Tuple.of(payOrderNo)))
                    .iterator().next();
            long payOrderId = payRow.getLong("id");

            await(env.setup.preparedQuery("""
                    INSERT INTO mall_order (
                        tenant_id, order_no, pay_order_id, pay_order_no, member_id, merchant_id,
                        goods_amount_cents, shipping_amount_cents, total_discount_cents,
                        platform_discount_cents, merchant_discount_cents, payable_amount_cents,
                        status, receiver_name, receiver_mobile, receiver_address, paid_at
                    ) VALUES (
                        'default', ?, ?, ?, ?, ?,
                        10000, 0, 0, 0, 0, 10000,
                        'PAID', '张三', '13912348888', '北京市朝阳区测试路1号', UTC_TIMESTAMP(3)
                    )
                    """).execute(Tuple.of(orderNo, payOrderId, payOrderNo, memberId, merchantId)));

            Row orderRow = await(env.setup.preparedQuery(
                    "SELECT id FROM mall_order WHERE tenant_id = 'default' AND order_no = ?")
                    .execute(Tuple.of(orderNo)))
                    .iterator().next();
            long orderId = orderRow.getLong("id");

            await(env.setup.preparedQuery("""
                    INSERT INTO mall_order_item (
                        tenant_id, order_id, order_no, pay_order_no, merchant_id,
                        spu_id, sku_id, spu_title, sku_name, spec_snapshot_json,
                        item_type, warehouse_code, unit_price_cents, quantity, line_subtotal_cents,
                        total_discount_cents, platform_discount_cents, merchant_discount_cents, payable_amount_cents
                    ) VALUES (
                        'default', ?, ?, ?, ?,
                        101, 201, '微信合规测试商品', '标准版', '{}',
                        'PHYSICAL', 'DEFAULT', 10000, 1, 10000,
                        0, 0, 0, 10000
                    )
                    """).execute(Tuple.of(orderId, orderNo, payOrderNo, merchantId)));

            Row itemRow = await(env.setup.preparedQuery(
                    "SELECT id FROM mall_order_item WHERE tenant_id = 'default' AND order_no = ?")
                    .execute(Tuple.of(orderNo)))
                    .iterator().next();
            long orderItemId = itemRow.getLong("id");

            // 1. Create shipment while WeChat API is returning errcode=50001 -> must NOT block shipment!
            var outboxRepo = new OutboxRepository(env.setup);
            ShipmentService shipmentService = ShipmentService.create(
                    env.setup,
                    new B2cMerchantScopePolicy(),
                    (conn, topic, bizKey, payloadJson, availableAt) -> outboxRepo.append(conn,
                            new OutboxPublishRequest(topic, bizKey, new JsonObject(payloadJson), availableAt, 8, null)),
                    new BizIdGenerator());
            ShipmentDetail shipment = await(shipmentService.createShipment(
                    MallScope.system("default"),
                    orderNo,
                    new CreateShipmentCommand(
                            "shunfeng",
                            "顺丰速运",
                            "SF20261208001",
                            "Test shipment",
                            List.of(new CreateShipmentItemInput(orderItemId, 1)))));
            String shipmentNo = shipment.shipment().shipmentNo();
            assertNotNull(shipmentNo);

            // Verify Outbox event was enqueued
            var outboxRows = await(env.setup.preparedQuery("""
                    SELECT id, topic, biz_key, payload, status
                    FROM sys_outbox_event
                    WHERE topic = ? AND biz_key = ?
                    """)
                    .execute(Tuple.of(
                            DefaultShipmentService.TOPIC_WECHAT_SHIPPING_UPLOAD,
                            "WECHAT_SHIPPING:" + shipmentNo)));
            assertEquals(1, outboxRows.size());
            Row outboxRow = outboxRows.iterator().next();
            long outboxId = outboxRow.getLong("id");
            JsonObject outboxPayload = outboxRow.getJsonObject("payload");

            // 2. Dispatch via MallWechatShippingOutboxHandler while WeChat returns 50001 -> fails & logs retry
            MallCachePort cachePort = new MallCachePort() {
                @Override
                public String prefix() {
                    return redisPrefix;
                }

                @Override
                public Future<String> get(String key) {
                    return env.redis.send(Request.cmd(Command.GET).arg(key))
                            .map(r -> r == null ? null : r.toString());
                }

                @Override
                public Future<Void> set(String key, String value, long ttlSeconds) {
                    return env.redis.send(Request.cmd(Command.SET).arg(key).arg(value)
                            .arg("EX").arg(Long.toString(Math.max(1L, ttlSeconds))))
                            .mapEmpty();
                }

                @Override
                public Future<Void> delete(String key) {
                    return env.redis.send(Request.cmd(Command.DEL).arg(key)).mapEmpty();
                }
            };
            var shippingClient = new WechatShippingClient(
                    vertx,
                    new WechatMiniAppShippingConfig(
                            "wx_d3_miniapp_001", "wx_d3_secret_001", "1900000109", mockWechatBase),
                    cachePort);
            var handler = new MallWechatShippingOutboxHandler(env.setup, shippingClient);

            var event = new OutboxEvent(
                    outboxId,
                    DefaultShipmentService.TOPIC_WECHAT_SHIPPING_UPLOAD,
                    "WECHAT_SHIPPING:" + shipmentNo,
                    outboxPayload,
                    0, 8, Instant.now(), null, Instant.now());

            assertThrows(Exception.class, () -> await(handler.handle(event)));

            Row uploadFailRow = await(env.setup.preparedQuery(
                    "SELECT status, attempt_count, wechat_errcode, wechat_express_company "
                            + "FROM mall_wechat_shipping_upload WHERE tenant_id = 'default' AND shipment_no = ?")
                    .execute(Tuple.of(shipmentNo)))
                    .iterator().next();
            assertEquals("FAILED", uploadFailRow.getString("status"));
            assertEquals(1, uploadFailRow.getInteger("attempt_count"));
            assertEquals(50001, uploadFailRow.getInteger("wechat_errcode"));
            assertEquals("SF", uploadFailRow.getString("wechat_express_company"));

            // Verify dead-letter visibility in Admin Outbox Ops (A4)
            await(env.setup.preparedQuery(
                    "UPDATE sys_outbox_event SET status = 'DEAD', last_error = 'wechat upstream busy', retry_count = 3 WHERE id = ?")
                    .execute(Tuple.of(outboxId)));
            MallOutboxOpsService outboxOps = new MallOutboxOpsService(env.setup);
            JsonObject deadList = await(outboxOps.listEvents(1, 20, "DEAD",
                    DefaultShipmentService.TOPIC_WECHAT_SHIPPING_UPLOAD, shipmentNo));
            assertEquals(1L, deadList.getLong("total"));

            // 3. WeChat recovers (errcode=0) -> retry succeeds, caches token with REDIS_KEY_PREFIX, masks phone
            wechatErrCode.set(0);
            await(handler.handle(event));

            Row uploadOkRow = await(env.setup.preparedQuery(
                    "SELECT status, attempt_count, wechat_errcode, succeeded_at "
                            + "FROM mall_wechat_shipping_upload WHERE tenant_id = 'default' AND shipment_no = ?")
                    .execute(Tuple.of(shipmentNo)))
                    .iterator().next();
            assertEquals("SUCCEEDED", uploadOkRow.getString("status"));
            assertEquals(2, uploadOkRow.getInteger("attempt_count"));
            assertEquals(0, uploadOkRow.getInteger("wechat_errcode"));
            assertNotNull(uploadOkRow.getValue("succeeded_at"));

            var retryLogs = await(env.setup.preparedQuery(
                    "SELECT attempt_no, status, wechat_errcode FROM mall_wechat_shipping_retry_log "
                            + "WHERE tenant_id = 'default' AND shipment_no = ? ORDER BY attempt_no ASC")
                    .execute(Tuple.of(shipmentNo)));
            assertEquals(2, retryLogs.size());

            // Verify Redis access_token key uses REDIS_KEY_PREFIX
            var redisResp = await(env.redis.send(Request.cmd(Command.GET)
                    .arg(redisPrefix + "wechat:miniapp:access_token:wx_d3_miniapp_001")));
            assertNotNull(redisResp);
            assertEquals("realdb_wx_token_1", redisResp.toString());

            // Verify masked phone and express company in request sent to WeChat
            JsonObject sent = lastPayload.get();
            assertNotNull(sent);
            assertEquals(wxTxId, sent.getJsonObject("order_key").getString("transaction_id"));
            var shipItem = sent.getJsonArray("shipping_list").getJsonObject(0);
            assertEquals("SF", shipItem.getString("express_company"));
            assertEquals("139****8888", shipItem.getJsonObject("contact").getString("receiver_contact"));
            assertTrue(shipItem.getString("item_desc").contains("微信合规测试商品"));

            // 4. Idempotent re-delivery: calling handler again must NOT hit WeChat API
            int hitsBefore = uploadHits.get();
            await(handler.handle(event));
            assertEquals(hitsBefore, uploadHits.get());
            assertEquals(1, tokenHits.get());
        } finally {
            mockWechatServer.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }
}
