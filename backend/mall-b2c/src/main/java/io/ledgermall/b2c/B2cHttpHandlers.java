package io.ledgermall.b2c;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

final class B2cHttpHandlers {
    private static final String MALL_MEMBER_REALM = "mall-member";

    private final B2cLoyaltyService loyaltyService;

    B2cHttpHandlers(B2cLoyaltyService loyaltyService) {
        this.loyaltyService = Objects.requireNonNull(loyaltyService, "loyaltyService");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        Map<String, Function<RoutingContext, Future<?>>> ops = Map.ofEntries(
                Map.entry("mallB2cAdminListTiers", this::adminListTiers),
                Map.entry("mallB2cAdminUpdateTier", this::adminUpdateTier),
                Map.entry("mallB2cAdminGetMemberLoyalty", this::adminGetMemberLoyalty),
                Map.entry("mallB2cAdminAdjustMemberPoints", this::adminAdjustMemberPoints),
                Map.entry("mallB2cGetMyLoyalty", this::getMyLoyalty),
                Map.entry("mallB2cListMyPointsLedger", this::listMyPointsLedger),
                Map.entry("mallB2cRedeemCoupon", this::redeemCoupon),
                Map.entry("mallB2cAdminListCheckinRules", this::adminListCheckinRules),
                Map.entry("mallB2cAdminCreateCheckinRule", this::adminCreateCheckinRule),
                Map.entry("mallB2cGetMyCheckinStatus", this::getMyCheckinStatus),
                Map.entry("mallB2cCheckin", this::checkin),
                Map.entry("mallB2cListMyCheckinHistory", this::listMyCheckinHistory));
        return ops.entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> ctx -> Future.succeededFuture(ctx)
                        .compose(req -> entry.getValue().apply(req).map(val -> (Object) val))
                        .recover(B2cHttpHandlers::mapFailure)));
    }

    private Future<JsonObject> adminListTiers(RoutingContext ctx) {
        requireAdminPrincipal(ctx);
        return loyaltyService.listTiers(resolveTenant(ctx, ctx.get("principal"))).map(B2cJson::tierList);
    }

    private Future<JsonObject> adminUpdateTier(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        String tierCode = ctx.pathParam("tierCode");
        JsonObject body = ctx.get("jsonBody");
        return loyaltyService.updateTier(
                        resolveTenant(ctx, admin),
                        tierCode,
                        body.getString("tierName"),
                        body.getLong("minGrowthValue"),
                        body.getInteger("pointsRateBps"),
                        body.getInteger("sortOrder"),
                        body.getString("status"))
                .map(B2cJson::tier);
    }

    private Future<JsonObject> adminGetMemberLoyalty(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        long memberId = parsePositiveId(ctx.pathParam("memberId"), "memberId");
        MallScope scope = MallScope.adminPlatform(resolveTenant(ctx, admin), admin.id());
        return loyaltyService.getMemberLoyalty(scope, memberId).map(B2cJson::loyaltyProfile);
    }

    private Future<JsonObject> adminAdjustMemberPoints(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        long memberId = parsePositiveId(ctx.pathParam("memberId"), "memberId");
        JsonObject body = ctx.get("jsonBody");
        MallScope scope = MallScope.adminPlatform(resolveTenant(ctx, admin), admin.id());
        return loyaltyService.adjustPoints(
                        scope,
                        memberId,
                        body.getString("idempotencyKey"),
                        body.getLong("deltaPoints"),
                        body.getLong("growthDelta", 0L),
                        body.getString("remark"))
                .map(B2cJson::adjustResult);
    }

    private Future<JsonObject> getMyLoyalty(RoutingContext ctx) {
        AuthPrincipal member = requireMemberPrincipal(ctx);
        MallScope scope = memberScope(ctx, member);
        return loyaltyService.getMemberLoyalty(scope, member.id()).map(B2cJson::loyaltyProfile);
    }

    private Future<JsonObject> listMyPointsLedger(RoutingContext ctx) {
        AuthPrincipal member = requireMemberPrincipal(ctx);
        MallScope scope = memberScope(ctx, member);
        Map<String, Object> params = ctx.get("parameters");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return loyaltyService.listMemberPointsLedger(scope, member.id(), page, pageSize)
                .map(B2cJson::pointsLedgerPage);
    }

    private Future<JsonObject> redeemCoupon(RoutingContext ctx) {
        AuthPrincipal member = requireMemberPrincipal(ctx);
        MallScope scope = memberScope(ctx, member);
        JsonObject body = ctx.get("jsonBody");
        long templateId = parsePositiveId(body.getString("templateId"), "templateId");
        long pointsCost = body.getLong("pointsCost");
        return loyaltyService.redeemCoupon(
                        scope,
                        member.id(),
                        body.getString("idempotencyKey"),
                        templateId,
                        pointsCost)
                .map(B2cJson::redeemResult);
    }

    private Future<JsonObject> adminListCheckinRules(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        return loyaltyService.listCheckinRules(resolveTenant(ctx, admin)).map(B2cJson::checkinRuleList);
    }

    private Future<JsonObject> adminCreateCheckinRule(RoutingContext ctx) {
        AuthPrincipal admin = requireAdminPrincipal(ctx);
        JsonObject body = ctx.get("jsonBody");
        String rawEffective = body.getString("effectiveFrom");
        if (rawEffective == null || rawEffective.isBlank()) {
            throw ApiException.invalid("effectiveFrom", "effectiveFrom is required");
        }
        java.time.Instant effectiveFrom;
        try {
            effectiveFrom = java.time.Instant.parse(rawEffective.strip());
        } catch (RuntimeException bad) {
            throw ApiException.invalid("effectiveFrom", "Invalid UTC timestamp: " + rawEffective);
        }
        Long basePoints = body.getLong("basePoints");
        Integer cycleDays = body.getInteger("cycleDays");
        Long bonus = body.getLong("cycleBonusPoints");
        if (basePoints == null) throw ApiException.invalid("basePoints", "basePoints is required");
        if (cycleDays == null) throw ApiException.invalid("cycleDays", "cycleDays is required");
        if (bonus == null) throw ApiException.invalid("cycleBonusPoints", "cycleBonusPoints is required");
        return loyaltyService.createCheckinRule(resolveTenant(ctx, admin), admin.id(), effectiveFrom,
                        body.getString("timezone"), basePoints, cycleDays, bonus, body.getString("status"))
                .map(B2cJson::checkinRule);
    }

    private Future<JsonObject> getMyCheckinStatus(RoutingContext ctx) {
        AuthPrincipal member = requireMemberPrincipal(ctx);
        MallScope scope = memberScope(ctx, member);
        return loyaltyService.getCheckinStatus(scope, member.id()).map(B2cJson::checkinStatus);
    }

    private Future<JsonObject> checkin(RoutingContext ctx) {
        AuthPrincipal member = requireMemberPrincipal(ctx);
        MallScope scope = memberScope(ctx, member);
        return loyaltyService.checkin(scope, member.id()).map(B2cJson::checkinResult);
    }

    private Future<JsonObject> listMyCheckinHistory(RoutingContext ctx) {
        AuthPrincipal member = requireMemberPrincipal(ctx);
        MallScope scope = memberScope(ctx, member);
        Map<String, Object> params = ctx.get("parameters");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return loyaltyService.listCheckinHistory(scope, member.id(), page, pageSize)
                .map(B2cJson::checkinRecordPage);
    }

    private static AuthPrincipal requireAdminPrincipal(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal == null || !"admin".equals(principal.realm())) {
            throw ApiException.unauthorized();
        }
        return principal;
    }

    private static AuthPrincipal requireMemberPrincipal(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal == null || !MALL_MEMBER_REALM.equals(principal.realm())) {
            throw ApiException.unauthorized();
        }
        return principal;
    }

    private static MallScope memberScope(RoutingContext ctx, AuthPrincipal member) {
        String channelStr = member.tenantScope() != null ? member.tenantScope().channel() : null;
        MallChannel channel = MallChannel.H5;
        if (channelStr != null && !channelStr.isBlank()) {
            try {
                channel = MallChannel.valueOf(channelStr);
            } catch (IllegalArgumentException ignored) {
                channel = MallChannel.H5;
            }
        }
        return MallScope.customer(resolveTenant(ctx, member), channel, member.id());
    }

    private static String resolveTenant(RoutingContext ctx, AuthPrincipal principal) {
        String explicit = ctx == null ? null : ctx.get("mallTenantId");
        String header = ctx == null ? null : ctx.request().getHeader("X-Tenant-Id");
        long scopeTenantId = (principal != null && principal.tenantScope() != null)
                ? principal.tenantScope().tenantId() : 0L;
        return MallScope.resolveTenantId(explicit, header, scopeTenantId);
    }

    private static long parsePositiveId(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid(field, field + " is required");
        }
        try {
            long id = Long.parseLong(raw.strip());
            if (id <= 0L) {
                throw ApiException.invalid(field, field + " must be positive");
            }
            return id;
        } catch (NumberFormatException bad) {
            throw ApiException.invalid(field, "Invalid " + field + ": " + raw);
        }
    }

    private static <T> Future<T> mapFailure(Throwable failure) {
        if (failure instanceof ApiException api) {
            return Future.failedFuture(api);
        }
        if (failure instanceof MallException mall) {
            ApiException mapped = switch (mall.code()) {
                case INVALID_ARGUMENT -> ApiException.invalid(mall.field(), mall.getMessage());
                case MERCHANT_SCOPE_DENIED -> new ApiException(403, "MALL_" + mall.code().name(), mall.getMessage());
                case MEMBER_NOT_FOUND, COUPON_TEMPLATE_NOT_FOUND, COUPON_NOT_FOUND ->
                        new ApiException(404, "MALL_" + mall.code().name(), mall.getMessage());
                default -> new ApiException(409, "MALL_" + mall.code().name(), mall.getMessage());
            };
            return Future.failedFuture(mapped);
        }
        return Future.failedFuture(failure);
    }
}
