package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.core.command.ListMembersQuery;
import io.ledgermall.core.command.LoginMemberCommand;
import io.ledgermall.core.command.RegisterMemberCommand;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MemberStatus;
import io.ledgermall.core.service.MemberService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

final class MallHttpHandlers {
    private final MemberService memberService;
    private final MallRealmAuthenticator authenticator;

    MallHttpHandlers(MemberService memberService, MallRealmAuthenticator authenticator) {
        this.memberService = Objects.requireNonNull(memberService, "memberService");
        this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        Map<String, Function<RoutingContext, Future<?>>> operations = Map.of(
                "mallRegisterMember", this::register,
                "mallLoginMember", this::login,
                "mallLogoutMember", this::logout,
                "mallGetCurrentMember", this::currentMember,
                "mallListMembers", this::listMembers,
                "mallUpdateMemberStatus", this::updateMemberStatus);
        return operations.entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> ctx -> Future.succeededFuture(ctx)
                        .compose(req -> entry.getValue().apply(req).map(val -> (Object) val))
                        .recover(MallHttpHandlers::mapFailure)));
    }

    private Future<JsonObject> register(RoutingContext ctx) {
        JsonObject body = body(ctx);
        MallChannel channel = parseChannel(body.getString("channel"), MallChannel.H5);
        MallScope scope = MallScope.customer(MallScope.DEFAULT_TENANT, channel);
        return memberService.register(scope, new RegisterMemberCommand(
                body.getString("mobile"),
                body.getString("password"),
                body.getString("nickname"),
                channel)).map(MallJson::member);
    }

    private Future<JsonObject> login(RoutingContext ctx) {
        JsonObject body = body(ctx);
        MallChannel channel = parseChannel(body.getString("channel"), MallChannel.H5);
        MallScope scope = MallScope.customer(MallScope.DEFAULT_TENANT, channel);
        return memberService.authenticate(scope, new LoginMemberCommand(
                body.getString("mobile"),
                body.getString("password"),
                channel)).compose(member -> authenticator.issueSession(member, channel)
                .map(issued -> new JsonObject()
                        .put("tokenType", "Bearer")
                        .put("accessToken", issued.accessToken())
                        .put("expiresIn", issued.expiresInSeconds())
                        .put("member", MallJson.member(member))));
    }

    private Future<JsonObject> logout(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        return authenticator.revokeSession(principal.sessionId())
                .map(ignored -> new JsonObject().put("loggedOut", true));
    }

    private Future<JsonObject> currentMember(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        MallChannel channel = parseChannel(principal.tenantScope().channel(), MallChannel.H5);
        MallScope scope = MallScope.customer(principal.mallTenantId(), channel, principal.id());
        return memberService.getById(scope, principal.id()).map(MallJson::member);
    }

    private Future<JsonObject> listMembers(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String statusRaw = (String) params.get("status");
        MemberStatus status = statusRaw == null ? null : parseStatus(statusRaw);
        String mobile = (String) params.get("mobile");
        MallScope scope = MallScope.adminPlatform(MallScope.DEFAULT_TENANT, principal.id());
        return memberService.listMembers(scope, new ListMembersQuery(status, mobile, page, pageSize))
                .map(MallJson::memberPage);
    }

    private Future<JsonObject> updateMemberStatus(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long memberId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        MemberStatus targetStatus = parseStatus(body.getString("status"));
        MallScope scope = MallScope.adminPlatform(MallScope.DEFAULT_TENANT, principal.id());
        return memberService.updateStatus(scope, memberId, targetStatus).compose(updated -> {
            if (targetStatus == MemberStatus.FROZEN || targetStatus == MemberStatus.DISABLED) {
                return authenticator.revokeAllForMember(updated.id(), updated.tokenVersion())
                        .map(ignored -> MallJson.member(updated));
            }
            return Future.succeededFuture(MallJson.member(updated));
        });
    }

    private static MallPrincipal requireMallPrincipal(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal instanceof MallPrincipal mallPrincipal) {
            return mallPrincipal;
        }
        throw ApiException.unauthorized();
    }

    private static AuthPrincipal requireAdminPrincipal(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal == null || principal instanceof MallPrincipal) {
            throw ApiException.unauthorized();
        }
        return principal;
    }

    private static MallChannel parseChannel(String raw, MallChannel fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return MallChannel.valueOf(raw);
        } catch (IllegalArgumentException invalid) {
            throw ApiException.invalid("channel", "Unsupported channel: " + raw);
        }
    }

    private static MemberStatus parseStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid("status", "status is required");
        }
        try {
            return MemberStatus.valueOf(raw);
        } catch (IllegalArgumentException invalid) {
            throw ApiException.invalid("status", "Unsupported member status: " + raw);
        }
    }

    private static long parsePositiveId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id <= 0) {
                throw ApiException.missing();
            }
            return id;
        } catch (NumberFormatException bad) {
            throw ApiException.missing();
        }
    }

    private static JsonObject body(RoutingContext ctx) {
        return ctx.get("jsonBody");
    }

    private static Map<String, Object> parameters(RoutingContext ctx) {
        return ctx.get("parameters");
    }

    private static <T> Future<T> mapFailure(Throwable failure) {
        if (failure instanceof ApiException api) {
            return Future.failedFuture(api);
        }
        if (failure instanceof MallException mall) {
            ApiException mapped = switch (mall.code()) {
                case INVALID_ARGUMENT -> ApiException.invalid(mall.field(), mall.getMessage());
                case INVALID_CREDENTIALS -> new ApiException(401, "MALL_INVALID_CREDENTIALS", mall.getMessage());
                case MEMBER_FROZEN -> new ApiException(403, "MALL_MEMBER_FROZEN", mall.getMessage());
                case MERCHANT_SCOPE_DENIED -> new ApiException(403, "MALL_MERCHANT_SCOPE_DENIED", mall.getMessage());
                case MEMBER_NOT_FOUND, MERCHANT_NOT_FOUND -> new ApiException(404, "MALL_NOT_FOUND", mall.getMessage());
                case MEMBER_MOBILE_EXISTS, CONFLICT -> new ApiException(409, "MALL_CONFLICT", mall.getMessage());
                case UNBALANCED_SETTLEMENT, PROMO_ALLOCATION_MISMATCH ->
                        new ApiException(400, "MALL_" + mall.code().name(), mall.getMessage());
            };
            return Future.failedFuture(mapped);
        }
        return Future.failedFuture(failure);
    }
}
