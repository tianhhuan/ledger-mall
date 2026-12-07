package io.ledgermall.extension;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.Member;
import io.ledgermall.core.model.MemberOAuthBinding;
import io.ledgermall.core.model.OAuthProvider;
import io.ledgermall.core.service.MemberOAuthService;
import io.ledgermall.extension.WechatOAuthClient.OAuthIdentity;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import io.vertx.redis.client.Redis;
import io.vertx.redis.client.Request;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class MallMemberOAuthHandlers {
    private static final int BIND_TICKET_TTL_SECONDS = 600;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final MemberOAuthService oauthService;
    private final WechatOAuthClient wechatOAuthClient;
    private final MallRealmAuthenticator authenticator;
    private final Redis redis;
    private final String redisPrefix;

    MallMemberOAuthHandlers(MemberOAuthService oauthService,
                            WechatOAuthClient wechatOAuthClient,
                            MallRealmAuthenticator authenticator,
                            Redis redis,
                            String rawPrefix) {
        this.oauthService = Objects.requireNonNull(oauthService, "oauthService");
        this.wechatOAuthClient = Objects.requireNonNull(wechatOAuthClient, "wechatOAuthClient");
        this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
        this.redis = Objects.requireNonNull(redis, "redis");
        String prefix = rawPrefix == null || rawPrefix.isBlank() ? "admin-platform:" : rawPrefix;
        this.redisPrefix = prefix.endsWith(":") ? prefix : prefix + ":";
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallGetWechatAuthorizeUrl", this::getWechatAuthorizeUrl),
                Map.entry("mallWechatMpLogin", this::wechatMpLogin),
                Map.entry("mallWechatMiniappLogin", this::wechatMiniappLogin),
                Map.entry("mallWechatQuickBind", this::wechatQuickBind),
                Map.entry("mallListMemberOauthBindings", this::listBindings),
                Map.entry("mallBindMemberWechat", this::bindMemberWechat),
                Map.entry("mallUnbindMemberWechat", this::unbindMemberWechat));
    }

    private Future<JsonObject> getWechatAuthorizeUrl(RoutingContext ctx) {
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        String redirectUri = (String) params.get("redirectUri");
        if (redirectUri == null || redirectUri.isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "redirectUri", "redirectUri is required"));
        }
        String scope = (String) params.get("scope");
        String state = (String) params.get("state");
        var res = wechatOAuthClient.buildAuthorizeUrl(redirectUri, scope, state);
        return Future.succeededFuture(new JsonObject()
                .put("configured", res.configured())
                .put("appId", res.appId())
                .put("authorizeUrl", res.authorizeUrl()));
    }

    private Future<JsonObject> wechatMpLogin(RoutingContext ctx) {
        JsonObject body = MallHttpSupport.body(ctx);
        MallChannel channel = MallHttpSupport.parseEnum(
                body.getString("channel"), MallChannel.class, "channel", MallChannel.H5);
        String tenantId = MallHttpSupport.resolveTenant(ctx, null);
        MallScope scope = MallScope.customer(tenantId, channel);
        return wechatOAuthClient.exchangeMpCode(body.getString("code"))
                .compose(identity -> completeOAuthLogin(scope, channel, identity));
    }

    private Future<JsonObject> wechatMiniappLogin(RoutingContext ctx) {
        JsonObject body = MallHttpSupport.body(ctx);
        MallChannel channel = MallHttpSupport.parseEnum(
                body.getString("channel"), MallChannel.class, "channel", MallChannel.WEAPP);
        String tenantId = MallHttpSupport.resolveTenant(ctx, null);
        MallScope scope = MallScope.customer(tenantId, channel);
        return wechatOAuthClient.code2SessionMiniApp(body.getString("code"))
                .compose(identity -> completeOAuthLogin(scope, channel, identity));
    }

    private Future<JsonObject> completeOAuthLogin(MallScope scope, MallChannel channel, OAuthIdentity identity) {
        return oauthService.findMemberByOAuth(scope, identity.provider(), identity.appId(), identity.openId())
                .compose(member -> {
                    if (member != null) {
                        return issueLoginResponse(member, channel, identity);
                    }
                    return storeBindTicket(scope.tenantId(), identity).map(ticket -> new JsonObject()
                            .put("bound", false)
                            .put("bindTicket", ticket)
                            .put("tokenType", (String) null)
                            .put("accessToken", (String) null)
                            .put("expiresIn", (Integer) null)
                            .put("member", (Object) null)
                            .put("oauth", oauthProfileJson(identity)));
                });
    }

    private Future<JsonObject> wechatQuickBind(RoutingContext ctx) {
        JsonObject body = MallHttpSupport.body(ctx);
        String bindTicket = body.getString("bindTicket");
        if (bindTicket == null || bindTicket.isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "bindTicket", "bindTicket is required"));
        }
        MallChannel channel = MallHttpSupport.parseEnum(
                body.getString("channel"), MallChannel.class, "channel", MallChannel.H5);
        String tenantId = MallHttpSupport.resolveTenant(ctx, null);
        MallScope scope = MallScope.customer(tenantId, channel);

        return consumeBindTicket(tenantId, bindTicket.strip()).compose(identity ->
                oauthService.quickBindByMobile(
                                scope,
                                identity.provider(),
                                identity.appId(),
                                identity.openId(),
                                identity.unionId(),
                                identity.nickname(),
                                identity.avatarUrl(),
                                body.getString("mobile"),
                                body.getString("password"),
                                body.getString("nickname"))
                        .compose(member -> issueLoginResponse(member, channel, identity)));
    }

    private Future<JsonObject> listBindings(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        return oauthService.listBindings(MallHttpSupport.memberScope(principal), principal.id())
                .map(bindings -> {
                    JsonArray items = new JsonArray();
                    for (MemberOAuthBinding b : bindings) {
                        items.add(bindingJson(b));
                    }
                    return new JsonObject().put("items", items);
                });
    }

    private Future<JsonObject> bindMemberWechat(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        OAuthProvider provider = MallHttpSupport.parseEnum(
                body.getString("provider"), OAuthProvider.class, "provider", OAuthProvider.WECHAT_MP);
        String code = body.getString("code");
        Future<OAuthIdentity> exchange = provider == OAuthProvider.WECHAT_MINIAPP
                ? wechatOAuthClient.code2SessionMiniApp(code)
                : wechatOAuthClient.exchangeMpCode(code);
        return exchange.compose(identity -> oauthService.bindExistingMember(
                        MallHttpSupport.memberScope(principal),
                        principal.id(),
                        identity.provider(),
                        identity.appId(),
                        identity.openId(),
                        identity.unionId(),
                        identity.nickname(),
                        identity.avatarUrl()))
                .map(MallMemberOAuthHandlers::bindingJson);
    }

    private Future<JsonObject> unbindMemberWechat(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        OAuthProvider provider = MallHttpSupport.parseEnum(
                ctx.pathParam("provider"), OAuthProvider.class, "provider", null);
        if (provider == null) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "provider", "provider is required"));
        }
        return oauthService.unbind(MallHttpSupport.memberScope(principal), principal.id(), provider)
                .map(ignored -> new JsonObject()
                        .put("unbound", true)
                        .put("provider", provider.name()));
    }

    private Future<JsonObject> issueLoginResponse(Member member, MallChannel channel, OAuthIdentity identity) {
        return authenticator.issueSession(member, channel).map(issued -> new JsonObject()
                .put("bound", true)
                .put("bindTicket", (String) null)
                .put("tokenType", "Bearer")
                .put("accessToken", issued.accessToken())
                .put("expiresIn", issued.expiresInSeconds())
                .put("member", MallJson.member(member))
                .put("oauth", oauthProfileJson(identity)));
    }

    private Future<String> storeBindTicket(String tenantId, OAuthIdentity identity) {
        byte[] buf = new byte[24];
        RANDOM.nextBytes(buf);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
        String key = redisKey(tenantId, ticket);
        String value = new JsonObject()
                .put("provider", identity.provider().name())
                .put("appId", identity.appId())
                .put("openId", identity.openId())
                .put("unionId", identity.unionId())
                .put("nickname", identity.nickname())
                .put("avatarUrl", identity.avatarUrl())
                .encode();
        return redis.send(Request.cmd(io.vertx.redis.client.Command.SET)
                        .arg(key).arg(value).arg("EX").arg(Integer.toString(BIND_TICKET_TTL_SECONDS)))
                .map(ticket);
    }

    private Future<OAuthIdentity> consumeBindTicket(String tenantId, String ticket) {
        String key = redisKey(tenantId, ticket);
        return redis.send(Request.cmd(io.vertx.redis.client.Command.GET).arg(key)).compose(resp -> {
            if (resp == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "bindTicket", "WeChat bindTicket is invalid or expired"));
            }
            JsonObject json = new JsonObject(resp.toString());
            OAuthIdentity identity = new OAuthIdentity(
                    OAuthProvider.valueOf(json.getString("provider")),
                    json.getString("appId"),
                    json.getString("openId"),
                    json.getString("unionId"),
                    json.getString("nickname"),
                    json.getString("avatarUrl"));
            return redis.send(Request.cmd(io.vertx.redis.client.Command.DEL).arg(key))
                    .map(identity);
        });
    }

    private String redisKey(String tenantId, String ticket) {
        return redisPrefix + "mall:oauth:bind:" + tenantId + ":" + ticket;
    }

    private static JsonObject oauthProfileJson(OAuthIdentity identity) {
        return new JsonObject()
                .put("provider", identity.provider().name())
                .put("appId", identity.appId())
                .put("openId", identity.openId())
                .put("unionId", identity.unionId())
                .put("nickname", identity.nickname())
                .put("avatarUrl", identity.avatarUrl());
    }

    private static JsonObject bindingJson(MemberOAuthBinding b) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(b.id()))
                .put("provider", b.provider().name())
                .put("appId", b.appId())
                .put("openId", b.openId())
                .put("unionId", b.unionId())
                .put("nickname", b.nickname())
                .put("avatarUrl", b.avatarUrl())
                .put("createdAt", MallJson.utc(b.createdAt()));
    }
}
