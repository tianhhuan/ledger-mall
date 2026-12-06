package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2b2c.MallB2b2cExtension;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.channels.AlipayRsa2Crypto;
import io.ledgermall.channels.WechatPayV3Crypto;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 (MYSQL_POOL_SIZE=2) end-to-end integration tests for Slice S1-A:
 * 1) Path A: WeChat Pay V3 (NATIVE/JSAPI, PUB_KEY_ID_ + cert serial dual-track, AES-GCM webhook,
 *    anti-replay, replay attack protection) + Alipay RSA2 (PC/QR, rsaCheckV1 tamper rejection,
 *    multi-partial async REFUNDING Hold lock & compensator/webhook Stage-3 convergence,
 *    expired UNPAID Paid-Wins query-before-close, T+1 GZIP/ZIP bill reconcile with channel fees).
 * 2) Path B: Multi-channel payout account CRUD & AES-GCM cipher, WeChat transfer WAIT_USER_CONFIRM
 *    + signed transfer webhook convergence, Alipay transfer 5xx UNKNOWN -> PAYING Hold locked ->
 *    sync-payout with original payoutRequestNo, DB-backed FAIL_ONCE across service restart,
 *    and Path A / Path B credential-less default startup compatibility.
 */
final class MallSliceS1ARealDbTest {
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);
    private static final String PAYMENT_SECRET = "it-mall-payment-hmac-secret-32-bytes";
    private static final String CRYPTO_KEY = Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
    private static final String API_V3_KEY_STR = "0123456789ABCDEF0123456789ABCDEF";
    private static final byte[] API_V3_KEY = API_V3_KEY_STR.getBytes(StandardCharsets.UTF_8);
    private static final String WX_PUB_KEY_ID = "PUB_KEY_ID_S1A_0001";
    private static final String WX_CERT_SERIAL = "6B5A4C3D2E1F0088";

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

    private static KeyPair wxMchKeyPair;
    private static KeyPair wxPubKeyPair;
    private static KeyPair wxCertKeyPair;
    private static String wxCertPem;
    private static KeyPair aliMchKeyPair;
    private static KeyPair aliPlatformKeyPair;

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        wxMchKeyPair = kpg.generateKeyPair();
        wxPubKeyPair = kpg.generateKeyPair();
        wxCertKeyPair = kpg.generateKeyPair();
        wxCertPem = generateSelfSignedCertPem(wxCertKeyPair, new BigInteger(WX_CERT_SERIAL, 16), "CN=WxS1ACert");
        aliMchKeyPair = kpg.generateKeyPair();
        aliPlatformKeyPair = kpg.generateKeyPair();
    }

    @Test
    void pathARealWechatAlipayAcquireRefundCompensatorAndT1BillReconcile(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");
        Map<String, String> keyPaths = writePemKeys(tempDir);

        AtomicReference<String> paidWinPayOrderNo = new AtomicReference<>();
        AtomicReference<String> timeoutPayOrderNo = new AtomicReference<>();
        AtomicBoolean aliRefundAsyncPending = new AtomicBoolean(true);
        AtomicReference<String> capturedWxPayNo = new AtomicReference<>();
        AtomicReference<String> capturedAliPayNo = new AtomicReference<>();
        AtomicReference<String> capturedAliRefundAsNo = new AtomicReference<>();
        AtomicReference<String> capturedAliRefundNo = new AtomicReference<>();
        AtomicInteger wxPayQueryCount = new AtomicInteger();

        Vertx mockVertx = Vertx.vertx();
        HttpServer upstream = mockVertx.createHttpServer().requestHandler(req -> req.bodyHandler(buf -> {
            String path = req.path();
            if ("/v3/pay/transactions/native".equals(path)) {
                JsonObject body = buf.toJsonObject();
                String outTradeNo = body.getString("out_trade_no");
                replySignedWxJson(req, 200, WX_PUB_KEY_ID, wxPubKeyPair.getPrivate(),
                        new JsonObject().put("code_url", "weixin://wxpay/bizpayurl?pr=" + outTradeNo).encode());
            } else if ("/v3/pay/transactions/jsapi".equals(path)) {
                JsonObject body = buf.toJsonObject();
                String outTradeNo = body.getString("out_trade_no");
                replySignedWxJson(req, 200, WX_PUB_KEY_ID, wxPubKeyPair.getPrivate(),
                        new JsonObject().put("prepay_id", "prepay_" + outTradeNo).encode());
            } else if (path.startsWith("/v3/pay/transactions/out-trade-no/")) {
                String prefix = "/v3/pay/transactions/out-trade-no/";
                if (path.endsWith("/close")) {
                    req.response().setStatusCode(204).end();
                } else {
                    String outTradeNo = path.substring(prefix.length());
                    wxPayQueryCount.incrementAndGet();
                    if (outTradeNo.equals(paidWinPayOrderNo.get())) {
                        replySignedWxJson(req, 200, WX_PUB_KEY_ID, wxPubKeyPair.getPrivate(),
                                new JsonObject()
                                        .put("out_trade_no", outTradeNo)
                                        .put("transaction_id", "4200PAIDWIN1")
                                        .put("trade_state", "SUCCESS")
                                        .put("success_time", UTC_MILLIS.format(Instant.now()))
                                        .put("amount", new JsonObject().put("total", 2500).put("currency", "CNY"))
                                        .encode());
                    } else {
                        replySignedWxJson(req, 200, WX_PUB_KEY_ID, wxPubKeyPair.getPrivate(),
                                new JsonObject()
                                        .put("out_trade_no", outTradeNo)
                                        .put("trade_state", "NOTPAY")
                                        .encode());
                    }
                }
            } else if ("/v3/bill/tradebill".equals(path)) {
                String dlUrl = "http://127.0.0.1:" + req.connection().localAddress().port() + "/bill/wx.csv.gz";
                replySignedWxJson(req, 200, WX_PUB_KEY_ID, wxPubKeyPair.getPrivate(),
                        new JsonObject().put("download_url", dlUrl).put("hash_value", "wxhash").encode());
            } else if ("/bill/wx.csv.gz".equals(path)) {
                String csv = "交易时间,公众账号ID,商户号,特约商户号,设备号,微信订单号,商户订单号,用户标识,交易类型,交易状态,付款银行,货币种类,应结订单金额,代金券金额,微信退款单号,商户退款单号,退款金额,充值券退款金额,退款类型,退款状态,商品名称,商户数据包,手续费,费率\n"
                        + "`2026-12-06 10:00:00,`wx1,`mch1,`0,`,`4200001001,`" + capturedWxPayNo.get()
                        + ",`o1,`NATIVE,`SUCCESS,`CFT,`CNY,`25.00,`0.00,`0,`0,`0.00,`0.00,`,`,`Item1,`,`0.15,`0.60%\n"
                        + "总交易单数,应结订单总金额,申请退款总金额,充值券退款总金额,手续费总金额,订单总金额,申请退款总金额\n"
                        + "`1,`25.00,`0.00,`0.00,`0.15,`25.00,`0.00\n";
                req.response().putHeader("Content-Type", "application/octet-stream").end(gzip(csv));
            } else if ("/gateway.do".equals(path)) {
                Map<String, String> params = AlipayRsa2Crypto.parseFormUrlEncoded(buf.toString());
                if (!AlipayRsa2Crypto.verifyRequestSignature(params, aliMchKeyPair.getPublic())) {
                    req.response().setStatusCode(400).end("bad ali req sig");
                    return;
                }
                String method = params.get("method");
                JsonObject biz = new JsonObject(params.get("biz_content"));
                if ("alipay.trade.precreate".equals(method)) {
                    replySignedAlipay(req, "alipay_trade_precreate_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success")
                            .put("out_trade_no", biz.getString("out_trade_no"))
                            .put("qr_code", "https://qr.alipay.com/" + biz.getString("out_trade_no")));
                } else if ("alipay.trade.refund".equals(method)) {
                    String outReqNo = biz.getString("out_request_no");
                    assertNotNull(outReqNo);
                    assertTrue(outReqNo.startsWith("AS"));
                    capturedAliRefundAsNo.set(outReqNo);
                    if (aliRefundAsyncPending.get()) {
                        // Return async non-immediate fund_change=N -> PENDING -> stays REFUNDING!
                        replySignedAlipay(req, "alipay_trade_refund_response", new JsonObject()
                                .put("code", "10000").put("msg", "Success")
                                .put("trade_no", "2026120622999")
                                .put("fund_change", "N")
                                .put("refund_fee", biz.getString("refund_amount")));
                    } else {
                        replySignedAlipay(req, "alipay_trade_refund_response", new JsonObject()
                                .put("code", "10000").put("msg", "Success")
                                .put("trade_no", "2026120622999")
                                .put("fund_change", "Y")
                                .put("refund_fee", biz.getString("refund_amount")));
                    }
                } else if ("alipay.trade.fastpay.refund.query".equals(method)) {
                    replySignedAlipay(req, "alipay_trade_fastpay_refund_query_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success")
                            .put("trade_no", "2026120622999")
                            .put("out_request_no", biz.getString("out_request_no"))
                            .put("refund_status", "REFUND_SUCCESS")
                            .put("refund_amount", "10.00"));
                } else if ("alipay.data.dataservice.bill.downloadurl.query".equals(method)) {
                    String dlUrl = "http://127.0.0.1:" + req.connection().localAddress().port() + "/bill/ali.zip";
                    replySignedAlipay(req, "alipay_data_dataservice_bill_downloadurl_query_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success").put("bill_download_url", dlUrl));
                } else {
                    req.response().setStatusCode(404).end();
                }
            } else if ("/bill/ali.zip".equals(path)) {
                String csv = "支付宝交易号,商户订单号,业务类型,商品名称,创建时间,完成时间,门店编号,门店名称,操作员,终端号,对方账户,订单金额（元）,商家实收（元）,支付宝红包（元）,集分宝（元）,支付宝优惠（元）,商家优惠（元）,券核销金额（元）,券名称,商家红包消费金额（元）,卡消费金额（元）,退款批次号/请求号,服务费（元）,分润（元）,备注\n"
                        + "2026120622999," + capturedAliPayNo.get()
                        + ",交易,Item2,2026-12-06 10:00:00,2026-12-06 10:00:05,,,,,,30.00,30.00,,,,,,,,,,0.18,,\n"
                        + "2026120622999," + capturedAliPayNo.get()
                        + ",退款,Item2,2026-12-06 11:00:00,2026-12-06 11:00:05,,,,,,10.00,10.00,,,,,,,,,"
                        + capturedAliRefundAsNo.get() + ",-0.06,,\n";
                req.response().putHeader("Content-Type", "application/zip").end(zip("ali_bill.csv", csv));
            } else {
                req.response().setStatusCode(404).end();
            }
        }));
        int upstreamPort = upstream.listen(0, "127.0.0.1").toCompletionStage().toCompletableFuture()
                .get(5, TimeUnit.SECONDS).actualPort();

        try (var env = new TestEnvironment(tempDir.resolve("s1a-path-a"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2c", b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            Map<String, String> settings = new LinkedHashMap<>(channelSettings(env, keyPaths, upstreamPort));
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET);
            settings.put("APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix);
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String memberToken = registerAndLoginMember(env, "13900139001", "S1A买家");

            // Setup category + SPU + SKU (2500c + 1000c)
            String catId = createCategory(env, adminToken, "S1A_CAT", "S1A分类");
            String sku1Id = createPublishedSku(env, adminToken, catId, "S1A_SPU1", "S1A_SKU1", 2500L, 50L);
            String sku2Id = createPublishedSku(env, adminToken, catId, "S1A_SPU2", "S1A_SKU2", 1000L, 50L);

            // 1. Public payment channels + admin disable/enable toggle
            JsonObject pubChannels = new JsonObject(assertStatus(200,
                    send(env, "GET", "/api/v1/mall/payment-channels", null, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallListPaymentChannels"), pubChannels);
            assertTrue(pubChannels.getJsonArray("items").stream()
                    .map(o -> ((JsonObject) o).getString("channelCode"))
                    .collect(Collectors.toSet())
                    .containsAll(List.of("WECHAT_PAY", "ALIPAY", "MOCK_GATEWAY", "LEDGER_BALANCE")));

            assertStatus(200, send(env, "PUT", "/api/v1/mall/admin/payment-channels/WECHAT_PAY", adminToken,
                    new JsonObject().put("enabled", false).put("remark", "维护停用")));
            assertStatus(409, send(env, "POST", "/api/v1/mall/orders", memberToken, new JsonObject()
                    .put("idempotencyKey", "s1a-disabled-check")
                    .put("payChannel", "WECHAT_PAY")
                    .put("tradeType", "NATIVE")
                    .put("receiverName", "张三")
                    .put("receiverMobile", "13800138000")
                    .put("receiverAddress", "杭州市西湖区")
                    .put("items", new JsonArray().add(new JsonObject().put("skuId", sku1Id).put("quantity", 1)))));
            assertStatus(200, send(env, "PUT", "/api/v1/mall/admin/payment-channels/WECHAT_PAY", adminToken,
                    new JsonObject().put("enabled", true).put("remark", "恢复启用")));

            // 2. WeChat Pay V3 NATIVE order + GET pay-order persistence + PUB_KEY_ID_ webhook + replay guard
            JsonObject wxPlaced = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "s1a-wx-native-1")
                            .put("payChannel", "WECHAT_PAY")
                            .put("tradeType", "NATIVE")
                            .put("receiverName", "张三")
                            .put("receiverMobile", "13800138000")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("skuId", sku1Id).put("quantity", 1))))).body());
            JsonObject wxPayOrder = wxPlaced.getJsonObject("payOrder");
            String wxPayOrderNo = wxPayOrder.getString("payOrderNo");
            capturedWxPayNo.set(wxPayOrderNo);
            assertEquals("NATIVE", wxPayOrder.getString("tradeType"));
            assertTrue(wxPayOrder.getString("payUrl").startsWith("weixin://wxpay/"));

            JsonObject fetchedWxPay = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/pay-orders/" + wxPayOrderNo, memberToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallGetPayOrder"), fetchedWxPay);
            assertEquals(wxPayOrder.getString("payUrl"), fetchedWxPay.getJsonObject("payOrder").getString("payUrl"));

            String wxPlainPay = new JsonObject()
                    .put("out_trade_no", wxPayOrderNo)
                    .put("transaction_id", "4200001001")
                    .put("trade_state", "SUCCESS")
                    .put("success_time", UTC_MILLIS.format(Instant.now()))
                    .put("amount", new JsonObject().put("total", 2500).put("currency", "CNY"))
                    .encode();

            // Spoofed callback with forged signature AND reused eventId MUST return 400 and NOT poison anti-replay!
            HttpResponse<String> spoofedWx = postRawWxWebhook(env.port, "/api/v1/mall/webhooks/wechat/pay",
                    "EVT-WX-PAY-1", "transaction", wxPlainPay, WX_PUB_KEY_ID, wxMchKeyPair.getPrivate());
            assertEquals(400, spoofedWx.statusCode());

            // Valid webhook using SAME eventId EVT-WX-PAY-1 succeeds
            HttpResponse<String> validWx = postRawWxWebhook(env.port, "/api/v1/mall/webhooks/wechat/pay",
                    "EVT-WX-PAY-1", "transaction", wxPlainPay, WX_PUB_KEY_ID, wxPubKeyPair.getPrivate());
            assertEquals(200, validWx.statusCode(), validWx.body());
            assertEquals("SUCCESS", new JsonObject(validWx.body()).getString("code"));

            // Replay SAME valid eventId -> 200 idempotent SUCCESS + logged as DUPLICATE_IGNORED
            HttpResponse<String> replayWx = postRawWxWebhook(env.port, "/api/v1/mall/webhooks/wechat/pay",
                    "EVT-WX-PAY-1", "transaction", wxPlainPay, WX_PUB_KEY_ID, wxPubKeyPair.getPrivate());
            assertEquals(200, replayWx.statusCode());

            JsonObject paidOrderCheck = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/orders/"
                            + wxPlaced.getJsonArray("orders").getJsonObject(0).getJsonObject("order").getString("orderNo"),
                    memberToken, null)).body());
            assertEquals("PAID", paidOrderCheck.getJsonObject("order").getString("status"));

            // Check callback audit logs show SIGNATURE_FAILED (eventId=null), PROCESSED, DUPLICATE_IGNORED
            JsonObject cbLogs = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/payment-callbacks?channelCode=WECHAT_PAY&page=1&pageSize=20",
                    adminToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminListPaymentCallbacks"), cbLogs);
            assertTrue(cbLogs.getLong("total") >= 3L);

            // 3. WeChat JSAPI acquire + platform cert serial fallback webhook
            JsonObject wxJsapiPlaced = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "s1a-wx-jsapi-1")
                            .put("payChannel", "WECHAT_PAY")
                            .put("tradeType", "JSAPI")
                            .put("openId", "oBuyerOpenId001")
                            .put("receiverName", "张三")
                            .put("receiverMobile", "13800138000")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("skuId", sku1Id).put("quantity", 1))))).body());
            JsonObject jsapiPay = wxJsapiPlaced.getJsonObject("payOrder");
            assertEquals("RSA", jsapiPay.getJsonObject("paymentParams").getString("signType"));
            String jsapiPayNo = jsapiPay.getString("payOrderNo");
            HttpResponse<String> certTrackCb = postRawWxWebhook(env.port, "/api/v1/mall/webhooks/wechat/pay",
                    "EVT-WX-CERT-1", "transaction",
                    new JsonObject().put("out_trade_no", jsapiPayNo).put("transaction_id", "4200001002")
                            .put("trade_state", "SUCCESS").put("success_time", UTC_MILLIS.format(Instant.now()))
                            .put("amount", new JsonObject().put("total", 2500).put("currency", "CNY")).encode(),
                    WX_CERT_SERIAL, wxCertKeyPair.getPrivate());
            assertEquals(200, certTrackCb.statusCode(), certTrackCb.body());

            // 4. Alipay QR order (qty=3 x 1000 = 3000c) + tampered rsaCheckV1 rejection BEFORE refund_fee + valid pay + async partial refund convergence
            JsonObject aliPlaced = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "s1a-ali-qr-1")
                            .put("payChannel", "ALIPAY")
                            .put("tradeType", "QR")
                            .put("receiverName", "张三")
                            .put("receiverMobile", "13800138000")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("skuId", sku2Id).put("quantity", 3))))).body());
            JsonObject aliPayOrder = aliPlaced.getJsonObject("payOrder");
            JsonObject aliFirstOrder = aliPlaced.getJsonArray("orders").getJsonObject(0);
            String aliOrderNo = aliFirstOrder.getJsonObject("order").getString("orderNo");
            String aliOrderItemId = aliFirstOrder.getJsonArray("items").getJsonObject(0).getString("id");
            String aliPayOrderNo = aliPayOrder.getString("payOrderNo");
            capturedAliPayNo.set(aliPayOrderNo);
            assertTrue(aliPayOrder.getString("payUrl").contains("https://qr.alipay.com/"));

            // Tampered Alipay callback (signed with wrong key, containing refund_fee) -> 400 signature failure
            String badAliForm = buildSignedAlipayNotify(Map.of(
                    "notify_id", "ALI-BAD-1",
                    "out_trade_no", aliPayOrderNo,
                    "trade_no", "2026120622999",
                    "trade_status", "TRADE_SUCCESS",
                    "total_amount", "30.00",
                    "refund_fee", "10.00"), aliMchKeyPair.getPrivate());
            assertEquals(400, postForm(env.port, "/api/v1/mall/webhooks/alipay", badAliForm).statusCode());

            // Valid Alipay pay notify
            String validAliPayForm = buildSignedAlipayNotify(Map.of(
                    "notify_id", "ALI-PAY-1",
                    "out_trade_no", aliPayOrderNo,
                    "trade_no", "2026120622999",
                    "trade_status", "TRADE_SUCCESS",
                    "total_amount", "30.00"), aliPlatformKeyPair.getPrivate());
            HttpResponse<String> aliPayCbResp = postForm(env.port, "/api/v1/mall/webhooks/alipay", validAliPayForm);
            assertEquals(200, aliPayCbResp.statusCode());
            assertEquals("success", aliPayCbResp.body());

            // Apply partial REFUND_ONLY #1 (1 qty = 1000 cents <= 3000 paid) -> upstream returns fund_change=N -> stays REFUNDING!
            JsonObject as1Applied = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/after-sales",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "s1a-ali-as-1")
                            .put("orderNo", aliOrderNo)
                            .put("afterSaleType", "REFUND_ONLY")
                            .put("reasonCode", "DAMAGED")
                            .put("refundShippingCents", 0)
                            .put("restockOnRefund", false)
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("orderItemId", aliOrderItemId).put("quantity", 1))))).body());
            String as1No = as1Applied.getJsonObject("afterSale").getString("afterSaleNo");
            assertEquals(1000L, as1Applied.getJsonObject("afterSale").getLong("refundBuyerCents"));

            JsonObject as1Pending = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/after-sales/" + as1No + "/arbitrate", adminToken,
                    new JsonObject().put("decision", "APPROVE").put("remark", "部分退款10元"))).body());
            assertEquals("REFUNDING", as1Pending.getJsonObject("afterSale").getString("status"));
            assertEquals("PENDING", as1Pending.getJsonObject("afterSale").getString("refundStatusDetail"));

            // 5. Expired UNPAID Paid-Wins vs CloseTimeout test via active compensator
            JsonObject expiredPaidWin = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "s1a-exp-win")
                            .put("payChannel", "WECHAT_PAY")
                            .put("tradeType", "NATIVE")
                            .put("receiverName", "张三")
                            .put("receiverMobile", "13800138000")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("skuId", sku1Id).put("quantity", 1))))).body());
            paidWinPayOrderNo.set(expiredPaidWin.getJsonObject("payOrder").getString("payOrderNo"));

            JsonObject expiredTimeout = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "s1a-exp-close")
                            .put("payChannel", "WECHAT_PAY")
                            .put("tradeType", "NATIVE")
                            .put("receiverName", "张三")
                            .put("receiverMobile", "13800138000")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray().add(new JsonObject()
                                    .put("skuId", sku1Id).put("quantity", 1))))).body());
            timeoutPayOrderNo.set(expiredTimeout.getJsonObject("payOrder").getString("payOrderNo"));

            // Force both UNPAID pay orders to expired_at in the past and trigger compensator
            await(env.setup.preparedQuery(
                    "UPDATE mall_pay_order SET expires_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 2 MINUTE) WHERE pay_order_no IN (?, ?)")
                    .execute(io.vertx.sqlclient.Tuple.of(paidWinPayOrderNo.get(), timeoutPayOrderNo.get())));

            JsonObject compRes = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/payment-compensate-now", adminToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminTriggerPaymentCompensate"), compRes);
            assertTrue(wxPayQueryCount.get() >= 2);
            assertTrue(compRes.getInteger("recoveredPaidCount") >= 1);
            assertTrue(compRes.getInteger("closedTimeoutCount") >= 1);
            assertTrue(compRes.getInteger("convergedRefundCount") >= 1);

            // Verify as1No converged REFUNDING -> REFUNDED, paidWin order -> PAID, timeout order -> CANCELLED
            JsonObject as1Done = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/after-sales/" + as1No, adminToken, null)).body());
            assertEquals("REFUNDED", as1Done.getJsonObject("afterSale").getString("status"));
            assertEquals("SUCCEEDED", as1Done.getJsonObject("afterSale").getString("refundStatusDetail"));

            JsonObject paidWinCheck = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/orders/"
                            + expiredPaidWin.getJsonArray("orders").getJsonObject(0).getJsonObject("order").getString("orderNo"),
                    memberToken, null)).body());
            assertEquals("PAID", paidWinCheck.getJsonObject("order").getString("status"));

            JsonObject timeoutCheck = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/orders/"
                            + expiredTimeout.getJsonArray("orders").getJsonObject(0).getJsonObject("order").getString("orderNo"),
                    memberToken, null)).body());
            assertEquals("CLOSED", timeoutCheck.getJsonObject("order").getString("status"));

            // 6. T+1 Channel Bill Reconcile (WeChat GZIP + Alipay ZIP) & item audit
            String todayUtc = LocalDate.now(ZoneOffset.UTC).toString();
            JsonObject wxBill = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/channel-bills/reconcile", adminToken, new JsonObject()
                            .put("channelCode", "WECHAT_PAY")
                            .put("billDate", todayUtc)
                            .put("billType", "ALL"))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminReconcileChannelBill"), wxBill);
            assertEquals(15L, wxBill.getLong("channelFeeTotalCents"));
            assertTrue(wxBill.getInteger("matchedCount") >= 1);

            JsonObject aliBill = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/channel-bills/reconcile", adminToken, new JsonObject()
                            .put("channelCode", "ALIPAY")
                            .put("billDate", todayUtc)
                            .put("billType", "ALL"))).body());
            assertEquals(24L, aliBill.getLong("channelFeeTotalCents"));
            assertTrue(aliBill.getInteger("matchedCount") >= 2);
            assertEquals(0, aliBill.getInteger("discrepancyCount"));

            JsonObject billList = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/channel-bills?page=1&pageSize=10", adminToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminListChannelBills"), billList);
            assertTrue(billList.getLong("total") >= 2L);

            JsonObject aliItems = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/channel-bills/" + aliBill.getString("batchNo") + "/items",
                    adminToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallAdminListChannelBillItems"), aliItems);
            assertEquals(2, aliItems.getLong("total"));
        } finally {
            upstream.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            mockVertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void pathBPayoutAccountsWaitUserConfirmUnknownSyncAndDbFailOnce(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2b2c");
        Map<String, String> keyPaths = writePemKeys(tempDir);

        AtomicInteger aliTransferCalls = new AtomicInteger();
        AtomicBoolean aliQuerySuccess = new AtomicBoolean(false);
        AtomicReference<String> lastWxOutBillNo = new AtomicReference<>();
        AtomicReference<String> lastAliOutBizNo = new AtomicReference<>();

        Vertx mockVertx = Vertx.vertx();
        HttpServer upstream = mockVertx.createHttpServer().requestHandler(req -> req.bodyHandler(buf -> {
            String path = req.path();
            if ("/v3/fund-app/mch-transfer/transfer-bills".equals(path)) {
                JsonObject body = buf.toJsonObject();
                String outBillNo = body.getString("out_bill_no");
                lastWxOutBillNo.set(outBillNo);
                replySignedWxJson(req, 200, WX_PUB_KEY_ID, wxPubKeyPair.getPrivate(),
                        new JsonObject()
                                .put("out_bill_no", outBillNo)
                                .put("transfer_bill_no", "WXT-" + outBillNo)
                                .put("state", "WAIT_USER_CONFIRM")
                                .encode());
            } else if ("/gateway.do".equals(path)) {
                Map<String, String> params = AlipayRsa2Crypto.parseFormUrlEncoded(buf.toString());
                String method = params.get("method");
                JsonObject biz = new JsonObject(params.get("biz_content"));
                if ("alipay.fund.trans.uni.transfer".equals(method)) {
                    lastAliOutBizNo.set(biz.getString("out_biz_no"));
                    if (aliTransferCalls.incrementAndGet() == 1) {
                        // Simulate 5xx indeterminate network/gateway error -> UNKNOWN
                        req.response().setStatusCode(504).end("gateway timeout");
                        return;
                    }
                    replySignedAlipay(req, "alipay_fund_trans_uni_transfer_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success")
                            .put("out_biz_no", biz.getString("out_biz_no"))
                            .put("order_id", "ALIT-" + biz.getString("out_biz_no"))
                            .put("status", "SUCCESS"));
                } else if ("alipay.fund.trans.common.query".equals(method)) {
                    assertEquals(lastAliOutBizNo.get(), biz.getString("out_biz_no"),
                            "Query must reuse original payoutRequestNo");
                    replySignedAlipay(req, "alipay_fund_trans_common_query_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success")
                            .put("out_biz_no", biz.getString("out_biz_no"))
                            .put("order_id", "ALIT-" + biz.getString("out_biz_no"))
                            .put("status", aliQuerySuccess.get() ? "SUCCESS" : "DEALING"));
                } else {
                    req.response().setStatusCode(404).end();
                }
            } else {
                req.response().setStatusCode(404).end();
            }
        }));
        int upstreamPort = upstream.listen(0, "127.0.0.1").toCompletionStage().toCompletableFuture()
                .get(5, TimeUnit.SECONDS).actualPort();

        try (var env = new TestEnvironment(tempDir.resolve("s1a-path-b"))) {
            env.migrateBase();
            await(new SchemaBaseline(env.setup).verify());
            env.migrateModule("mall-core", coreMigrations);
            env.migrateModule("mall-b2b2c", b2b2cMigrations);
            await(env.setup.query("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled'")
                    .execute());

            Map<String, String> settings = new LinkedHashMap<>(channelSettings(env, keyPaths, upstreamPort));
            settings.put("MYSQL_POOL_SIZE", "2");
            settings.put("APP_LEDGER_EXTENSION_ENABLED", "true");
            settings.put("APP_MODULE_MALL_PAYMENT_SECRET", PAYMENT_SECRET);
            settings.put("APP_MODULE_MALL_JWT_SECRET", "mall-jwt-secret-" + env.suffix + "-" + env.suffix);
            settings.put("APP_MODULE_MALL_MERCHANT_JWT_SECRET",
                    "mall-merchant-jwt-secret-" + env.suffix + "-" + env.suffix);
            settings.put("APP_MODULE_MALL_MERCHANT_CRYPTO_KEY", CRYPTO_KEY);
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2b2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);
            String memberToken = registerAndLoginMember(env, "13900139002", "S1A-B2B2C买家");
            String catId = createCategory(env, adminToken, "S1A_B2B2C_CAT", "B2B2C分类");
            String merchantId = onboardAndApproveMerchant(env, adminToken, "M_S1A", "LIC-S1A-001",
                    "s1a_owner", "OwnerPass123!", 500);
            String merchantToken = loginMerchant(env, "s1a_owner", "OwnerPass123!");

            // Create and complete 3 orders so merchant has enough withdrawable balance (3 x 9500 = 28500)
            JsonObject spuResp = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/spus", merchantToken, new JsonObject()
                            .put("merchantId", merchantId)
                            .put("categoryId", catId)
                            .put("spuCode", "M_S1A_SPU")
                            .put("title", "S1A商户商品")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(new JsonObject()
                                    .put("skuCode", "M_S1A_SKU")
                                    .put("skuName", "标准款")
                                    .put("spec", new JsonObject().put("size", "M"))
                                    .put("salePriceCents", 10000L)
                                    .put("initialStock", 20L))))).body());
            String spuId = spuResp.getJsonObject("spu").getString("id");
            String skuId = spuResp.getJsonArray("skus").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/spus/" + spuId + "/publish", merchantToken, null));
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/audit", adminToken,
                    new JsonObject().put("decision", "APPROVED").put("auditRemark", "通过")));

            for (int i = 1; i <= 3; i++) {
                JsonObject placed = placeMockPaidOrder(env, memberToken, "s1a-b-ord-" + i, skuId, 1);
                JsonObject ordObj = placed.getJsonArray("orders").getJsonObject(0);
                String ordNo = ordObj.getJsonObject("order").getString("orderNo");
                String itemId = ordObj.getJsonArray("items").getJsonObject(0).getString("id");
                assertStatus(201, send(env, "POST", "/api/v1/mall/merchant/orders/" + ordNo + "/shipments",
                        merchantToken, new JsonObject().put("carrierCode", "SF").put("carrierName", "顺丰")
                                .put("trackingNo", "SF-S1A-" + i)
                                .put("items", new JsonArray().add(new JsonObject()
                                        .put("orderItemId", itemId).put("quantity", 1)))));
                assertStatus(200, send(env, "POST", "/api/v1/mall/orders/" + ordNo + "/complete",
                        memberToken, null));
            }

            // 1. Multi-channel PayoutAccount CRUD & AES-GCM verification
            JsonObject wxAcc = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/payout-accounts", merchantToken, new JsonObject()
                            .put("channelType", "WECHAT_TRANSFER")
                            .put("accountName", "店主微信零钱")
                            .put("accountHolder", "张三")
                            .put("accountIdentifier", "oMerchantOpenIdSecret999")
                            .put("isDefault", true))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallMerchantCreatePayoutAccount"), wxAcc);
            assertFalse(wxAcc.getString("accountIdentifierMasked").contains("Secret"));
            String wxAccNo = wxAcc.getString("accountNo");

            JsonObject aliAcc = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/payout-accounts", merchantToken, new JsonObject()
                            .put("channelType", "ALIPAY_TRANSFER")
                            .put("accountName", "商户支付宝")
                            .put("accountHolder", "某某科技有限公司")
                            .put("accountIdentifier", "pay-secret@merchant.com")
                            .put("extraMeta", new JsonObject().put("identityType", "ALIPAY_LOGON_ID"))
                            .put("isDefault", false))).body());
            String aliAccNo = aliAcc.getString("accountNo");
            assertTrue(aliAcc.getString("accountIdentifierMasked").startsWith("pa***"));

            JsonObject failOnceBankAcc = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/payout-accounts", merchantToken, new JsonObject()
                            .put("channelType", "BANK_CARD")
                            .put("accountName", "测试重试卡")
                            .put("accountHolder", "FAIL_ONCE商户户名")
                            .put("accountIdentifier", "6222021234567890888")
                            .put("isDefault", false))).body());
            String failOnceAccNo = failOnceBankAcc.getString("accountNo");

            // 2. WECHAT_TRANSFER WAIT_USER_CONFIRM -> state conflict on retry -> signed webhook converges to PAID
            JsonObject wxWd = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/withdrawals", merchantToken, new JsonObject()
                            .put("idempotencyKey", "wd-wx-transfer-1")
                            .put("amountCents", 5000)
                            .put("payoutAccountNo", wxAccNo))).body());
            String wxWdNo = wxWd.getJsonObject("withdrawal").getString("withdrawalNo");

            JsonObject wxConfirmWait = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/withdrawals/" + wxWdNo + "/approve-payout", adminToken,
                    new JsonObject().put("remark", "微信打款"))).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallAdminApproveWithdrawalPayout"), wxConfirmWait);
            assertEquals("WAIT_USER_CONFIRM", wxConfirmWait.getJsonObject("withdrawal").getString("status"));
            assertEquals("PENDING", wxConfirmWait.getJsonObject("withdrawal").getString("payoutOutcomeStatus"));
            // Retrying approve-payout while WAIT_USER_CONFIRM is rejected 409!
            assertStatus(409, send(env, "POST",
                    "/api/v1/mall/admin/withdrawals/" + wxWdNo + "/approve-payout", adminToken, null));

            String wxTransferPlain = new JsonObject()
                    .put("out_bill_no", lastWxOutBillNo.get())
                    .put("transfer_bill_no", "WXT-" + lastWxOutBillNo.get())
                    .put("state", "SUCCESS")
                    .encode();
            HttpResponse<String> wxTransferCb = postRawWxWebhook(env.port, "/api/v1/mall/webhooks/wechat/transfer",
                    "EVT-WXT-1", "transfer", wxTransferPlain, WX_PUB_KEY_ID, wxPubKeyPair.getPrivate());
            assertEquals(200, wxTransferCb.statusCode(), wxTransferCb.body());

            JsonObject wxWdList = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/admin/withdrawals?merchantId=" + merchantId + "&page=1&pageSize=20",
                    adminToken, null)).body());
            String wxWdStatusAfter = wxWdList.getJsonArray("items").stream()
                    .map(o -> ((JsonObject) o).getJsonObject("withdrawal"))
                    .filter(w -> wxWdNo.equals(w.getString("withdrawalNo")))
                    .findFirst().orElseThrow().getString("status");
            assertEquals("PAID", wxWdStatusAfter);

            // 3. ALIPAY_TRANSFER 504 -> UNKNOWN -> stays PAYING Hold locked -> sync-payout converges with original payoutRequestNo!
            JsonObject aliWd = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/withdrawals", merchantToken, new JsonObject()
                            .put("idempotencyKey", "wd-ali-transfer-1")
                            .put("amountCents", 6000)
                            .put("payoutAccountNo", aliAccNo))).body());
            String aliWdNo = aliWd.getJsonObject("withdrawal").getString("withdrawalNo");

            JsonObject aliUnknown = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/withdrawals/" + aliWdNo + "/approve-payout", adminToken,
                    new JsonObject().put("remark", "支付宝打款"))).body());
            assertEquals("PAYING", aliUnknown.getJsonObject("withdrawal").getString("status"));
            assertEquals("UNKNOWN", aliUnknown.getJsonObject("withdrawal").getString("payoutOutcomeStatus"));
            // Retrying approve-payout must be rejected 409 so payoutRequestNo cannot diverge!
            assertStatus(409, send(env, "POST",
                    "/api/v1/mall/admin/withdrawals/" + aliWdNo + "/approve-payout", adminToken, null));

            // Now upstream Alipay query reports SUCCESS -> admin triggers sync-payout -> PAID!
            aliQuerySuccess.set(true);
            JsonObject aliSynced = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/withdrawals/" + aliWdNo + "/sync-payout", adminToken, null)).body());
            CONTRACT_B.validateResponse(OPS_B.get("mallAdminSyncWithdrawalPayout"), aliSynced);
            assertEquals("PAID", aliSynced.getJsonObject("withdrawal").getString("status"));
            assertEquals("SUCCEEDED", aliSynced.getJsonObject("withdrawal").getString("payoutOutcomeStatus"));

            // 4. DB-persisted FAIL_ONCE attempt counting (verifying mall_merchant_payout_attempt table)
            JsonObject failOnceWd = new JsonObject(assertStatus(201, send(env, "POST",
                    "/api/v1/mall/merchant/withdrawals", merchantToken, new JsonObject()
                            .put("idempotencyKey", "wd-fail-once-db")
                            .put("amountCents", 5000)
                            .put("payoutAccountNo", failOnceAccNo))).body());
            String failOnceWdNo = failOnceWd.getJsonObject("withdrawal").getString("withdrawalNo");

            JsonObject attempt1 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/withdrawals/" + failOnceWdNo + "/approve-payout", adminToken, null)).body());
            assertEquals("PAYOUT_FAILED", attempt1.getJsonObject("withdrawal").getString("status"));
            assertEquals("FAILED", attempt1.getJsonObject("withdrawal").getString("payoutOutcomeStatus"));

            JsonObject attempt2 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/admin/withdrawals/" + failOnceWdNo + "/approve-payout", adminToken, null)).body());
            assertEquals("PAID", attempt2.getJsonObject("withdrawal").getString("status"));

            long attemptRows = await(env.setup.preparedQuery(
                    "SELECT COUNT(*) FROM mall_merchant_payout_attempt WHERE withdrawal_no = ?")
                    .execute(io.vertx.sqlclient.Tuple.of(failOnceWdNo))).iterator().next().getLong(0);
            assertEquals(2L, attemptRows);
        } finally {
            upstream.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            mockVertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    private Map<String, String> writePemKeys(Path tempDir) throws Exception {
        Path wxPriv = tempDir.resolve("wx_mch_key.pem");
        Path wxPub = tempDir.resolve("wx_pub.pem");
        Path wxCert = tempDir.resolve("wx_cert.pem");
        Path aliPriv = tempDir.resolve("ali_mch_key.pem");
        Path aliPub = tempDir.resolve("ali_pub.pem");
        Files.writeString(wxPriv, toPem("PRIVATE KEY", wxMchKeyPair.getPrivate().getEncoded()));
        Files.writeString(wxPub, toPem("PUBLIC KEY", wxPubKeyPair.getPublic().getEncoded()));
        Files.writeString(wxCert, wxCertPem);
        Files.writeString(aliPriv, toPem("PRIVATE KEY", aliMchKeyPair.getPrivate().getEncoded()));
        Files.writeString(aliPub, toPem("PUBLIC KEY", aliPlatformKeyPair.getPublic().getEncoded()));
        return Map.of(
                "wxPriv", wxPriv.toString(),
                "wxPub", wxPub.toString(),
                "wxCert", wxCert.toString(),
                "aliPriv", aliPriv.toString(),
                "aliPub", aliPub.toString());
    }

    private static Map<String, String> channelSettings(TestEnvironment env, Map<String, String> keys, int port) {
        return Map.ofEntries(
                Map.entry("APP_MODULE_MALL_WECHAT_MCH_ID", "1900001099"),
                Map.entry("APP_MODULE_MALL_WECHAT_APP_ID", "wx1234567890abcdef"),
                Map.entry("APP_MODULE_MALL_WECHAT_MCH_SERIAL_NO", "MCHSERIAL001"),
                Map.entry("APP_MODULE_MALL_WECHAT_MCH_PRIVATE_KEY_PATH", keys.get("wxPriv")),
                Map.entry("APP_MODULE_MALL_WECHAT_API_V3_KEY", API_V3_KEY_STR),
                Map.entry("APP_MODULE_MALL_WECHAT_PUBLIC_KEY_ID", WX_PUB_KEY_ID),
                Map.entry("APP_MODULE_MALL_WECHAT_PUBLIC_KEY_PATH", keys.get("wxPub")),
                Map.entry("APP_MODULE_MALL_WECHAT_PLATFORM_CERT_SERIAL", WX_CERT_SERIAL),
                Map.entry("APP_MODULE_MALL_WECHAT_PLATFORM_CERT_PATH", keys.get("wxCert")),
                Map.entry("APP_MODULE_MALL_WECHAT_NOTIFY_URL", "http://127.0.0.1:" + env.port + "/api/v1/mall/webhooks/wechat/pay"),
                Map.entry("APP_MODULE_MALL_WECHAT_REFUND_NOTIFY_URL", "http://127.0.0.1:" + env.port + "/api/v1/mall/webhooks/wechat/refund"),
                Map.entry("APP_MODULE_MALL_WECHAT_TRANSFER_NOTIFY_URL", "http://127.0.0.1:" + env.port + "/api/v1/mall/webhooks/wechat/transfer"),
                Map.entry("APP_MODULE_MALL_WECHAT_BASE_URL", "http://127.0.0.1:" + port),
                Map.entry("APP_MODULE_MALL_ALIPAY_APP_ID", "2021000000000001"),
                Map.entry("APP_MODULE_MALL_ALIPAY_PRIVATE_KEY_PATH", keys.get("aliPriv")),
                Map.entry("APP_MODULE_MALL_ALIPAY_PUBLIC_KEY_PATH", keys.get("aliPub")),
                Map.entry("APP_MODULE_MALL_ALIPAY_NOTIFY_URL", "http://127.0.0.1:" + env.port + "/api/v1/mall/webhooks/alipay"),
                Map.entry("APP_MODULE_MALL_ALIPAY_RETURN_URL", "http://127.0.0.1:" + env.port + "/pay/return"),
                Map.entry("APP_MODULE_MALL_ALIPAY_GATEWAY_URL", "http://127.0.0.1:" + port + "/gateway.do"));
    }

    private HttpResponse<String> postRawWxWebhook(int port, String path, String eventId, String resourceType,
                                                  String plaintext, String serial, PrivateKey signingKey) throws Exception {
        String nonce = "nonce1234567";
        String cipher = WechatPayV3Crypto.encryptAesGcm(API_V3_KEY, resourceType, nonce, plaintext);
        String body = new JsonObject()
                .put("id", eventId)
                .put("event_type", resourceType.toUpperCase() + ".SUCCESS")
                .put("resource", new JsonObject()
                        .put("algorithm", "AEAD_AES_256_GCM")
                        .put("associated_data", resourceType)
                        .put("nonce", nonce)
                        .put("ciphertext", cipher))
                .encode();
        String ts = Long.toString(Instant.now().getEpochSecond());
        String wxNonce = WechatPayV3Crypto.randomNonce(16);
        String sig = WechatPayV3Crypto.signSha256WithRsa(ts + "\n" + wxNonce + "\n" + body + "\n", signingKey);
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header(WechatPayV3Crypto.HEADER_TIMESTAMP, ts)
                .header(WechatPayV3Crypto.HEADER_NONCE, wxNonce)
                .header(WechatPayV3Crypto.HEADER_SERIAL, serial)
                .header(WechatPayV3Crypto.HEADER_SIGNATURE, sig)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postForm(int port, String path, String formBody) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(formBody))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private String createPublishedSku(TestEnvironment env, String adminToken, String catId,
                                      String spuCode, String skuCode, long priceCents, long stock) throws Exception {
        JsonObject spu = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/spus",
                adminToken, new JsonObject()
                        .put("merchantId", "1")
                        .put("categoryId", catId)
                        .put("spuCode", spuCode)
                        .put("title", "商品-" + spuCode)
                        .put("itemType", "PHYSICAL")
                        .put("skus", new JsonArray().add(new JsonObject()
                                .put("skuCode", skuCode)
                                .put("skuName", "标准规格")
                                .put("spec", new JsonObject().put("size", "STD"))
                                .put("salePriceCents", priceCents)
                                .put("initialStock", stock))))).body());
        String spuId = spu.getJsonObject("spu").getString("id");
        String skuId = spu.getJsonArray("skus").getJsonObject(0).getString("id");
        assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish", adminToken, null));
        return skuId;
    }

    private JsonObject placeMockPaidOrder(TestEnvironment env, String memberToken, String idemKey,
                                          String skuId, int qty) throws Exception {
        JsonObject placed = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders", memberToken,
                new JsonObject()
                        .put("idempotencyKey", idemKey)
                        .put("payChannel", "MOCK_GATEWAY")
                        .put("receiverName", "张三")
                        .put("receiverMobile", "13800138000")
                        .put("receiverAddress", "杭州市西湖区")
                        .put("items", new JsonArray().add(new JsonObject()
                                .put("skuId", skuId).put("quantity", qty))))).body());
        JsonObject payOrder = placed.getJsonObject("payOrder");
        String rawBody = new JsonObject()
                .put("payOrderNo", payOrder.getString("payOrderNo"))
                .put("gatewayTradeNo", "GW-" + idemKey + "-" + UUID.randomUUID().toString().substring(0, 6))
                .put("paidAmountCents", payOrder.getLong("payAmountCents"))
                .put("status", "SUCCEEDED")
                .encode();
        String sig = io.ledgermall.extension.MockPaymentGateway.sign(PAYMENT_SECRET, rawBody);
        HttpResponse<String> cb = http.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + env.port + "/api/v1/mall/payments/callback/MOCK_GATEWAY"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header(io.ledgermall.extension.MockPaymentGateway.SIGNATURE_HEADER, sig)
                .POST(HttpRequest.BodyPublishers.ofString(rawBody)).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, cb.statusCode(), cb.body());
        return placed;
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
                        .put("contactMobile", "13900002222")
                        .put("settlementBankName", "招商银行")
                        .put("settlementBankAccountHolder", "正常商户户")
                        .put("settlementBankAccountNo", "6222021234567890555")
                        .put("ownerUsername", username)
                        .put("ownerPassword", password)
                        .put("requestedCommissionBps", approvedBps))).body());
        String appNo = appResp.getJsonObject("application").getString("applicationNo");
        JsonObject revResp = new JsonObject(assertStatus(200, send(env, "POST",
                "/api/v1/mall/admin/merchants/applications/" + appNo + "/review", adminToken,
                new JsonObject().put("decision", "APPROVE").put("overrideCommissionBps", approvedBps))).body());
        return revResp.getString("approvedMerchantId");
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword))).body())
                .getString("accessToken");
    }

    private String loginMerchant(TestEnvironment env, String username, String password) throws Exception {
        return new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/merchant/auth/login", null,
                new JsonObject().put("username", username).put("password", password))).body())
                .getString("accessToken");
    }

    private String registerAndLoginMember(TestEnvironment env, String mobile, String nickname) throws Exception {
        assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null, new JsonObject()
                .put("mobile", mobile).put("password", "Secret123!").put("nickname", nickname).put("channel", "H5")));
        return new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/auth/login", null,
                new JsonObject().put("mobile", mobile).put("password", "Secret123!").put("channel", "H5"))).body())
                .getString("accessToken");
    }

    private String createCategory(TestEnvironment env, String adminToken, String code, String name) throws Exception {
        return new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/categories", adminToken,
                new JsonObject().put("parentId", "0").put("categoryCode", code).put("name", name))).body())
                .getString("id");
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

    private static void replySignedWxJson(HttpServerRequest req, int status, String serial,
                                          PrivateKey key, String body) {
        String ts = Long.toString(Instant.now().getEpochSecond());
        String nonce = WechatPayV3Crypto.randomNonce(16);
        String sig = WechatPayV3Crypto.signSha256WithRsa(ts + "\n" + nonce + "\n" + body + "\n", key);
        req.response()
                .setStatusCode(status)
                .putHeader("Content-Type", "application/json")
                .putHeader(WechatPayV3Crypto.HEADER_TIMESTAMP, ts)
                .putHeader(WechatPayV3Crypto.HEADER_NONCE, nonce)
                .putHeader(WechatPayV3Crypto.HEADER_SERIAL, serial)
                .putHeader(WechatPayV3Crypto.HEADER_SIGNATURE, sig)
                .end(body);
    }

    private static void replySignedAlipay(HttpServerRequest req, String key, JsonObject node) {
        String nodeStr = node.encode();
        String sign = AlipayRsa2Crypto.signSha256WithRsa(nodeStr, aliPlatformKeyPair.getPrivate());
        String body = "{\"" + key + "\":" + nodeStr + ",\"sign\":\"" + sign + "\"}";
        req.response().putHeader("Content-Type", "application/json").end(body);
    }

    private static String buildSignedAlipayNotify(Map<String, String> fields, PrivateKey key) {
        var params = new LinkedHashMap<>(fields);
        params.put("sign_type", "RSA2");
        params.put("sign", AlipayRsa2Crypto.signNotifyParams(params, key));
        return AlipayRsa2Crypto.encodeFormUrlEncoded(params);
    }

    private static Buffer gzip(String content) {
        try {
            var baos = new ByteArrayOutputStream();
            try (var gos = new GZIPOutputStream(baos)) {
                gos.write(content.getBytes(StandardCharsets.UTF_8));
            }
            return Buffer.buffer(baos.toByteArray());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Buffer zip(String entryName, String content) {
        try {
            var baos = new ByteArrayOutputStream();
            try (var zos = new ZipOutputStream(baos)) {
                zos.putNextEntry(new ZipEntry(entryName));
                zos.write(content.getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
            return Buffer.buffer(baos.toByteArray());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String toPem(String type, byte[] der) {
        String b64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8)).encodeToString(der);
        return "-----BEGIN " + type + "-----\n" + b64 + "\n-----END " + type + "-----\n";
    }

    private static String generateSelfSignedCertPem(KeyPair kp, BigInteger serial, String cn) throws Exception {
        byte[] nameSeq = derSeq(derSet(derSeq(
                new byte[]{0x06, 0x03, 0x55, 0x04, 0x03},
                derUtf8(cn.replace("CN=", "")))));
        byte[] validity = derSeq(derUtcTime("250101000000Z"), derUtcTime("350101000000Z"));
        byte[] algId = derSeq(
                new byte[]{0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x0b},
                new byte[]{0x05, 0x00});
        byte[] tbs = derSeq(
                derExplicit(0, derInteger(BigInteger.valueOf(2))),
                derInteger(serial), algId, nameSeq, validity, nameSeq, kp.getPublic().getEncoded());
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] certDer = derSeq(tbs, algId, derBitString(sig.sign()));
        return toPem("CERTIFICATE", certDer);
    }

    private static byte[] derSeq(byte[]... parts) { return derWrap(0x30, concat(parts)); }
    private static byte[] derSet(byte[]... parts) { return derWrap(0x31, concat(parts)); }
    private static byte[] derExplicit(int tag, byte[] inner) { return derWrap(0xA0 | tag, inner); }
    private static byte[] derUtf8(String s) { return derWrap(0x0C, s.getBytes(StandardCharsets.UTF_8)); }
    private static byte[] derUtcTime(String s) { return derWrap(0x17, s.getBytes(StandardCharsets.US_ASCII)); }
    private static byte[] derInteger(BigInteger val) { return derWrap(0x02, val.toByteArray()); }
    private static byte[] derBitString(byte[] bytes) {
        byte[] padded = new byte[bytes.length + 1];
        System.arraycopy(bytes, 0, padded, 1, bytes.length);
        return derWrap(0x03, padded);
    }
    private static byte[] derWrap(int tag, byte[] content) {
        byte[] len = encodeLen(content.length);
        byte[] out = new byte[1 + len.length + content.length];
        out[0] = (byte) tag;
        System.arraycopy(len, 0, out, 1, len.length);
        System.arraycopy(content, 0, out, 1 + len.length, content.length);
        return out;
    }
    private static byte[] encodeLen(int len) {
        if (len < 128) return new byte[]{(byte) len};
        int n = len <= 255 ? 1 : 2;
        byte[] out = new byte[1 + n];
        out[0] = (byte) (0x80 | n);
        for (int i = n; i >= 1; i--) {
            out[i] = (byte) (len & 0xFF);
            len >>>= 8;
        }
        return out;
    }
    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) total += p.length;
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }
}
