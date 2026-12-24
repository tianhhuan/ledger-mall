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

final class MallLayoutHandlers {
    private final HomeLayoutService layouts;
    private final Redis redis;
    private final String prefix;

    MallLayoutHandlers(Pool pool, Redis redis, String prefix) {
        this.layouts = new HomeLayoutService(pool);
        this.redis = redis;
        this.prefix = (prefix.endsWith(":") ? prefix : prefix + ":") + "mall:layout:";
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.of(
                "mallGetHomeLayout", this::live,
                "mallPreviewHomeLayout", this::preview,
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

    private Future<JsonObject> ticket(RoutingContext ctx) {
        String tenant = admin(ctx).tenantId();
        int version = body(ctx).getInteger("version");
        String ticket = UUID.randomUUID().toString().replace("-", "");
        return layouts.draft(tenant, 0, version).compose(draft -> redis.send(Request.cmd(Command.SET)
                .arg(prefix + tenant + ":0:preview:" + ticket).arg(Integer.toString(version)).arg("EX").arg("300"))
                .map(new JsonObject().put("ticket", ticket).put("expiresAt", MallJson.utc(Instant.now().plusSeconds(300)))));
    }

    private Future<JsonObject> preview(RoutingContext ctx) {
        ctx.response().putHeader("Cache-Control", "private, no-store");
        String tenant = storefrontScope(ctx).tenantId();
        String ticket = body(ctx).getString("ticket");
        if (!ticket.matches("[0-9a-f]{32}")) throw ApiException.missing();
        return redis.send(Request.cmd(Command.GET).arg(prefix + tenant + ":0:preview:" + ticket)).compose(version -> {
            if (version == null) throw ApiException.missing();
            return layouts.draft(tenant, 0, version.toInteger());
        });
    }

    private Future<JsonObject> live(RoutingContext ctx) {
        ctx.response().putHeader("Cache-Control", "no-store");
        String tenant = storefrontScope(ctx).tenantId();
        // Never cache the mutable pointer or a preview. A late cache fill can only populate its own revision.
        return layouts.liveVersion(tenant, 0).compose(version -> {
            if (version == 0) return layouts.live(tenant, 0, 0);
            String key = prefix + tenant + ":0:live:" + version;
            return redis.send(Request.cmd(Command.GET).arg(key)).map(r -> r == null ? null : new JsonObject(r.toString()))
                    .recover(err -> Future.succeededFuture()).compose(cached -> {
                        if (cached != null) return Future.succeededFuture(cached);
                        return layouts.live(tenant, 0, version).compose(view -> redis.send(Request.cmd(Command.SET)
                                .arg(key).arg(view.encode()).arg("EX").arg("600")).map(view).recover(err -> Future.succeededFuture(view)));
                    });
        });
    }
}
