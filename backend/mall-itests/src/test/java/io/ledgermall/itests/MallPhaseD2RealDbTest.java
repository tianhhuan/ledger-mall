package io.ledgermall.itests;

import io.adminplatform.extension.ledger.LedgerAdminExtension;
import io.adminplatform.http.Contract;
import io.adminplatform.persistence.SchemaBaseline;
import io.adminplatform.testkit.TestEnvironment;
import io.ledgermall.b2c.MallB2cExtension;
import io.ledgermall.channels.WechatPayV3Crypto;
import io.ledgermall.extension.MallExtension;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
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
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.adminplatform.testkit.TestEnvironment.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Real MySQL 8.4 + Redis 7.4 (MYSQL_POOL_SIZE=2) end-to-end integration tests for Phase D2:
 * 1) WeChat MP OAuth2 authorize-url, code exchange, unbound bindTicket -> quick-bind (new member & existing mobile),
 *    repeat login, WeChat MiniApp code2Session, anti-duplication (409 CONFLICT), list/unbind bindings.
 * 2) WeChat JSAPI (auto-resolved openId from WECHAT_MP binding) & H5 order placement + signed webhook -> PAID.
 * 3) Alipay WAP order placement (alipay.trade.wap.pay / QUICK_WAP_WAY) + signed RSA2 callback -> PAID.
 */
final class MallPhaseD2RealDbTest {
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);
    private static final String PAYMENT_SECRET = "it-mall-d2-payment-hmac-secret-32b";
    private static final String API_V3_KEY_STR = "0123456789ABCDEF0123456789ABCDEF";
    private static final byte[] API_V3_KEY = API_V3_KEY_STR.getBytes(StandardCharsets.UTF_8);
    private static final String WX_PUB_KEY_ID = "PUB_KEY_ID_D2_0001";
    private static final String WX_CERT_SERIAL = "7C6B5A4D3E2F0099";

    private static final Contract CONTRACT_A = Contract.load(List.of(
            "META-INF/contracts/mall-core.json",
            "META-INF/contracts/mall-b2c.json"));
    private static final Map<String, Contract.Operation> OPS_A = CONTRACT_A.operations().stream()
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
        wxCertPem = generateSelfSignedCertPem(wxCertKeyPair, new BigInteger(WX_CERT_SERIAL, 16), "CN=WxD2Cert");
        aliMchKeyPair = kpg.generateKeyPair();
        aliPlatformKeyPair = kpg.generateKeyPair();
    }

    @Test
    void wechatOAuthLoginBindAndMobilePayJsapiH5WapClosedLoop(@TempDir Path tempDir) throws Exception {
        TestEnvironment.requireServices();
        Path coreMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-core");
        Path b2cMigrations = MallContractTest.repoRoot().resolve("db/migrations/modules/mall-b2c");
        Map<String, String> keyPaths = writePemKeys(tempDir);

        Vertx mockVertx = Vertx.vertx();
        HttpServer upstream = mockVertx.createHttpServer().requestHandler(req -> req.bodyHandler(buf -> {
            String path = req.path();
            if ("/sns/oauth2/access_token".equals(path)) {
                String code = req.getParam("code");
                assertEquals("wx_mp_secret_never_leaked", req.getParam("secret"));
                if ("mp_code_1".equals(code)) {
                    req.response().putHeader("Content-Type", "application/json").end(new JsonObject()
                            .put("access_token", "wx_at_1")
                            .put("expires_in", 7200)
                            .put("openid", "oMpOpenId_001")
                            .put("unionid", "uUnionId_001")
                            .put("scope", "snsapi_userinfo")
                            .encode());
                } else if ("mp_code_2".equals(code)) {
                    req.response().putHeader("Content-Type", "application/json").end(new JsonObject()
                            .put("access_token", "wx_at_2")
                            .put("expires_in", 7200)
                            .put("openid", "oMpOpenId_002")
                            .put("scope", "snsapi_base")
                            .encode());
                } else {
                    req.response().putHeader("Content-Type", "application/json").end(new JsonObject()
                            .put("errcode", 40029).put("errmsg", "invalid code").encode());
                }
            } else if ("/sns/userinfo".equals(path)) {
                req.response().putHeader("Content-Type", "application/json").end(new JsonObject()
                        .put("openid", "oMpOpenId_001")
                        .put("unionid", "uUnionId_001")
                        .put("nickname", "微信测试用户")
                        .put("headimgurl", "https://example.com/avatar.png")
                        .encode());
            } else if ("/sns/jscode2session".equals(path)) {
                String jsCode = req.getParam("js_code");
                assertEquals("wx_mini_secret_never_leaked", req.getParam("secret"));
                if ("mini_code_1".equals(jsCode)) {
                    req.response().putHeader("Content-Type", "application/json").end(new JsonObject()
                            .put("openid", "oMiniOpenId_001")
                            .put("session_key", "secret_session_key_1")
                            .put("unionid", "uUnionId_001")
                            .encode());
                } else {
                    req.response().putHeader("Content-Type", "application/json").end(new JsonObject()
                            .put("errcode", 40029).put("errmsg", "invalid js_code").encode());
                }
            } else if ("/v3/pay/transactions/jsapi".equals(path)) {
                JsonObject body = buf.toJsonObject();
                String outTradeNo = body.getString("out_trade_no");
                assertEquals("oMpOpenId_001", body.getJsonObject("payer").getString("openid"));
                replySignedWxJson(req, 200, WX_PUB_KEY_ID, wxPubKeyPair.getPrivate(),
                        new JsonObject().put("prepay_id", "prepay_d2_" + outTradeNo).encode());
            } else if ("/v3/pay/transactions/h5".equals(path)) {
                JsonObject body = buf.toJsonObject();
                String outTradeNo = body.getString("out_trade_no");
                replySignedWxJson(req, 200, WX_PUB_KEY_ID, wxPubKeyPair.getPrivate(),
                        new JsonObject().put("h5_url", "https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?prepay_id=" + outTradeNo).encode());
            } else {
                req.response().setStatusCode(404).end();
            }
        }));
        int upstreamPort = upstream.listen(0, "127.0.0.1").toCompletionStage().toCompletableFuture()
                .get(5, TimeUnit.SECONDS).actualPort();
        String upstreamBase = "http://127.0.0.1:" + upstreamPort;

        try (var env = new TestEnvironment(tempDir.resolve("phase-d2"))) {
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
            settings.put("APP_MODULE_MALL_JWT_SECRET", "it-mall-d2-jwt-secret-" + env.suffix + "-" + env.suffix);
            settings.put("APP_MODULE_MALL_BCRYPT_COST", "4");
            settings.put("APP_MODULE_MALL_WECHAT_OAUTH_BASE_URL", upstreamBase);
            settings.put("APP_MODULE_MALL_WECHAT_MP_APP_ID", "wxMpAppId001");
            settings.put("APP_MODULE_MALL_WECHAT_MP_APP_SECRET", "wx_mp_secret_never_leaked");
            settings.put("APP_MODULE_MALL_WECHAT_MINIAPP_APP_ID", "wxMiniAppId001");
            settings.put("APP_MODULE_MALL_WECHAT_MINIAPP_APP_SECRET", "wx_mini_secret_never_leaked");
            settings.put("APP_MODULE_MALL_WECHAT_MCH_ID", "1900001099");
            settings.put("APP_MODULE_MALL_WECHAT_APP_ID", "wxMpAppId001");
            settings.put("APP_MODULE_MALL_WECHAT_MCH_SERIAL_NO", "MCHD2SER001");
            settings.put("APP_MODULE_MALL_WECHAT_API_V3_KEY", API_V3_KEY_STR);
            settings.put("APP_MODULE_MALL_WECHAT_MCH_PRIVATE_KEY_PATH", keyPaths.get("wxMchPriv"));
            settings.put("APP_MODULE_MALL_WECHAT_PUBLIC_KEY_ID", WX_PUB_KEY_ID);
            settings.put("APP_MODULE_MALL_WECHAT_PUBLIC_KEY_PATH", keyPaths.get("wxPub"));
            settings.put("APP_MODULE_MALL_WECHAT_PLATFORM_CERT_PATH", keyPaths.get("wxCert"));
            settings.put("APP_MODULE_MALL_WECHAT_BASE_URL", upstreamBase);
            settings.put("APP_MODULE_MALL_ALIPAY_APP_ID", "2021000000000001");
            settings.put("APP_MODULE_MALL_ALIPAY_PRIVATE_KEY_PATH", keyPaths.get("aliMchPriv"));
            settings.put("APP_MODULE_MALL_ALIPAY_PUBLIC_KEY_PATH", keyPaths.get("aliPlatformPub"));
            settings.put("APP_MODULE_MALL_ALIPAY_GATEWAY_URL", upstreamBase + "/gateway.do");
            settings.put("APP_MODULE_MALL_PAYMENT_COMPENSATE_ENABLED", "false");

            var cfg = env.config(env.port, false, settings);
            await(env.start(cfg, List.of(new LedgerAdminExtension(), new MallB2cExtension(), new MallExtension())));

            String adminToken = loginAdmin(env);

            // Seed catalog product & inventory
            JsonObject cat = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/categories",
                    adminToken, new JsonObject().put("parentId", "0").put("categoryCode", "D2_CAT").put("name", "D2数码"))).body());
            String catId = cat.getString("id");
            JsonObject spu = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/admin/spus",
                    adminToken, new JsonObject()
                            .put("merchantId", "1")
                            .put("categoryId", catId)
                            .put("spuCode", "SPU-D2-1")
                            .put("title", "D2移动支付测试商品")
                            .put("itemType", "PHYSICAL")
                            .put("skus", new JsonArray().add(new JsonObject()
                                    .put("skuCode", "SKU-D2-1").put("skuName", "标准款")
                                    .put("spec", new JsonObject().put("size", "STD"))
                                    .put("salePriceCents", 1500L).put("initialStock", 20L))))).body());
            String spuId = spu.getJsonObject("spu").getString("id");
            String skuId = spu.getJsonArray("skus").getJsonObject(0).getString("id");
            assertStatus(200, send(env, "POST", "/api/v1/mall/admin/spus/" + spuId + "/publish",
                    adminToken, null));

            // 1. WeChat authorize-url (must never expose AppSecret)
            HttpResponse<String> authUrlResp = send(env, "GET",
                    "/api/v1/mall/auth/wechat/authorize-url?redirectUri="
                            + URLEncoder.encode("https://mall.example.com/login", StandardCharsets.UTF_8)
                            + "&scope=snsapi_userinfo&state=d2",
                    null, null);
            assertEquals(200, authUrlResp.statusCode(), authUrlResp.body());
            JsonObject authUrlJson = new JsonObject(authUrlResp.body());
            CONTRACT_A.validateResponse(OPS_A.get("mallGetWechatAuthorizeUrl"), authUrlJson);
            assertTrue(authUrlJson.getBoolean("configured"));
            assertTrue(authUrlJson.getString("authorizeUrl").contains("wxMpAppId001"));
            assertFalse(authUrlResp.body().contains("wx_mp_secret_never_leaked"));

            // 2. WeChat MP login (unbound -> returns bindTicket)
            JsonObject mpUnbound = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/auth/wechat/mp/login", null,
                    new JsonObject().put("code", "mp_code_1"))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallWechatMpLogin"), mpUnbound);
            assertFalse(mpUnbound.getBoolean("bound"));
            String bindTicket = mpUnbound.getString("bindTicket");
            assertNotNull(bindTicket);
            assertEquals("oMpOpenId_001", mpUnbound.getJsonObject("oauth").getString("openId"));
            assertEquals("微信测试用户", mpUnbound.getJsonObject("oauth").getString("nickname"));

            // 3. Quick-bind new mobile (creates member + oauth binding, issues mall JWT)
            JsonObject quickBound = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/auth/wechat/quick-bind", null,
                    new JsonObject()
                            .put("bindTicket", bindTicket)
                            .put("mobile", "13900139001")
                            .put("password", "Pass1234!"))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallWechatQuickBind"), quickBound);
            assertTrue(quickBound.getBoolean("bound"));
            String memberToken = quickBound.getString("accessToken");
            assertNotNull(memberToken);
            String memberId = quickBound.getJsonObject("member").getString("id");

            // 4. Repeat MP login -> bound: true, same member
            JsonObject mpBound = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/auth/wechat/mp/login", null,
                    new JsonObject().put("code", "mp_code_1"))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallWechatMpLogin"), mpBound);
            assertTrue(mpBound.getBoolean("bound"));
            assertEquals(memberId, mpBound.getJsonObject("member").getString("id"));
            memberToken = mpBound.getString("accessToken");

            // 5. MiniApp code2Session -> unbound -> quick-bind with existing mobile
            JsonObject miniUnbound = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/auth/wechat/miniapp/login", null,
                    new JsonObject().put("code", "mini_code_1"))).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallWechatMiniappLogin"), miniUnbound);
            assertFalse(miniUnbound.getBoolean("bound"));
            String miniTicket = miniUnbound.getString("bindTicket");

            // Wrong password on existing mobile -> 401
            assertStatus(401, send(env, "POST", "/api/v1/mall/auth/wechat/quick-bind", null,
                    new JsonObject().put("bindTicket", miniTicket).put("mobile", "13900139001").put("password", "WrongPwd")));

            // Re-obtain miniTicket since consumeBindTicket deletes on read? Wait: let's check if failed quick-bind consumed ticket!
            // If quick-bind consumed it before password check, we re-login miniapp to get fresh ticket:
            JsonObject miniUnbound2 = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/auth/wechat/miniapp/login", null,
                    new JsonObject().put("code", "mini_code_1"))).body());
            String miniTicket2 = miniUnbound2.getString("bindTicket");

            // Right password -> binds MiniApp to same member
            JsonObject miniBound = new JsonObject(assertStatus(200, send(env, "POST",
                    "/api/v1/mall/auth/wechat/quick-bind", null,
                    new JsonObject().put("bindTicket", miniTicket2).put("mobile", "13900139001").put("password", "Pass1234!"))).body());
            assertTrue(miniBound.getBoolean("bound"));
            assertEquals(memberId, miniBound.getJsonObject("member").getString("id"));

            // 6. Anti-duplication: another member cannot bind oMpOpenId_001 (409), and member1 cannot bind second MP openId (409)
            assertStatus(201, send(env, "POST", "/api/v1/mall/auth/register", null,
                    new JsonObject().put("mobile", "13900139002").put("password", "Pass1234!").put("nickname", "Member2")));
            String member2Token = new JsonObject(assertStatus(200, send(env, "POST", "/api/v1/mall/auth/login", null,
                    new JsonObject().put("mobile", "13900139002").put("password", "Pass1234!"))).body()).getString("accessToken");

            assertStatus(409, send(env, "POST", "/api/v1/mall/members/me/oauth-bindings/wechat", member2Token,
                    new JsonObject().put("provider", "WECHAT_MP").put("code", "mp_code_1")));
            assertStatus(409, send(env, "POST", "/api/v1/mall/members/me/oauth-bindings/wechat", memberToken,
                    new JsonObject().put("provider", "WECHAT_MP").put("code", "mp_code_2")));

            // List bindings & unbind MiniApp
            JsonObject bindingsList = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/members/me/oauth-bindings", memberToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallListMemberOauthBindings"), bindingsList);
            assertEquals(2, bindingsList.getJsonArray("items").size());

            JsonObject unboundResp = new JsonObject(assertStatus(200, send(env, "DELETE",
                    "/api/v1/mall/members/me/oauth-bindings/WECHAT_MINIAPP", memberToken, null)).body());
            CONTRACT_A.validateResponse(OPS_A.get("mallUnbindMemberWechat"), unboundResp);
            assertTrue(unboundResp.getBoolean("unbound"));

            // 7. WeChat JSAPI order placement WITHOUT explicit openId (auto-resolved from WECHAT_MP binding) + signed callback -> PAID
            JsonObject jsapiPlaced = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "d2-wx-jsapi-1")
                            .put("payChannel", "WECHAT_PAY")
                            .put("tradeType", "JSAPI")
                            .put("receiverName", "微信买家")
                            .put("receiverMobile", "13900139001")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", 1))))).body());
            JsonObject jsapiPay = jsapiPlaced.getJsonObject("payOrder");
            JsonObject jsapiParams = jsapiPay.getJsonObject("paymentParams");
            assertEquals("wxMpAppId001", jsapiParams.getString("appId"));
            assertEquals("RSA", jsapiParams.getString("signType"));
            assertTrue(jsapiParams.getString("package").startsWith("prepay_id=prepay_d2_"));
            assertNotNull(jsapiParams.getString("paySign"));

            String jsapiPayNo = jsapiPay.getString("payOrderNo");
            HttpResponse<String> jsapiCb = postRawWxWebhook(env.port, "/api/v1/mall/webhooks/wechat/pay",
                    "EVT-D2-JSAPI-1", "transaction",
                    new JsonObject().put("out_trade_no", jsapiPayNo).put("transaction_id", "4200D2JSAPI1")
                            .put("trade_state", "SUCCESS").put("success_time", UTC_MILLIS.format(Instant.now()))
                            .put("amount", new JsonObject().put("total", 1500).put("currency", "CNY")).encode(),
                    WX_PUB_KEY_ID, wxPubKeyPair.getPrivate());
            assertEquals(200, jsapiCb.statusCode(), jsapiCb.body());
            JsonObject jsapiPayAfter = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/pay-orders/" + jsapiPayNo, memberToken, null)).body()).getJsonObject("payOrder");
            assertEquals("PAID", jsapiPayAfter.getString("status"));

            // 8. WeChat H5 order placement + signed callback -> PAID
            JsonObject h5Placed = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "d2-wx-h5-1")
                            .put("payChannel", "WECHAT_PAY")
                            .put("tradeType", "H5")
                            .put("receiverName", "H5买家")
                            .put("receiverMobile", "13900139001")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", 1))))).body());
            JsonObject h5Pay = h5Placed.getJsonObject("payOrder");
            assertTrue(h5Pay.getString("payUrl").contains("checkmweb"));
            String h5PayNo = h5Pay.getString("payOrderNo");
            HttpResponse<String> h5Cb = postRawWxWebhook(env.port, "/api/v1/mall/webhooks/wechat/pay",
                    "EVT-D2-H5-1", "transaction",
                    new JsonObject().put("out_trade_no", h5PayNo).put("transaction_id", "4200D2H51")
                            .put("trade_state", "SUCCESS").put("success_time", UTC_MILLIS.format(Instant.now()))
                            .put("amount", new JsonObject().put("total", 1500).put("currency", "CNY")).encode(),
                    WX_PUB_KEY_ID, wxPubKeyPair.getPrivate());
            assertEquals(200, h5Cb.statusCode(), h5Cb.body());
            JsonObject h5PayAfter = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/pay-orders/" + h5PayNo, memberToken, null)).body()).getJsonObject("payOrder");
            assertEquals("PAID", h5PayAfter.getString("status"));

            // 9. Alipay WAP order placement + signed RSA2 callback -> PAID
            JsonObject wapPlaced = new JsonObject(assertStatus(201, send(env, "POST", "/api/v1/mall/orders",
                    memberToken, new JsonObject()
                            .put("idempotencyKey", "d2-ali-wap-1")
                            .put("payChannel", "ALIPAY")
                            .put("tradeType", "WAP")
                            .put("returnUrl", "https://mall.example.com/pay/done")
                            .put("receiverName", "WAP买家")
                            .put("receiverMobile", "13900139001")
                            .put("receiverAddress", "杭州市西湖区")
                            .put("items", new JsonArray().add(new JsonObject().put("skuId", skuId).put("quantity", 1))))).body());
            JsonObject wapPay = wapPlaced.getJsonObject("payOrder");
            assertEquals("WAP", wapPay.getString("tradeType"));
            assertTrue(wapPay.getString("payUrl").contains("alipay.trade.wap.pay"));
            assertTrue(wapPay.getJsonObject("paymentParams").getString("formHtml").contains("alipay.trade.wap.pay"));
            String wapPayNo = wapPay.getString("payOrderNo");

            String aliWapNotify = buildSignedAlipayNotify(Map.of(
                    "notify_id", "ALI-D2-WAP-1",
                    "app_id", "2021000000000001",
                    "out_trade_no", wapPayNo,
                    "trade_no", "2026120822001",
                    "trade_status", "TRADE_SUCCESS",
                    "total_amount", "15.00"), aliPlatformKeyPair.getPrivate());
            HttpResponse<String> aliCb = postForm(env.port, "/api/v1/mall/webhooks/alipay", aliWapNotify);
            assertEquals(200, aliCb.statusCode(), aliCb.body());
            assertEquals("success", aliCb.body());
            JsonObject wapPayAfter = new JsonObject(assertStatus(200, send(env, "GET",
                    "/api/v1/mall/pay-orders/" + wapPayNo, memberToken, null)).body()).getJsonObject("payOrder");
            assertEquals("PAID", wapPayAfter.getString("status"));
        } finally {
            await(upstream.close());
            await(mockVertx.close());
        }
    }

    private String loginAdmin(TestEnvironment env) throws Exception {
        HttpResponse<String> resp = send(env, "POST", "/api/v1/auth/login", null,
                new JsonObject().put("username", "admin").put("password", env.seedPassword));
        assertEquals(201, resp.statusCode(), resp.body());
        return new JsonObject(resp.body()).getString("accessToken");
    }

    private HttpResponse<String> send(TestEnvironment env, String method, String path, String token, JsonObject body)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + env.port + path))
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

    private HttpResponse<String> postForm(int port, String path, String formBody) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(formBody))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postRawWxWebhook(int port, String path, String eventId, String resourceType,
                                                  String plaintextJson, String serial, PrivateKey signKey)
            throws Exception {
        String nonce = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String ad = "transaction";
        String ciphertext = WechatPayV3Crypto.encryptAesGcm(API_V3_KEY, ad, nonce, plaintextJson);
        String envelope = new JsonObject()
                .put("id", eventId)
                .put("event_type", "TRANSACTION.SUCCESS")
                .put("resource_type", "encrypt-resource")
                .put("resource", new JsonObject()
                        .put("algorithm", "AEAD_AES_256_GCM")
                        .put("ciphertext", ciphertext)
                        .put("associated_data", ad)
                        .put("original_type", resourceType)
                        .put("nonce", nonce))
                .encode();
        String ts = Long.toString(Instant.now().getEpochSecond());
        String wxNonce = "wxnonce123";
        String sig = signSha256WithRsa(ts + "\n" + wxNonce + "\n" + envelope + "\n", signKey);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .header("Wechatpay-Timestamp", ts)
                .header("Wechatpay-Nonce", wxNonce)
                .header("Wechatpay-Serial", serial)
                .header("Wechatpay-Signature", sig)
                .POST(HttpRequest.BodyPublishers.ofString(envelope))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> assertStatus(int expected, HttpResponse<String> resp) {
        assertEquals(expected, resp.statusCode(), "Unexpected status, body=" + resp.body());
        return resp;
    }

    private static void replySignedWxJson(HttpServerRequest req, int status, String serial,
                                          PrivateKey key, String body) {
        String ts = Long.toString(Instant.now().getEpochSecond());
        String nonce = "upnonce123";
        String sig = signSha256WithRsa(ts + "\n" + nonce + "\n" + body + "\n", key);
        req.response().setStatusCode(status)
                .putHeader("Content-Type", "application/json")
                .putHeader("Wechatpay-Timestamp", ts)
                .putHeader("Wechatpay-Nonce", nonce)
                .putHeader("Wechatpay-Serial", serial)
                .putHeader("Wechatpay-Signature", sig)
                .end(body);
    }

    private static String buildSignedAlipayNotify(Map<String, String> params, PrivateKey key) {
        var sorted = new TreeMap<>(params);
        var content = new StringBuilder();
        sorted.forEach((k, v) -> {
            if (v != null && !v.isEmpty()) {
                if (!content.isEmpty()) {
                    content.append('&');
                }
                content.append(k).append('=').append(v);
            }
        });
        String sign = signSha256WithRsa(content.toString(), key);
        var full = new LinkedHashMap<>(sorted);
        full.put("sign_type", "RSA2");
        full.put("sign", sign);
        var form = new StringBuilder();
        full.forEach((k, v) -> {
            if (!form.isEmpty()) {
                form.append('&');
            }
            form.append(URLEncoder.encode(k, StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(v, StandardCharsets.UTF_8));
        });
        return form.toString();
    }

    private static String signSha256WithRsa(String message, PrivateKey key) {
        try {
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initSign(key);
            sig.update(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(sig.sign());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Map<String, String> writePemKeys(Path dir) throws Exception {
        Path wxMchPriv = dir.resolve("wx_mch.pem");
        Path wxPub = dir.resolve("wx_pub.pem");
        Path wxCert = dir.resolve("wx_cert.pem");
        Path aliMchPriv = dir.resolve("ali_mch.pem");
        Path aliPub = dir.resolve("ali_pub.pem");
        Files.writeString(wxMchPriv, toPem("PRIVATE KEY", wxMchKeyPair.getPrivate().getEncoded()));
        Files.writeString(wxPub, toPem("PUBLIC KEY", wxPubKeyPair.getPublic().getEncoded()));
        Files.writeString(wxCert, wxCertPem);
        Files.writeString(aliMchPriv, toPem("PRIVATE KEY", aliMchKeyPair.getPrivate().getEncoded()));
        Files.writeString(aliPub, toPem("PUBLIC KEY", aliPlatformKeyPair.getPublic().getEncoded()));
        return Map.of(
                "wxMchPriv", wxMchPriv.toString(),
                "wxPub", wxPub.toString(),
                "wxCert", wxCert.toString(),
                "aliMchPriv", aliMchPriv.toString(),
                "aliPlatformPub", aliPub.toString());
    }

    private static String toPem(String type, byte[] der) {
        String b64 = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(der);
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
