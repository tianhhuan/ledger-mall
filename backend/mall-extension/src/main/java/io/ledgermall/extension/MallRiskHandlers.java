package io.ledgermall.extension;

import io.adminplatform.api.AuthPrincipal;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.time.Instant;
import java.util.Map;
import java.util.function.Function;

final class MallRiskHandlers {
    private final MallCaptchaService captchaService;
    private final MallRiskService riskService;
    private final MallRateLimiter rateLimiter;

    MallRiskHandlers(MallCaptchaService captchaService,
                     MallRiskService riskService,
                     MallRateLimiter rateLimiter) {
        this.captchaService = captchaService;
        this.riskService = riskService;
        this.rateLimiter = rateLimiter;
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.of(
                "mallIssueCaptcha", this::issueCaptcha,
                "mallVerifyCaptcha", this::verifyCaptcha,
                "mallGetCaptchaPolicy", this::getCaptchaPolicy,
                "mallAdminListRiskBlacklist", this::adminListBlacklist,
                "mallAdminUpsertRiskBlacklist", this::adminUpsertBlacklist,
                "mallAdminDeleteRiskBlacklist", this::adminDeleteBlacklist,
                "mallAdminGetRiskConfig", this::adminGetConfig,
                "mallAdminUpdateRiskConfig", this::adminUpdateConfig,
                "mallAdminGetRiskPolicies", this::adminGetPolicies);
    }

    private Future<JsonObject> issueCaptcha(RoutingContext ctx) {
        String tenantId = MallHttpSupport.resolveTenant(ctx, null);
        return riskService.getConfig(tenantId)
                .compose(cfg -> captchaService.issue(cfg.captchaTtlSeconds()));
    }

    private Future<JsonObject> verifyCaptcha(RoutingContext ctx) {
        JsonObject body = MallHttpSupport.body(ctx);
        String captchaId = body.getString("captchaId");
        String captchaCode = body.getString("captchaCode");
        return captchaService.requireValidCaptcha(captchaId, captchaCode)
                .map(ignored -> new JsonObject().put("verified", true));
    }

    private Future<JsonObject> getCaptchaPolicy(RoutingContext ctx) {
        String tenantId = MallHttpSupport.resolveTenant(ctx, null);
        return riskService.getConfig(tenantId)
                .map(MallRiskService.RiskConfig::toCaptchaPolicyJson);
    }

    private Future<JsonObject> adminListBlacklist(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, principal);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        String dimension = (String) params.get("dimension");
        String status = (String) params.get("status");
        String keyword = (String) params.get("keyword");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return riskService.listBlacklist(tenantId, dimension, status, keyword, page, pageSize);
    }

    private Future<JsonObject> adminUpsertBlacklist(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, principal);
        JsonObject body = MallHttpSupport.body(ctx);
        String dimension = body.getString("dimension");
        String targetValue = body.getString("targetValue");
        String reason = body.getString("reason");
        String status = body.getString("status");
        Instant effectiveAt = MallHttpSupport.parseOptionalInstant(body.getString("effectiveAt"), "effectiveAt");
        Instant expiresAt = MallHttpSupport.parseOptionalInstant(body.getString("expiresAt"), "expiresAt");
        return riskService.upsertBlacklist(
                tenantId, dimension, targetValue, reason, status, effectiveAt, expiresAt, principal.id());
    }

    private Future<JsonObject> adminDeleteBlacklist(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, principal);
        long id = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return riskService.deleteBlacklist(tenantId, id);
    }

    private Future<JsonObject> adminGetConfig(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, principal);
        return riskService.getConfig(tenantId).map(MallRiskService.RiskConfig::toJson);
    }

    private Future<JsonObject> adminUpdateConfig(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, principal);
        JsonObject body = MallHttpSupport.body(ctx);
        boolean registerCaptchaEnabled = Boolean.TRUE.equals(body.getBoolean("registerCaptchaEnabled"));
        boolean seckillCaptchaEnabled = Boolean.TRUE.equals(body.getBoolean("seckillCaptchaEnabled"));
        int loginFailCaptchaThreshold = body.getInteger("loginFailCaptchaThreshold");
        Integer loginFailWindowSeconds = body.getInteger("loginFailWindowSeconds");
        Integer captchaTtlSeconds = body.getInteger("captchaTtlSeconds");
        return riskService.updateConfig(
                        tenantId, registerCaptchaEnabled, seckillCaptchaEnabled,
                        loginFailCaptchaThreshold, loginFailWindowSeconds, captchaTtlSeconds, principal.id())
                .map(MallRiskService.RiskConfig::toJson);
    }

    private Future<JsonObject> adminGetPolicies(RoutingContext ctx) {
        MallHttpSupport.requireAdminPrincipal(ctx);
        return riskService.getAuditStats()
                .map(stats -> new JsonObject()
                        .put("enabled", rateLimiter.enabled())
                        .put("rateLimits", rateLimiter.policiesJson())
                        .put("stats", stats));
    }
}
