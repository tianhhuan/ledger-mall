package io.ledgermall.extension;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.OAuthProvider;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.function.Function;

/**
 * Pure non-blocking WeChat MP OAuth2 and MiniApp code2Session client.
 * AppSecret is loaded strictly from env/config and never persisted or returned to callers.
 */
final class WechatOAuthClient {
    record WechatOAuthConfig(
            String mpAppId,
            String mpAppSecret,
            String miniAppId,
            String miniAppSecret,
            String baseUrl) {
        boolean isMpConfigured() {
            return mpAppId != null && !mpAppId.isBlank() && mpAppSecret != null && !mpAppSecret.isBlank();
        }

        boolean isMiniAppConfigured() {
            return miniAppId != null && !miniAppId.isBlank()
                    && miniAppSecret != null && !miniAppSecret.isBlank();
        }
    }

    record OAuthIdentity(
            OAuthProvider provider,
            String appId,
            String openId,
            String unionId,
            String nickname,
            String avatarUrl) {}

    record AuthorizeUrlResult(boolean configured, String appId, String authorizeUrl) {}

    private final WebClient webClient;
    private final WechatOAuthConfig config;

    WechatOAuthClient(Vertx vertx, WechatOAuthConfig config) {
        Objects.requireNonNull(vertx, "vertx");
        this.config = Objects.requireNonNull(config, "config");
        this.webClient = WebClient.create(vertx, new WebClientOptions()
                .setConnectTimeout(5_000)
                .setIdleTimeout(15));
    }

    static WechatOAuthConfig loadConfig(Function<String, String> lookup) {
        Objects.requireNonNull(lookup, "lookup");
        String mpAppId = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_MP_APP_ID"));
        if (mpAppId == null) {
            mpAppId = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_APP_ID"));
        }
        String mpAppSecret = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_MP_APP_SECRET"));
        String miniAppId = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_MINIAPP_APP_ID"));
        String miniAppSecret = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_MINIAPP_APP_SECRET"));
        String baseUrl = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_OAUTH_BASE_URL"));
        if (baseUrl == null) {
            baseUrl = "https://api.weixin.qq.com";
        }
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        return new WechatOAuthConfig(mpAppId, mpAppSecret, miniAppId, miniAppSecret, baseUrl);
    }

    AuthorizeUrlResult buildAuthorizeUrl(String redirectUri, String scope, String state) {
        if (config.mpAppId() == null || config.mpAppId().isBlank()) {
            return new AuthorizeUrlResult(false, null, null);
        }
        String effectiveScope = (scope == null || scope.isBlank()) ? "snsapi_base" : scope.strip();
        String effectiveState = (state == null || state.isBlank()) ? "STATE" : state.strip();
        String url = "https://open.weixin.qq.com/connect/oauth2/authorize"
                + "?appid=" + encode(config.mpAppId())
                + "&redirect_uri=" + encode(redirectUri.strip())
                + "&response_type=code"
                + "&scope=" + encode(effectiveScope)
                + "&state=" + encode(effectiveState)
                + "#wechat_redirect";
        return new AuthorizeUrlResult(true, config.mpAppId(), url);
    }

    Future<OAuthIdentity> exchangeMpCode(String code) {
        if (!config.isMpConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "code", "WeChat MP OAuth is not configured"));
        }
        if (code == null || code.isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "code", "OAuth code is required"));
        }
        String url = config.baseUrl() + "/sns/oauth2/access_token"
                + "?appid=" + encode(config.mpAppId())
                + "&secret=" + encode(config.mpAppSecret())
                + "&code=" + encode(code.strip())
                + "&grant_type=authorization_code";
        return webClient.getAbs(url).send().compose(resp -> {
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.CONFLICT, "code",
                        "WeChat MP OAuth HTTP " + resp.statusCode()));
            }
            JsonObject json = resp.bodyAsJsonObject();
            int errCode = json.getInteger("errcode", 0);
            if (errCode != 0) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "code",
                        "WeChat MP OAuth error (" + errCode + "): " + json.getString("errmsg", "")));
            }
            String openId = trimOrNull(json.getString("openid"));
            if (openId == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "code", "WeChat MP OAuth response missing openid"));
            }
            String unionId = trimOrNull(json.getString("unionid"));
            String accessToken = trimOrNull(json.getString("access_token"));
            String grantedScope = json.getString("scope", "");
            if (accessToken != null && grantedScope.contains("snsapi_userinfo")) {
                return fetchMpUserInfo(accessToken, openId).map(info -> new OAuthIdentity(
                        OAuthProvider.WECHAT_MP, config.mpAppId(), openId,
                        unionId != null ? unionId : trimOrNull(info == null ? null : info.getString("unionid")),
                        trimOrNull(info == null ? null : info.getString("nickname")),
                        trimOrNull(info == null ? null : info.getString("headimgurl"))));
            }
            return Future.succeededFuture(new OAuthIdentity(
                    OAuthProvider.WECHAT_MP, config.mpAppId(), openId, unionId, null, null));
        });
    }

    Future<OAuthIdentity> code2SessionMiniApp(String code) {
        if (!config.isMiniAppConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "code", "WeChat MiniApp OAuth is not configured"));
        }
        if (code == null || code.isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "code", "MiniApp code is required"));
        }
        String url = config.baseUrl() + "/sns/jscode2session"
                + "?appid=" + encode(config.miniAppId())
                + "&secret=" + encode(config.miniAppSecret())
                + "&js_code=" + encode(code.strip())
                + "&grant_type=authorization_code";
        return webClient.getAbs(url).send().compose(resp -> {
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.CONFLICT, "code",
                        "WeChat MiniApp code2Session HTTP " + resp.statusCode()));
            }
            JsonObject json = resp.bodyAsJsonObject();
            int errCode = json.getInteger("errcode", 0);
            if (errCode != 0) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "code",
                        "WeChat MiniApp code2Session error (" + errCode + "): " + json.getString("errmsg", "")));
            }
            String openId = trimOrNull(json.getString("openid"));
            if (openId == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "code", "WeChat MiniApp response missing openid"));
            }
            String unionId = trimOrNull(json.getString("unionid"));
            return Future.succeededFuture(new OAuthIdentity(
                    OAuthProvider.WECHAT_MINIAPP, config.miniAppId(), openId, unionId, null, null));
        });
    }

    private Future<JsonObject> fetchMpUserInfo(String accessToken, String openId) {
        String url = config.baseUrl() + "/sns/userinfo"
                + "?access_token=" + encode(accessToken)
                + "&openid=" + encode(openId)
                + "&lang=zh_CN";
        return webClient.getAbs(url).send().map(resp -> {
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                JsonObject json = resp.bodyAsJsonObject();
                if (json != null && json.getInteger("errcode", 0) == 0) {
                    return json;
                }
            }
            return null;
        }).recover(ignored -> Future.succeededFuture(null));
    }

    private static String encode(String val) {
        return URLEncoder.encode(val, StandardCharsets.UTF_8);
    }

    private static String trimOrNull(String val) {
        if (val == null) {
            return null;
        }
        String s = val.strip();
        return s.isEmpty() ? null : s;
    }
}
