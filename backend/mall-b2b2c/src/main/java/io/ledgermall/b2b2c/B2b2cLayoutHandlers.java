package io.ledgermall.b2b2c;

import io.ledgermall.core.internal.HomeLayoutService;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Request;
import io.vertx.sqlclient.Pool;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * Merchant shop layout (Phase G5): the same G3/G4 draft, preview, publish and
 * rollback protocol as the platform editor, scoped to the authenticated
 * merchant_id. The merchant never supplies a shop id in the body; every write
 * derives the shop from the realm context so cross-merchant tampering is
 * impossible.
 */
final class B2b2cLayoutHandlers {
    private final HomeLayoutService layouts;
    private final io.vertx.redis.client.Redis redis;
    private final String prefix;

    B2b2cLayoutHandlers(Pool pool, io.vertx.redis.client.Redis redis, String redisPrefix) {
        this.layouts = new HomeLayoutService(pool);
        this.redis = Objects.requireNonNull(redis, "redis");
        this.prefix = HomeLayoutService.layoutPrefix(redisPrefix);
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.of(
                "mallMerchantGetHomeLayout", this::state,
                "mallMerchantSaveHomeLayout", this::save,
                "mallMerchantIssueLayoutTicket", this::ticket,
                "mallMerchantPublishHomeLayout", this::publish);
    }

    private Future<JsonObject> state(RoutingContext ctx) {
        MallScope scope = B2b2cHttpSupport.merchantScope(
                B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES));
        ctx.response().putHeader("Cache-Control", "private, no-store");
        return layouts.state(scope, scope.merchantId());
    }

    private Future<JsonObject> save(RoutingContext ctx) {
        MallScope scope = B2b2cHttpSupport.merchantScope(
                B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES));
        ctx.response().putHeader("Cache-Control", "private, no-store");
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return layouts.save(scope, scope.merchantId(), body.getInteger("version"), body.getJsonObject("document"));
    }

    private Future<JsonObject> ticket(RoutingContext ctx) {
        MallScope scope = B2b2cHttpSupport.merchantScope(
                B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES));
        ctx.response().putHeader("Cache-Control", "private, no-store");
        long shop = scope.merchantId();
        int version = B2b2cHttpSupport.body(ctx).getInteger("version");
        String tenant = scope.tenantId();
        String ticket = UUID.randomUUID().toString().replace("-", "");
        return layouts.draft(tenant, shop, version).compose(draft -> redis.send(Request.cmd(Command.SET)
                .arg(HomeLayoutService.previewKey(prefix, tenant, shop, ticket))
                .arg(Integer.toString(version)).arg("EX").arg("300"))
                .map(new JsonObject()
                        .put("ticket", ticket)
                        .put("expiresAt", DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX")
                                .withZone(ZoneOffset.UTC)
                                .format(Instant.now().plusSeconds(300).truncatedTo(java.time.temporal.ChronoUnit.MILLIS)))));
    }

    private Future<JsonObject> publish(RoutingContext ctx) {
        MallScope scope = B2b2cHttpSupport.merchantScope(
                B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES));
        ctx.response().putHeader("Cache-Control", "private, no-store");
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return layouts.publish(scope, scope.merchantId(), body.getInteger("version"),
                body.getInteger("liveVersion"), body.getInteger("restoreVersion"));
    }
}
