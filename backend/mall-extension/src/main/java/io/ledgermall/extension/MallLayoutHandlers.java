package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.ledgermall.core.internal.HomeLayoutService;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Redis;
import io.vertx.redis.client.Request;
import io.vertx.sqlclient.Pool;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static io.ledgermall.extension.MallHttpSupport.*;

/**
 * Platform (merchant_id = 0) home layout plus the public shop layout readers.
 * Merchant-scoped writes live in the B2B2C module, but both share the same
 * service, Redis key space and ticket semantics keyed by (tenant, shop).
 */
final class MallLayoutHandlers {
    private final HomeLayoutService layouts;
    private final Redis redis;
    private final String prefix;

    MallLayoutHandlers(Pool pool, Redis redis, String prefix) {
        this.layouts = new HomeLayoutService(pool);
        this.redis = redis;
        this.prefix = HomeLayoutService.layoutPrefix(prefix);
    }

    HomeLayoutService service() {
        return layouts;
    }

    String ticketKey(String tenant, long shop, String ticket) {
        return HomeLayoutService.previewKey(prefix, tenant, shop, ticket);
    }

    String liveKey(String tenant, long shop, int version) {
        return HomeLayoutService.liveKey(prefix, tenant, shop, version);
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.of(
                "mallGetHomeLayout", this::live,
                "mallPreviewHomeLayout", this::preview,
                "mallGetShopHomeLayout", this::shopLive,
                "mallPreviewShopHomeLayout", this::shopPreview,
                "mallAdminGetHomeLayout", ctx -> layouts.state(admin(ctx), 0),
                "mallAdminSaveHomeLayout", ctx -> layouts.save(admin(ctx), 0, body(ctx).getInteger("version"), body(ctx).getJsonObject("document")),
                "mallAdminIssueLayoutTicket", this::ticket,
                "mallAdminPublishHomeLayout", ctx -> layouts.publish(admin(ctx), 0, body(ctx).getInteger("version"),
                        body(ctx).getInteger("liveVersion"), body(ctx).getInteger("restoreVersion")));
    }

    private MallScope admin(RoutingContext ctx) {
        ctx.response().putHeader("Cache-Control", "private, no-store");
        MallScope scope = adminScope(ctx, requireAdminPrincipal(ctx));
        if (!scope.isAdminPlatform()) throw new ApiException(403, "FORBIDDEN", "Platform only");
        return scope;
    }

    private static long shopId(RoutingContext ctx) {
        String raw = ctx.pathParam("merchantId");
        try {
            long parsed = Long.parseLong(raw);
            if (parsed > 0 && raw.equals(Long.toString(parsed))) return parsed;
        } catch (NumberFormatException ignored) { }
        throw new ApiException(404, "NOT_FOUND", "Resource not found");
    }

    private Future<JsonObject> ticket(RoutingContext ctx) {
        return ticketFor(ctx, admin(ctx).tenantId(), 0);
    }

    Future<JsonObject> ticketFor(RoutingContext ctx, String tenant, long shop) {
        int version = body(ctx).getInteger("version");
        String ticket = UUID.randomUUID().toString().replace("-", "");
        return layouts.draft(tenant, shop, version).compose(draft -> redis.send(Request.cmd(Command.SET)
                .arg(ticketKey(tenant, shop, ticket)).arg(Integer.toString(version)).arg("EX").arg("300"))
                .map(new JsonObject().put("ticket", ticket).put("expiresAt", MallJson.utc(Instant.now().plusSeconds(300)))));
    }

    private Future<JsonObject> preview(RoutingContext ctx) {
        return previewFor(ctx, storefrontScope(ctx).tenantId(), 0);
    }

    private Future<JsonObject> shopPreview(RoutingContext ctx) {
        return previewFor(ctx, storefrontScope(ctx).tenantId(), shopId(ctx));
    }

    Future<JsonObject> previewFor(RoutingContext ctx, String tenant, long shop) {
        ctx.response().putHeader("Cache-Control", "private, no-store");
        String ticket = body(ctx).getString("ticket");
        if (ticket == null || !ticket.matches("[0-9a-f]{32}")) throw ApiException.missing();
        return redis.send(Request.cmd(Command.GET).arg(ticketKey(tenant, shop, ticket))).compose(version -> {
            if (version == null) throw ApiException.missing();
            return layouts.draft(tenant, shop, version.toInteger());
        });
    }

    private Future<JsonObject> live(RoutingContext ctx) {
        return liveFor(ctx, storefrontScope(ctx).tenantId(), 0);
    }

    private Future<JsonObject> shopLive(RoutingContext ctx) {
        return liveFor(ctx, storefrontScope(ctx).tenantId(), shopId(ctx));
    }

    Future<JsonObject> liveFor(RoutingContext ctx, String tenant, long shop) {
        ctx.response().putHeader("Cache-Control", "no-store");
        // Never cache the mutable pointer or a preview. A late cache fill can only populate its own revision.
        return layouts.liveVersion(tenant, shop).compose(version -> {
            if (version == 0) return layouts.live(tenant, shop, 0);
            String key = liveKey(tenant, shop, version);
            return redis.send(Request.cmd(Command.GET).arg(key)).map(r -> r == null ? null : new JsonObject(r.toString()))
                    .recover(err -> Future.succeededFuture()).compose(cached -> {
                        if (cached != null) return Future.succeededFuture(cached);
                        return layouts.live(tenant, shop, version).compose(view -> redis.send(Request.cmd(Command.SET)
                                .arg(key).arg(view.encode()).arg("EX").arg("600")).map(view).recover(err -> Future.succeededFuture(view)));
                    });
        });
    }
}
