package io.ledgermall.extension;

import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.core.command.ListMembersQuery;
import io.ledgermall.core.command.LoginMemberCommand;
import io.ledgermall.core.command.RegisterMemberCommand;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MediaOwnerType;
import io.ledgermall.core.model.MemberStatus;
import io.ledgermall.core.service.ExpressCarrierService;
import io.ledgermall.core.service.FavoriteService;
import io.ledgermall.core.service.MediaService;
import io.ledgermall.core.service.MemberAddressService;
import io.ledgermall.core.service.MemberService;
import io.ledgermall.core.service.RegionService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class MallMemberProfileHandlers {
    private final MemberService memberService;
    private final RegionService regionService;
    private final MemberAddressService memberAddressService;
    private final ExpressCarrierService expressCarrierService;
    private final FavoriteService favoriteService;
    private final MediaService mediaService;
    private final MallRealmAuthenticator authenticator;
    private final MallCaptchaService captchaService;
    private final MallRiskService riskService;

    MallMemberProfileHandlers(MemberService memberService,
                              RegionService regionService,
                              MemberAddressService memberAddressService,
                              ExpressCarrierService expressCarrierService,
                              FavoriteService favoriteService,
                              MediaService mediaService,
                              MallRealmAuthenticator authenticator,
                              MallCaptchaService captchaService,
                              MallRiskService riskService) {
        this.memberService = Objects.requireNonNull(memberService, "memberService");
        this.regionService = Objects.requireNonNull(regionService, "regionService");
        this.memberAddressService = Objects.requireNonNull(memberAddressService, "memberAddressService");
        this.expressCarrierService = Objects.requireNonNull(expressCarrierService, "expressCarrierService");
        this.favoriteService = Objects.requireNonNull(favoriteService, "favoriteService");
        this.mediaService = Objects.requireNonNull(mediaService, "mediaService");
        this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
        this.captchaService = Objects.requireNonNull(captchaService, "captchaService");
        this.riskService = Objects.requireNonNull(riskService, "riskService");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallRegisterMember", this::register),
                Map.entry("mallLoginMember", this::login),
                Map.entry("mallLogoutMember", this::logout),
                Map.entry("mallGetCurrentMember", this::currentMember),
                Map.entry("mallListMembers", this::listMembers),
                Map.entry("mallUpdateMemberStatus", this::updateMemberStatus),
                Map.entry("mallGetRegionTree", this::getRegionTree),
                Map.entry("mallListExpressCarriers", this::listExpressCarriers),
                Map.entry("mallListMyAddresses", this::listMyAddresses),
                Map.entry("mallCreateMyAddress", this::createMyAddress),
                Map.entry("mallUpdateMyAddress", this::updateMyAddress),
                Map.entry("mallDeleteMyAddress", this::deleteMyAddress),
                Map.entry("mallSetDefaultMyAddress", this::setDefaultMyAddress),
                Map.entry("mallListMyFavorites", this::listMyFavorites),
                Map.entry("mallGetFavoriteStatus", this::getFavoriteStatus),
                Map.entry("mallAddFavorite", this::addFavorite),
                Map.entry("mallRemoveFavorite", this::removeFavorite),
                Map.entry("mallPresignMedia", this::presignMemberMedia),
                Map.entry("mallConfirmMedia", this::confirmMemberMedia),
                Map.entry("mallAdminPresignMedia", this::adminPresignMedia),
                Map.entry("mallAdminConfirmMedia", this::adminConfirmMedia),
                Map.entry("mallAdminListMediaLibrary", this::adminListMediaLibrary),
                Map.entry("mallAdminCategorizeMedia", ctx -> mediaService.categorize(mediaScope(ctx),
                        MallHttpSupport.parsePositiveId(ctx.pathParam("id")), MallHttpSupport.body(ctx).getString("category"))),
                Map.entry("mallAdminDeleteMedia", ctx -> mediaService.deleteFromLibrary(mediaScope(ctx),
                        MallHttpSupport.parsePositiveId(ctx.pathParam("id")))));
    }

    private Future<JsonObject> register(RoutingContext ctx) {
        JsonObject body = MallHttpSupport.body(ctx);
        MallChannel channel = MallHttpSupport.parseEnum(
                body.getString("channel"), MallChannel.class, "channel", MallChannel.H5);
        String tenantId = MallHttpSupport.resolveTenant(ctx, null);
        MallScope scope = MallScope.customer(tenantId, channel);
        String captchaId = body.getString("captchaId");
        String captchaCode = body.getString("captchaCode");
        return riskService.getConfig(tenantId)
                .compose(cfg -> {
                    if (cfg.registerCaptchaEnabled() || (captchaId != null && !captchaId.isBlank())) {
                        return captchaService.requireValidCaptcha(captchaId, captchaCode);
                    }
                    return Future.succeededFuture();
                })
                .compose(ignored -> memberService.register(scope, new RegisterMemberCommand(
                        body.getString("mobile"),
                        body.getString("password"),
                        body.getString("nickname"),
                        channel)))
                .map(MallJson::member);
    }

    private Future<JsonObject> login(RoutingContext ctx) {
        JsonObject body = MallHttpSupport.body(ctx);
        MallChannel channel = MallHttpSupport.parseEnum(
                body.getString("channel"), MallChannel.class, "channel", MallChannel.H5);
        String tenantId = MallHttpSupport.resolveTenant(ctx, null);
        MallScope scope = MallScope.customer(tenantId, channel);
        String mobile = body.getString("mobile");
        String captchaId = body.getString("captchaId");
        String captchaCode = body.getString("captchaCode");
        return riskService.getConfig(tenantId)
                .compose(cfg -> riskService.getLoginFailureCount(tenantId, mobile)
                        .compose(failCount -> {
                            boolean needCaptcha = failCount >= cfg.loginFailCaptchaThreshold();
                            if (needCaptcha || (captchaId != null && !captchaId.isBlank())) {
                                return captchaService.requireValidCaptcha(captchaId, captchaCode)
                                        .map(cfg);
                            }
                            return Future.succeededFuture(cfg);
                        }))
                .compose(cfg -> memberService.authenticate(scope, new LoginMemberCommand(
                                mobile,
                                body.getString("password"),
                                channel))
                        .recover(err -> riskService.recordLoginFailure(tenantId, mobile, cfg.loginFailWindowSeconds())
                                .compose(ignored -> Future.failedFuture(err)))
                        .compose(member -> riskService.clearLoginFailure(tenantId, mobile)
                                .compose(ignored -> authenticator.issueSession(member, channel))
                                .map(issued -> new JsonObject()
                                        .put("tokenType", "Bearer")
                                        .put("accessToken", issued.accessToken())
                                        .put("expiresIn", issued.expiresInSeconds())
                                        .put("member", MallJson.member(member)))));
    }

    private Future<JsonObject> logout(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        return authenticator.revokeSession(principal.sessionId())
                .map(ignored -> new JsonObject().put("loggedOut", true));
    }

    private Future<JsonObject> currentMember(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        return memberService.getById(MallHttpSupport.memberScope(principal), principal.id()).map(MallJson::member);
    }

    private Future<JsonObject> listMembers(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        MemberStatus status = MallHttpSupport.parseEnum(
                (String) params.get("status"), MemberStatus.class, "status", null);
        String mobile = (String) params.get("mobile");
        return memberService.listMembers(
                        MallHttpSupport.adminScope(principal), new ListMembersQuery(status, mobile, page, pageSize))
                .map(MallJson::memberPage);
    }

    private Future<JsonObject> updateMemberStatus(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long memberId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        MemberStatus targetStatus = MallHttpSupport.requireEnum(
                body.getString("status"), MemberStatus.class, "status");
        return memberService.updateStatus(MallHttpSupport.adminScope(principal), memberId, targetStatus)
                .compose(updated -> {
                    if (targetStatus == MemberStatus.FROZEN || targetStatus == MemberStatus.DISABLED) {
                        return authenticator.revokeAllForMember(updated.id(), updated.tokenVersion())
                                .map(ignored -> MallJson.member(updated));
                    }
                    return Future.succeededFuture(MallJson.member(updated));
                });
    }

    private Future<JsonObject> getRegionTree(RoutingContext ctx) {
        return regionService.getRegionTree().map(MallJson::regionTree);
    }

    private Future<JsonObject> listExpressCarriers(RoutingContext ctx) {
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        String keyword = (String) params.get("keyword");
        boolean showOnly = !Boolean.FALSE.equals(params.get("showOnly"));
        return expressCarrierService.listCarriers(keyword, showOnly).map(MallJson::expressCarriers);
    }

    private Future<JsonObject> listMyAddresses(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        return memberAddressService.listAddresses(MallHttpSupport.memberScope(principal), principal.id())
                .map(MallJson::memberAddressList);
    }

    private Future<JsonObject> createMyAddress(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        return memberAddressService.createAddress(MallHttpSupport.memberScope(principal), principal.id(),
                MallHttpSupport.parseAddressCommand(body)).map(MallJson::memberAddress);
    }

    private Future<JsonObject> updateMyAddress(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        long addressId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        return memberAddressService.updateAddress(MallHttpSupport.memberScope(principal), principal.id(), addressId,
                MallHttpSupport.parseAddressCommand(body)).map(MallJson::memberAddress);
    }

    private Future<JsonObject> deleteMyAddress(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        long addressId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return memberAddressService.deleteAddress(MallHttpSupport.memberScope(principal), principal.id(), addressId)
                .map(MallJson::memberAddressList);
    }

    private Future<JsonObject> setDefaultMyAddress(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        long addressId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return memberAddressService.setDefaultAddress(MallHttpSupport.memberScope(principal), principal.id(), addressId)
                .map(MallJson::memberAddress);
    }

    private Future<JsonObject> listMyFavorites(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return favoriteService.listMyFavorites(MallHttpSupport.memberScope(principal), principal.id(), page, pageSize)
                .map(MallJson::spuPage);
    }

    private Future<JsonObject> getFavoriteStatus(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        long spuId = MallHttpSupport.parsePositiveId(ctx.pathParam("spuId"));
        return favoriteService.isFavorited(MallHttpSupport.memberScope(principal), principal.id(), spuId)
                .map(fav -> MallJson.favoriteStatus(spuId, fav));
    }

    private Future<JsonObject> addFavorite(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        long spuId = MallHttpSupport.parsePositiveId(ctx.pathParam("spuId"));
        return favoriteService.addFavorite(MallHttpSupport.memberScope(principal), principal.id(), spuId)
                .map(fav -> MallJson.favoriteStatus(spuId, fav));
    }

    private Future<JsonObject> removeFavorite(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        long spuId = MallHttpSupport.parsePositiveId(ctx.pathParam("spuId"));
        return favoriteService.removeFavorite(MallHttpSupport.memberScope(principal), principal.id(), spuId)
                .map(fav -> MallJson.favoriteStatus(spuId, fav));
    }

    private Future<JsonObject> presignMemberMedia(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        return mediaService.presignUpload(
                        MallHttpSupport.memberScope(principal),
                        MediaOwnerType.MEMBER,
                        principal.id(),
                        body.getString("fileName"),
                        body.getString("contentType"),
                        body.getLong("sizeBytes"),
                        body.getString("bizFolder"))
                .map(MallJson::presignedUpload);
    }

    private Future<JsonObject> confirmMemberMedia(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        return mediaService.confirmPresignedUpload(
                        MallHttpSupport.memberScope(principal),
                        MediaOwnerType.MEMBER,
                        principal.id(),
                        body.getString("objectKey"),
                        body.getString("fileName"))
                .map(MallJson::mediaAsset);
    }

    private MallScope mediaScope(RoutingContext ctx) {
        return MallHttpSupport.adminScope(ctx, MallHttpSupport.requireAdminPrincipal(ctx));
    }

    private Future<JsonObject> adminListMediaLibrary(RoutingContext ctx) {
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        return mediaService.library(mediaScope(ctx), (String) params.get("keyword"), (String) params.get("category"),
                ((Number) params.getOrDefault("page", 1)).intValue());
    }

    private Future<JsonObject> adminPresignMedia(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        return mediaService.presignUpload(
                        MallHttpSupport.adminScope(ctx, principal),
                        MediaOwnerType.ADMIN,
                        principal.id(),
                        body.getString("fileName"),
                        body.getString("contentType"),
                        body.getLong("sizeBytes"),
                        body.getString("bizFolder"))
                .map(MallJson::presignedUpload);
    }

    private Future<JsonObject> adminConfirmMedia(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        return mediaService.confirmPresignedUpload(
                        MallHttpSupport.adminScope(ctx, principal),
                        MediaOwnerType.ADMIN,
                        principal.id(),
                        body.getString("objectKey"),
                        body.getString("fileName"))
                .map(MallJson::mediaAsset);
    }
}
