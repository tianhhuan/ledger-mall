package io.ledgermall.channels;

import io.ledgermall.channels.ChannelTransferOutcome.Status;
import io.ledgermall.channels.PaymentChannelConfigLoader.AlipayConfig;
import io.ledgermall.channels.PaymentChannelConfigLoader.WechatPayConfig;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.PaymentGateway.CallbackPaymentStatus;
import io.ledgermall.core.spi.PaymentGateway.CreatePaymentRequest;
import io.ledgermall.core.spi.PaymentGateway.GatewayBillRequest;
import io.ledgermall.core.spi.PaymentGateway.GatewayCloseRequest;
import io.ledgermall.core.spi.PaymentGateway.GatewayOrderQueryRequest;
import io.ledgermall.core.spi.PaymentGateway.GatewayRefundQueryRequest;
import io.ledgermall.core.spi.PaymentGateway.GatewayRefundRequest;
import io.ledgermall.core.spi.PaymentGateway.GatewayStatus;
import io.ledgermall.core.spi.PaymentGateway.RawPaymentCallback;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServer;
import io.vertx.core.json.JsonObject;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class PaymentChannelsProtocolTest {
    private static final MallScope SCOPE = MallScope.system(MallScope.DEFAULT_TENANT);
    private static final byte[] API_V3_KEY = "0123456789ABCDEF0123456789ABCDEF".getBytes(StandardCharsets.UTF_8);

    private static Vertx vertx;
    private static KeyPair mchKeyPair;
    private static KeyPair wxPubKeyPair;
    private static KeyPair wxCertKeyPair;
    private static String wxCertPem;
    private static String wxCertSerial;
    private static KeyPair aliMchKeyPair;
    private static KeyPair aliPlatformKeyPair;

    @BeforeAll
    static void initKeys() throws Exception {
        vertx = Vertx.vertx();
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        mchKeyPair = kpg.generateKeyPair();
        wxPubKeyPair = kpg.generateKeyPair();
        wxCertKeyPair = kpg.generateKeyPair();
        wxCertSerial = "4A3B2C1D0099";
        wxCertPem = generateSelfSignedCertPem(wxCertKeyPair, new BigInteger(wxCertSerial, 16), "CN=WeChatPlatformTest");
        aliMchKeyPair = kpg.generateKeyPair();
        aliPlatformKeyPair = kpg.generateKeyPair();
    }

    @AfterAll
    static void shutdown() throws Exception {
        if (vertx != null) {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void pemLoaderAndDualTrackConfigWorkWithReadOnlyFiles(@TempDir Path tempDir) throws Exception {
        Path mchPriv = tempDir.resolve("mch_key.pem");
        Path wxPub = tempDir.resolve("wx_pub.pem");
        Path certDir = tempDir.resolve("certs");
        Files.createDirectories(certDir);
        Files.writeString(mchPriv, toPem("PRIVATE KEY", mchKeyPair.getPrivate().getEncoded()));
        Files.writeString(wxPub, toPem("PUBLIC KEY", wxPubKeyPair.getPublic().getEncoded()));
        Files.writeString(certDir.resolve("platform.pem"), wxCertPem);

        Map<String, String> env = Map.of(
                "APP_MODULE_MALL_WECHAT_MCH_ID", "1900001099",
                "APP_MODULE_MALL_WECHAT_APP_ID", "wx1234567890abcdef",
                "APP_MODULE_MALL_WECHAT_MCH_SERIAL_NO", "MCHSERIAL001",
                "APP_MODULE_MALL_WECHAT_MCH_PRIVATE_KEY_PATH", mchPriv.toString(),
                "APP_MODULE_MALL_WECHAT_API_V3_KEY", new String(API_V3_KEY, StandardCharsets.UTF_8),
                "APP_MODULE_MALL_WECHAT_PUBLIC_KEY_ID", "PUB_KEY_ID_0100001",
                "APP_MODULE_MALL_WECHAT_PUBLIC_KEY_PATH", wxPub.toString(),
                "APP_MODULE_MALL_WECHAT_PLATFORM_CERTS_DIR", certDir.toString());

        WechatPayConfig cfg = PaymentChannelConfigLoader.loadWechatConfig(env::get);
        assertTrue(cfg.isConfigured());
        assertEquals("PUB_KEY_ID_AND_CERT_DUAL_TRACK", cfg.credentialMode());
        assertEquals(wxPubKeyPair.getPublic(),
                WechatPayV3Crypto.resolveVerificationKey("PUB_KEY_ID_0100001", cfg));
        assertEquals(wxCertKeyPair.getPublic(),
                WechatPayV3Crypto.resolveVerificationKey(wxCertSerial, cfg));
        X509Certificate parsed = PemKeyLoader.loadCertificateFromPem(wxCertPem);
        assertEquals(wxCertSerial, PemKeyLoader.certificateSerialHex(parsed));
    }

    @Test
    void wechatV3VerifySignatureRejectsStaleOrInvalidTimestamps(@TempDir Path tempDir) throws Exception {
        Path mchPriv = tempDir.resolve("mch_key_ts.pem");
        Path wxPub = tempDir.resolve("wx_pub_ts.pem");
        Files.writeString(mchPriv, toPem("PRIVATE KEY", mchKeyPair.getPrivate().getEncoded()));
        Files.writeString(wxPub, toPem("PUBLIC KEY", wxPubKeyPair.getPublic().getEncoded()));

        Map<String, String> env = Map.of(
                "APP_MODULE_MALL_WECHAT_MCH_ID", "1900001099",
                "APP_MODULE_MALL_WECHAT_APP_ID", "wx1234567890abcdef",
                "APP_MODULE_MALL_WECHAT_MCH_SERIAL_NO", "MCHSERIAL001",
                "APP_MODULE_MALL_WECHAT_MCH_PRIVATE_KEY_PATH", mchPriv.toString(),
                "APP_MODULE_MALL_WECHAT_API_V3_KEY", new String(API_V3_KEY, StandardCharsets.UTF_8),
                "APP_MODULE_MALL_WECHAT_PUBLIC_KEY_ID", "PUB_KEY_ID_TS",
                "APP_MODULE_MALL_WECHAT_PUBLIC_KEY_PATH", wxPub.toString());
        WechatPayConfig cfg = PaymentChannelConfigLoader.loadWechatConfig(env::get);

        Instant now = Instant.ofEpochSecond(1_750_000_000L);
        String body = "{\"id\":\"evt_ts\"}";
        String nonce = "nonce-ts-1";

        String freshTs = Long.toString(now.getEpochSecond() - 60);
        String freshSig = WechatPayV3Crypto.signSha256WithRsa(
                freshTs + "\n" + nonce + "\n" + body + "\n", wxPubKeyPair.getPrivate());
        assertTrue(WechatPayV3Crypto.verifySignature(Map.of(
                WechatPayV3Crypto.HEADER_TIMESTAMP, freshTs,
                WechatPayV3Crypto.HEADER_NONCE, nonce,
                WechatPayV3Crypto.HEADER_SIGNATURE, freshSig,
                WechatPayV3Crypto.HEADER_SERIAL, "PUB_KEY_ID_TS"), body, cfg, now));

        String staleTs = Long.toString(now.getEpochSecond() - 301);
        String staleSig = WechatPayV3Crypto.signSha256WithRsa(
                staleTs + "\n" + nonce + "\n" + body + "\n", wxPubKeyPair.getPrivate());
        assertFalse(WechatPayV3Crypto.verifySignature(Map.of(
                WechatPayV3Crypto.HEADER_TIMESTAMP, staleTs,
                WechatPayV3Crypto.HEADER_NONCE, nonce,
                WechatPayV3Crypto.HEADER_SIGNATURE, staleSig,
                WechatPayV3Crypto.HEADER_SERIAL, "PUB_KEY_ID_TS"), body, cfg, now));

        assertFalse(WechatPayV3Crypto.verifySignature(Map.of(
                WechatPayV3Crypto.HEADER_TIMESTAMP, "not-a-timestamp",
                WechatPayV3Crypto.HEADER_NONCE, nonce,
                WechatPayV3Crypto.HEADER_SIGNATURE, freshSig,
                WechatPayV3Crypto.HEADER_SERIAL, "PUB_KEY_ID_TS"), body, cfg, now));
    }

    @Test
    void wechatV3FullProtocolFlowWithDualTrackVerificationGcmAndBill() throws Exception {
        AtomicInteger refundMode = new AtomicInteger(0); // 0=PROCESSING, 1=500 UNKNOWN, 2=400 FAILED
        HttpServer mockServer = vertx.createHttpServer().requestHandler(req -> req.bodyHandler(buf -> {
            String auth = req.getHeader("Authorization");
            assertNotNull(auth);
            assertTrue(auth.startsWith("WECHATPAY2-SHA256-RSA2048 "));
            String pathWithQuery = req.uri();
            if ("/v3/pay/transactions/native".equals(req.path())) {
                replySignedWxJson(req, 200, "PUB_KEY_ID_0100001", wxPubKeyPair.getPrivate(),
                        new JsonObject().put("code_url", "weixin://wxpay/bizpayurl?pr=testNative").encode());
            } else if ("/v3/pay/transactions/h5".equals(req.path())) {
                replySignedWxJson(req, 200, wxCertSerial, wxCertKeyPair.getPrivate(),
                        new JsonObject().put("h5_url", "https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb").encode());
            } else if ("/v3/pay/transactions/jsapi".equals(req.path())) {
                JsonObject body = buf.toJsonObject();
                assertEquals("oOpenIdTest123", body.getJsonObject("payer").getString("openid"));
                replySignedWxJson(req, 200, "PUB_KEY_ID_0100001", wxPubKeyPair.getPrivate(),
                        new JsonObject().put("prepay_id", "wx_prepay_123").encode());
            } else if (pathWithQuery.startsWith("/v3/pay/transactions/out-trade-no/PAY-WX-1")
                    && req.method().name().equals("GET")) {
                replySignedWxJson(req, 200, "PUB_KEY_ID_0100001", wxPubKeyPair.getPrivate(),
                        new JsonObject()
                                .put("out_trade_no", "PAY-WX-1")
                                .put("transaction_id", "4200000001")
                                .put("trade_state", "SUCCESS")
                                .put("amount", new JsonObject().put("total", 2500).put("currency", "CNY"))
                                .encode());
            } else if ("/v3/pay/transactions/out-trade-no/PAY-WX-1/close".equals(req.path())) {
                req.response().setStatusCode(204).end();
            } else if ("/v3/refund/domestic/refunds".equals(req.path())) {
                int mode = refundMode.get();
                if (mode == 1) {
                    req.response().setStatusCode(503).end("{\"code\":\"SYSTEM_ERROR\"}");
                } else if (mode == 2) {
                    req.response().setStatusCode(400).end("{\"code\":\"INVALID_REQUEST\",\"message\":\"bad\"}");
                } else {
                    replySignedWxJson(req, 200, "PUB_KEY_ID_0100001", wxPubKeyPair.getPrivate(),
                            new JsonObject().put("refund_id", "5030001").put("status", "PROCESSING").encode());
                }
            } else if ("/v3/refund/domestic/refunds/RFAS-1".equals(req.path())) {
                replySignedWxJson(req, 200, wxCertSerial, wxCertKeyPair.getPrivate(),
                        new JsonObject()
                                .put("refund_id", "5030001")
                                .put("out_refund_no", "RFAS-1")
                                .put("status", "SUCCESS")
                                .put("success_time", "2026-12-06T12:00:00Z")
                                .encode());
            } else if (req.path().equals("/v3/bill/tradebill")) {
                String dlUrl = "http://127.0.0.1:" + req.connection().localAddress().port() + "/bill/wx.csv.gz";
                replySignedWxJson(req, 200, "PUB_KEY_ID_0100001", wxPubKeyPair.getPrivate(),
                        new JsonObject().put("download_url", dlUrl).put("hash_value", "abc").encode());
            } else if (req.path().equals("/bill/wx.csv.gz")) {
                String csv = "交易时间,公众账号ID,商户号,特约商户号,设备号,微信订单号,商户订单号,用户标识,交易类型,交易状态,付款银行,货币种类,应结订单金额,代金券金额,微信退款单号,商户退款单号,退款金额,充值券退款金额,退款类型,退款状态,商品名称,商户数据包,手续费,费率\n"
                        + "`2026-12-06 10:00:00,`wx1,`mch1,`0,`,`4200000001,`PAY-WX-1,`o1,`NATIVE,`SUCCESS,`CFT,`CNY,`25.00,`0.00,`0,`0,`0.00,`0.00,`,`,`Order1,`,`0.15,`0.60%\n"
                        + "`2026-12-06 11:00:00,`wx1,`mch1,`0,`,`4200000001,`PAY-WX-1,`o1,`NATIVE,`REFUND,`CFT,`CNY,`0.00,`0.00,`5030001,`RFAS-1,`10.00,`0.00,`ORIGINAL,`SUCCESS,`Order1,`,`-0.06,`0.60%\n"
                        + "总交易单数,应结订单总金额,申请退款总金额,充值券退款总金额,手续费总金额,订单总金额,申请退款总金额\n"
                        + "`2,`25.00,`10.00,`0.00,`0.09,`25.00,`10.00\n";
                req.response().putHeader("Content-Type", "application/octet-stream").end(gzip(csv));
            } else {
                req.response().setStatusCode(404).end();
            }
        }));
        int port = mockServer.listen(0, "127.0.0.1").toCompletionStage().toCompletableFuture()
                .get(5, TimeUnit.SECONDS).actualPort();

        try {
            var config = new WechatPayConfig(
                    "1900001099", "wx1234567890abcdef", "MCHSERIAL001", mchKeyPair.getPrivate(), API_V3_KEY,
                    "PUB_KEY_ID_0100001", wxPubKeyPair.getPublic(),
                    Map.of(wxCertSerial, wxCertKeyPair.getPublic()),
                    "http://localhost/api/v1/mall/webhooks/wechat/pay",
                    "http://localhost/api/v1/mall/webhooks/wechat/refund",
                    "http://localhost/api/v1/mall/webhooks/wechat/transfer",
                    "1005",
                    "http://127.0.0.1:" + port);
            var gw = new WechatPayV3Gateway(vertx, config);

            // 1. NATIVE + H5 + JSAPI
            var nat = gw.createPayment(SCOPE, new CreatePaymentRequest(
                    "PAY-WX-1", 2500L, "CNY", "Test", Instant.now().plusSeconds(600),
                    "NATIVE", null, null, null)).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals("weixin://wxpay/bizpayurl?pr=testNative", nat.payUrl());

            var h5 = gw.createPayment(SCOPE, new CreatePaymentRequest(
                    "PAY-WX-1", 2500L, "CNY", "Test", Instant.now().plusSeconds(600),
                    "H5", null, "1.2.3.4", null)).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(h5.payUrl().contains("checkmweb"));

            var jsapi = gw.createPayment(SCOPE, new CreatePaymentRequest(
                    "PAY-WX-1", 2500L, "CNY", "Test", Instant.now().plusSeconds(600),
                    "JSAPI", "oOpenIdTest123", null, null)).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals("wx1234567890abcdef", jsapi.extraParams().get("appId"));
            assertNotNull(jsapi.extraParams().get("timeStamp"));
            assertNotNull(jsapi.extraParams().get("nonceStr"));
            assertEquals("prepay_id=wx_prepay_123", jsapi.extraParams().get("package"));
            assertEquals("RSA", jsapi.extraParams().get("signType"));
            assertNotNull(jsapi.extraParams().get("paySign"));
            String signMsg = jsapi.extraParams().get("appId") + "\n" + jsapi.extraParams().get("timeStamp")
                    + "\n" + jsapi.extraParams().get("nonceStr") + "\n" + jsapi.extraParams().get("package") + "\n";
            assertTrue(WechatPayV3Crypto.verifySha256WithRsa(
                    signMsg, (String) jsapi.extraParams().get("paySign"), mchKeyPair.getPublic()));

            // 2. Callback decryption with PUB_KEY_ID_ AND fallback platform cert serial!
            String plainPay = new JsonObject()
                    .put("out_trade_no", "PAY-WX-1")
                    .put("transaction_id", "4200000001")
                    .put("trade_state", "SUCCESS")
                    .put("success_time", "2026-12-06T10:00:00Z")
                    .put("amount", new JsonObject().put("total", 2500).put("currency", "CNY"))
                    .encode();
            RawPaymentCallback cbPub = buildWxWebhookEnvelope(
                    "EVT-PAY-1", "transaction", plainPay, "PUB_KEY_ID_0100001", wxPubKeyPair.getPrivate());
            var verifiedPay = gw.verifyAndParseCallback(SCOPE, cbPub)
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(CallbackPaymentStatus.SUCCEEDED, verifiedPay.status());
            assertEquals(2500L, verifiedPay.paidAmountCents());

            RawPaymentCallback cbCert = buildWxWebhookEnvelope(
                    "EVT-PAY-2", "transaction", plainPay, wxCertSerial, wxCertKeyPair.getPrivate());
            var verifiedPayCert = gw.verifyAndParseCallback(SCOPE, cbCert)
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals("4200000001", verifiedPayCert.gatewayTradeNo());

            // 3. Query / Close / 4-State Refunds / Refund Callback
            var qOrd = gw.queryOrder(SCOPE, new GatewayOrderQueryRequest("PAY-WX-1", null))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(CallbackPaymentStatus.SUCCEEDED, qOrd.status());
            assertTrue(gw.closeOrder(SCOPE, new GatewayCloseRequest("PAY-WX-1", null))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS).closed());

            refundMode.set(0);
            var rPending = gw.refund(SCOPE, new GatewayRefundRequest(
                    "PAY-WX-1", "4200000001", "RFAS-1", "AS-1", 1000L, 2500L, "Reason"))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(GatewayStatus.PENDING, rPending.status());

            refundMode.set(1);
            var rUnknown = gw.refund(SCOPE, new GatewayRefundRequest(
                    "PAY-WX-1", "4200000001", "RFAS-1", "AS-1", 1000L, 2500L, "Reason"))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(GatewayStatus.UNKNOWN, rUnknown.status());

            refundMode.set(2);
            var rFailed = gw.refund(SCOPE, new GatewayRefundRequest(
                    "PAY-WX-1", "4200000001", "RFAS-1", "AS-1", 1000L, 2500L, "Reason"))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(GatewayStatus.FAILED, rFailed.status());

            var rQuery = gw.queryRefund(SCOPE, new GatewayRefundQueryRequest(
                    "PAY-WX-1", "4200000001", "RFAS-1", "AS-1", "5030001"))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(GatewayStatus.SUCCEEDED, rQuery.status());

            String plainRefund = new JsonObject()
                    .put("out_trade_no", "PAY-WX-1")
                    .put("out_refund_no", "RFAS-1")
                    .put("refund_id", "5030001")
                    .put("refund_status", "SUCCESS")
                    .put("amount", new JsonObject().put("refund", 1000).put("currency", "CNY"))
                    .encode();
            var verifiedRf = gw.verifyAndParseRefundCallback(SCOPE, buildWxWebhookEnvelope(
                    "EVT-RF-1", "refund", plainRefund, "PUB_KEY_ID_0100001", wxPubKeyPair.getPrivate()))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(GatewayStatus.SUCCEEDED, verifiedRf.status());
            assertEquals(1000L, verifiedRf.refundAmountCents());

            // 4. GZIP CSV Bill Download
            var bill = gw.downloadBill(SCOPE, new GatewayBillRequest("2026-12-06", "ALL"))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(2, bill.items().size());
            assertEquals(2500L, bill.items().get(0).amountCents());
            assertEquals(15L, bill.items().get(0).feeCents());
            assertEquals("REFUND", bill.items().get(1).tradeType());
            assertEquals(1000L, bill.items().get(1).amountCents());
            assertEquals(6L, bill.items().get(1).feeCents());
        } finally {
            mockServer.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void alipayRsa2ProtocolFlowEnforcesRsaCheckV1BeforeRefundFeeAndSupportsPartialRefund() throws Exception {
        AtomicInteger refundMode = new AtomicInteger(0);
        HttpServer mockServer = vertx.createHttpServer().requestHandler(req -> req.bodyHandler(buf -> {
            if (req.path().equals("/gateway.do")) {
                Map<String, String> params = AlipayRsa2Crypto.parseFormUrlEncoded(buf.toString());
                if (!AlipayRsa2Crypto.verifyRequestSignature(params, aliMchKeyPair.getPublic())) {
                    req.response().setStatusCode(400).end("invalid request signature");
                    return;
                }
                String method = params.get("method");
                JsonObject biz = new JsonObject(params.get("biz_content"));
                if ("alipay.trade.precreate".equals(method)) {
                    replySignedAlipay(req, "alipay_trade_precreate_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success")
                            .put("out_trade_no", biz.getString("out_trade_no"))
                            .put("qr_code", "https://qr.alipay.com/bax0001"));
                } else if ("alipay.trade.refund".equals(method)) {
                    assertNotNull(biz.getString("out_request_no"));
                    assertFalse(biz.getString("out_request_no").isBlank());
                    if (refundMode.get() == 1) {
                        req.response().setStatusCode(500).end("upstream error");
                    } else if (refundMode.get() == 2) {
                        replySignedAlipay(req, "alipay_trade_refund_response", new JsonObject()
                                .put("code", "40004").put("msg", "Business Failed")
                                .put("sub_code", "ACQ.TRADE_HAS_FINISHED").put("sub_msg", "exceeded"));
                    } else {
                        replySignedAlipay(req, "alipay_trade_refund_response", new JsonObject()
                                .put("code", "10000").put("msg", "Success")
                                .put("trade_no", "2026120622001")
                                .put("fund_change", "Y")
                                .put("refund_fee", biz.getString("refund_amount")));
                    }
                } else if ("alipay.trade.fastpay.refund.query".equals(method)) {
                    replySignedAlipay(req, "alipay_trade_fastpay_refund_query_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success")
                            .put("trade_no", "2026120622001")
                            .put("out_request_no", biz.getString("out_request_no"))
                            .put("refund_status", "REFUND_SUCCESS")
                            .put("refund_amount", "5.00"));
                } else if ("alipay.trade.query".equals(method)) {
                    replySignedAlipay(req, "alipay_trade_query_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success")
                            .put("trade_no", "2026120622001")
                            .put("trade_status", "TRADE_SUCCESS")
                            .put("total_amount", "30.00"));
                } else if ("alipay.trade.close".equals(method)) {
                    replySignedAlipay(req, "alipay_trade_close_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success"));
                } else if ("alipay.data.dataservice.bill.downloadurl.query".equals(method)) {
                    String dlUrl = "http://127.0.0.1:" + req.connection().localAddress().port() + "/bill/ali.zip";
                    replySignedAlipay(req, "alipay_data_dataservice_bill_downloadurl_query_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success").put("bill_download_url", dlUrl));
                }
            } else if (req.path().equals("/bill/ali.zip")) {
                String csv = "#-----------------------------------------\n"
                        + "支付宝交易号,商户订单号,业务类型,商品名称,创建时间,完成时间,门店编号,门店名称,操作员,终端号,对方账户,订单金额（元）,商家实收（元）,支付宝红包（元）,集分宝（元）,支付宝优惠（元）,商家优惠（元）,券核销金额（元）,券名称,商家红包消费金额（元）,卡消费金额（元）,退款批次号/请求号,服务费（元）,分润（元）,备注\n"
                        + "2026120622001,PAY-ALI-1,交易,Test,2026-12-06 10:00:00,2026-12-06 10:00:05,,,,,,30.00,30.00,,,,,,,,,,0.18,,\n"
                        + "2026120622001,PAY-ALI-1,退款,Test,2026-12-06 11:00:00,2026-12-06 11:00:05,,,,,,10.00,10.00,,,,,,,,,AS-ALI-1,-0.06,,\n";
                req.response().putHeader("Content-Type", "application/zip").end(zip("2088_业务明细.csv", csv));
            } else {
                req.response().setStatusCode(404).end();
            }
        }));
        int port = mockServer.listen(0, "127.0.0.1").toCompletionStage().toCompletableFuture()
                .get(5, TimeUnit.SECONDS).actualPort();

        try {
            var config = new AlipayConfig(
                    "2021000000000001", aliMchKeyPair.getPrivate(), aliPlatformKeyPair.getPublic(),
                    "http://localhost/api/v1/mall/webhooks/alipay",
                    "http://localhost/pay/PAY-ALI-1",
                    "http://127.0.0.1:" + port + "/gateway.do");
            var gw = new AlipayRsa2Gateway(vertx, config);

            var pc = gw.createPayment(SCOPE, new CreatePaymentRequest(
                    "PAY-ALI-1", 3000L, "CNY", "Test PC", Instant.now().plusSeconds(600),
                    "PC", null, null, null)).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(pc.payUrl().contains("alipay.trade.page.pay"));
            assertTrue(((String) pc.extraParams().get("formHtml")).contains("<form"));

            var wap = gw.createPayment(SCOPE, new CreatePaymentRequest(
                    "PAY-ALI-1", 3000L, "CNY", "Test WAP", Instant.now().plusSeconds(600),
                    "WAP", null, null, "http://localhost/pay/PAY-ALI-1")).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals("WAP", wap.extraParams().get("tradeType"));
            assertTrue(wap.payUrl().contains("alipay.trade.wap.pay"));
            assertTrue(wap.payUrl().contains("QUICK_WAP_WAY"));
            assertTrue(((String) wap.extraParams().get("formHtml")).contains("alipay.trade.wap.pay"));

            var qr = gw.createPayment(SCOPE, new CreatePaymentRequest(
                    "PAY-ALI-1", 3000L, "CNY", "Test QR", Instant.now().plusSeconds(600),
                    "QR", null, null, null)).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals("https://qr.alipay.com/bax0001", qr.payUrl());

            // Valid payment callback
            String payForm = buildSignedAlipayNotify(Map.of(
                    "notify_id", "NOTIFY-1",
                    "app_id", "2021000000000001",
                    "out_trade_no", "PAY-ALI-1",
                    "trade_no", "2026120622001",
                    "trade_status", "TRADE_SUCCESS",
                    "total_amount", "30.00"), aliPlatformKeyPair.getPrivate());
            var verifiedPay = gw.verifyAndParseCallback(SCOPE, new RawPaymentCallback(payForm, null, Map.of()))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(CallbackPaymentStatus.SUCCEEDED, verifiedPay.status());
            assertEquals(3000L, verifiedPay.paidAmountCents());

            // Tampered refund_fee callback MUST fail rsaCheckV1 BEFORE processing refund_fee!
            String validRefundForm = buildSignedAlipayNotify(Map.of(
                    "notify_id", "NOTIFY-RF-1",
                    "app_id", "2021000000000001",
                    "out_trade_no", "PAY-ALI-1",
                    "out_biz_no", "AS-ALI-1",
                    "trade_no", "2026120622001",
                    "trade_status", "TRADE_SUCCESS",
                    "refund_fee", "10.00"), aliPlatformKeyPair.getPrivate());
            String tamperedRefundForm = validRefundForm.replace("refund_fee=10.00", "refund_fee=9999.00");
            var sigErr = assertThrows(Exception.class, () ->
                    gw.verifyAndParseRefundCallback(SCOPE, new RawPaymentCallback(tamperedRefundForm, null, Map.of()))
                            .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertInstanceOf(MallException.class, sigErr.getCause());
            assertEquals(MallErrorCode.PAYMENT_SIGNATURE_INVALID, ((MallException) sigErr.getCause()).code());

            var verifiedRf = gw.verifyAndParseRefundCallback(
                            SCOPE, new RawPaymentCallback(validRefundForm, null, Map.of()))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals("AS-ALI-1", verifiedRf.afterSaleNo());
            assertEquals(1000L, verifiedRf.refundAmountCents());

            // Refund with out_request_no = afterSaleNo
            refundMode.set(0);
            var rOk = gw.refund(SCOPE, new GatewayRefundRequest(
                    "PAY-ALI-1", "2026120622001", "RFAS-ALI-1", "AS-ALI-1", 1000L, 3000L, "Reason"))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(GatewayStatus.SUCCEEDED, rOk.status());

            refundMode.set(1);
            var rUnknown = gw.refund(SCOPE, new GatewayRefundRequest(
                    "PAY-ALI-1", "2026120622001", "RFAS-ALI-2", "AS-ALI-2", 500L, 3000L, "Reason"))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(GatewayStatus.UNKNOWN, rUnknown.status());

            refundMode.set(2);
            var rFail = gw.refund(SCOPE, new GatewayRefundRequest(
                    "PAY-ALI-1", "2026120622001", "RFAS-ALI-2", "AS-ALI-2", 500L, 3000L, "Reason"))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(GatewayStatus.FAILED, rFail.status());

            var rQuery = gw.queryRefund(SCOPE, new GatewayRefundQueryRequest(
                    "PAY-ALI-1", "2026120622001", "RFAS-ALI-2", "AS-ALI-2", null))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(GatewayStatus.SUCCEEDED, rQuery.status());

            // ZIP bill download
            var bill = gw.downloadBill(SCOPE, new GatewayBillRequest("2026-12-06", "ALL"))
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(2, bill.items().size());
            assertEquals(18L, bill.items().get(0).feeCents());
            assertEquals("AS-ALI-1", bill.items().get(1).bizNo());
            assertEquals(6L, bill.items().get(1).feeCents());
        } finally {
            mockServer.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void wechatAndAlipayTransferClientsSupportWaitConfirmUnknownAndQueryConvergence() throws Exception {
        AtomicInteger wxMode = new AtomicInteger(0);
        AtomicInteger aliMode = new AtomicInteger(0);
        HttpServer mockServer = vertx.createHttpServer().requestHandler(req -> req.bodyHandler(buf -> {
            if ("/v3/fund-app/mch-transfer/transfer-bills".equals(req.path())) {
                int m = wxMode.get();
                if (m == 0) {
                    req.response().putHeader("Content-Type", "application/json")
                            .end(new JsonObject().put("out_bill_no", "REQ-1")
                                    .put("transfer_bill_no", "WXTR-1")
                                    .put("state", "WAIT_USER_CONFIRM").encode());
                } else if (m == 1) {
                    req.response().setStatusCode(504).end("gateway timeout");
                } else {
                    req.response().putHeader("Content-Type", "application/json")
                            .end(new JsonObject().put("out_bill_no", "REQ-1")
                                    .put("transfer_bill_no", "WXTR-1")
                                    .put("state", "SUCCESS").encode());
                }
            } else if (req.path().startsWith("/v3/fund-app/mch-transfer/transfer-bills/out-bill-no/")) {
                req.response().putHeader("Content-Type", "application/json")
                        .end(new JsonObject().put("out_bill_no", "REQ-1")
                                .put("transfer_bill_no", "WXTR-1")
                                .put("state", "SUCCESS").encode());
            } else if (req.path().equals("/gateway.do")) {
                Map<String, String> params = AlipayRsa2Crypto.parseFormUrlEncoded(buf.toString());
                String method = params.get("method");
                if ("alipay.fund.trans.uni.transfer".equals(method)) {
                    if (aliMode.get() == 1) {
                        req.response().setStatusCode(502).end("bad gateway");
                    } else {
                        replySignedAlipay(req, "alipay_fund_trans_uni_transfer_response", new JsonObject()
                                .put("code", "10000").put("msg", "Success")
                                .put("order_id", "ALITR-1").put("status", "DEALING"));
                    }
                } else if ("alipay.fund.trans.common.query".equals(method)) {
                    replySignedAlipay(req, "alipay_fund_trans_common_query_response", new JsonObject()
                            .put("code", "10000").put("msg", "Success")
                            .put("order_id", "ALITR-1").put("status", "SUCCESS"));
                }
            } else {
                req.response().setStatusCode(404).end();
            }
        }));
        int port = mockServer.listen(0, "127.0.0.1").toCompletionStage().toCompletableFuture()
                .get(5, TimeUnit.SECONDS).actualPort();

        try {
            var wxConfig = new WechatPayConfig(
                    "1900001099", "wx1234567890abcdef", "MCHSERIAL001", mchKeyPair.getPrivate(), API_V3_KEY,
                    "PUB_KEY_ID_0100001", wxPubKeyPair.getPublic(), Map.of(),
                    null, null, null, "1005", "http://127.0.0.1:" + port);
            var wxTransfer = new WechatTransferClient(vertx, wxConfig);

            var waitRes = wxTransfer.transfer("REQ-1", 10000L, "oMerchantOpenId", "商户", "提现")
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(Status.PENDING, waitRes.status());
            assertEquals("WAIT_USER_CONFIRM", waitRes.subStatus());

            wxMode.set(1);
            var unknownRes = wxTransfer.transfer("REQ-2", 10000L, "oMerchantOpenId", "商户", "提现")
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(Status.UNKNOWN, unknownRes.status());

            var queryOk = wxTransfer.queryTransfer("REQ-1")
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(Status.SUCCEEDED, queryOk.status());

            var aliConfig = new AlipayConfig(
                    "2021000000000001", aliMchKeyPair.getPrivate(), aliPlatformKeyPair.getPublic(),
                    null, null, "http://127.0.0.1:" + port + "/gateway.do");
            var aliTransfer = new AlipayTransferClient(vertx, aliConfig);

            var aliDealing = aliTransfer.transfer("REQ-A1", 10000L, "mch@example.com", "ALIPAY_LOGON_ID", "商户", "提现")
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(Status.PENDING, aliDealing.status());

            aliMode.set(1);
            var aliUnknown = aliTransfer.transfer("REQ-A2", 10000L, "mch@example.com", "ALIPAY_LOGON_ID", "商户", "提现")
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(Status.UNKNOWN, aliUnknown.status());

            var aliQueryOk = aliTransfer.queryTransfer("REQ-A1")
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(Status.SUCCEEDED, aliQueryOk.status());
        } finally {
            mockServer.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    private static void replySignedWxJson(io.vertx.core.http.HttpServerRequest req, int statusCode,
                                          String serial, PrivateKey signingKey, String body) {
        String ts = Long.toString(Instant.now().getEpochSecond());
        String nonce = WechatPayV3Crypto.randomNonce(16);
        String msg = ts + "\n" + nonce + "\n" + body + "\n";
        String sig = WechatPayV3Crypto.signSha256WithRsa(msg, signingKey);
        req.response()
                .setStatusCode(statusCode)
                .putHeader("Content-Type", "application/json")
                .putHeader(WechatPayV3Crypto.HEADER_TIMESTAMP, ts)
                .putHeader(WechatPayV3Crypto.HEADER_NONCE, nonce)
                .putHeader(WechatPayV3Crypto.HEADER_SERIAL, serial)
                .putHeader(WechatPayV3Crypto.HEADER_SIGNATURE, sig)
                .end(body);
    }

    private static RawPaymentCallback buildWxWebhookEnvelope(String eventId, String resourceType,
                                                             String plaintext, String serial, PrivateKey signingKey) {
        String nonce = "nonce1234567";
        String aad = resourceType;
        String cipher = WechatPayV3Crypto.encryptAesGcm(API_V3_KEY, aad, nonce, plaintext);
        String body = new JsonObject()
                .put("id", eventId)
                .put("event_type", resourceType.toUpperCase() + ".SUCCESS")
                .put("resource", new JsonObject()
                        .put("algorithm", "AEAD_AES_256_GCM")
                        .put("associated_data", aad)
                        .put("nonce", nonce)
                        .put("ciphertext", cipher))
                .encode();
        String ts = Long.toString(Instant.now().getEpochSecond());
        String wxNonce = WechatPayV3Crypto.randomNonce(16);
        String sig = WechatPayV3Crypto.signSha256WithRsa(ts + "\n" + wxNonce + "\n" + body + "\n", signingKey);
        return new RawPaymentCallback(body, null, Map.of(
                WechatPayV3Crypto.HEADER_TIMESTAMP, ts,
                WechatPayV3Crypto.HEADER_NONCE, wxNonce,
                WechatPayV3Crypto.HEADER_SERIAL, serial,
                WechatPayV3Crypto.HEADER_SIGNATURE, sig));
    }

    private static void replySignedAlipay(io.vertx.core.http.HttpServerRequest req, String key, JsonObject node) {
        String nodeStr = node.encode();
        String sign = AlipayRsa2Crypto.signSha256WithRsa(nodeStr, aliPlatformKeyPair.getPrivate());
        String body = "{\"" + key + "\":" + nodeStr + ",\"sign\":\"" + sign + "\"}";
        req.response().putHeader("Content-Type", "application/json").end(body);
    }

    private static String buildSignedAlipayNotify(Map<String, String> fields, PrivateKey key) {
        var params = new LinkedHashMap<>(fields);
        params.put("sign_type", "RSA2");
        String sign = AlipayRsa2Crypto.signNotifyParams(params, key);
        params.put("sign", sign);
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

    /**
     * Minimal pure-JDK ASN.1 DER builder for self-signed X.509 v3 test certificate (zero BouncyCastle).
     */
    private static String generateSelfSignedCertPem(KeyPair kp, BigInteger serial, String cn) throws Exception {
        byte[] nameSeq = derSeq(derSet(derSeq(
                derOid(new byte[]{0x55, 0x04, 0x03}),
                derUtf8(cn.replace("CN=", "")))));
        byte[] validity = derSeq(
                derUtcTime("250101000000Z"),
                derUtcTime("350101000000Z"));
        byte[] algId = derSeq(
                derOid(new byte[]{0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x0b}),
                new byte[]{0x05, 0x00});
        byte[] tbs = derSeq(
                derExplicit(0, derInteger(BigInteger.valueOf(2))),
                derInteger(serial),
                algId,
                nameSeq,
                validity,
                nameSeq,
                kp.getPublic().getEncoded());
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] sigBytes = sig.sign();
        byte[] certDer = derSeq(tbs, algId, derBitString(sigBytes));
        return toPem("CERTIFICATE", certDer);
    }

    private static byte[] derSeq(byte[]... parts) { return derWrap(0x30, parts); }
    private static byte[] derSet(byte[]... parts) { return derWrap(0x31, parts); }
    private static byte[] derExplicit(int tag, byte[] inner) { return derWrap(0xA0 | tag, inner); }
    private static byte[] derOid(byte[] oidBytes) { return derTag(0x06, oidBytes); }
    private static byte[] derUtf8(String s) { return derTag(0x0C, s.getBytes(StandardCharsets.UTF_8)); }
    private static byte[] derUtcTime(String z) { return derTag(0x17, z.getBytes(StandardCharsets.US_ASCII)); }
    private static byte[] derInteger(BigInteger val) { return derTag(0x02, val.toByteArray()); }

    private static byte[] derBitString(byte[] bytes) {
        byte[] out = new byte[bytes.length + 1];
        out[0] = 0;
        System.arraycopy(bytes, 0, out, 1, bytes.length);
        return derTag(0x03, out);
    }

    private static byte[] derWrap(int tag, byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        byte[] joined = new byte[len];
        int off = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, joined, off, p.length);
            off += p.length;
        }
        return derTag(tag, joined);
    }

    private static byte[] derTag(int tag, byte[] content) {
        byte[] lenBytes;
        int len = content.length;
        if (len < 128) {
            lenBytes = new byte[]{(byte) len};
        } else if (len < 256) {
            lenBytes = new byte[]{(byte) 0x81, (byte) len};
        } else {
            lenBytes = new byte[]{(byte) 0x82, (byte) (len >> 8), (byte) len};
        }
        byte[] out = new byte[1 + lenBytes.length + len];
        out[0] = (byte) tag;
        System.arraycopy(lenBytes, 0, out, 1, lenBytes.length);
        System.arraycopy(content, 0, out, 1 + lenBytes.length, len);
        return out;
    }
}
