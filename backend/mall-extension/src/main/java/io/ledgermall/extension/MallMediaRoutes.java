package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.adminplatform.api.ExtensionContext;
import io.adminplatform.api.RealmAuthenticator;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MediaOwnerType;
import io.ledgermall.core.service.MallCoreJson;
import io.ledgermall.core.service.MediaMagicValidator;
import io.ledgermall.core.service.MediaService;
import io.ledgermall.core.service.MediaStreamReader;
import io.ledgermall.core.spi.ObjectStoragePort;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import java.util.List;
import java.util.Objects;

/**
 * Pure async non-disk streaming upload & object delivery routes bypassing HttpVerticle's temp-disk BodyHandler.
 */
final class MallMediaRoutes {
    private static final long MAX_BYTES = MediaMagicValidator.DEFAULT_MAX_SIZE_BYTES;

    private final ExtensionContext extensionContext;
    private final MediaService mediaService;
    private final ObjectStoragePort objectStorage;

    MallMediaRoutes(ExtensionContext extensionContext, MediaService mediaService, ObjectStoragePort objectStorage) {
        this.extensionContext = Objects.requireNonNull(extensionContext, "extensionContext");
        this.mediaService = Objects.requireNonNull(mediaService, "mediaService");
        this.objectStorage = Objects.requireNonNull(objectStorage, "objectStorage");
    }

    void register(Router rootRouter) {
        rootRouter.post("/api/v1/mall/media/stream-upload").handler(this::handleMemberStreamUpload);
        rootRouter.post("/api/v1/mall/admin/media/stream-upload").handler(this::handleAdminStreamUpload);
        if (objectStorage instanceof InMemoryObjectStorage memStorage) {
            rootRouter.put("/api/v1/mall/media/presigned-upload/:token")
                    .handler(ctx -> handleInMemoryPresignedPut(ctx, memStorage));
        }
        rootRouter.get("/api/v1/mall/media/objects/*").handler(this::handleReadObject);
    }

    private void handleMemberStreamUpload(RoutingContext ctx) {
        ctx.request().pause();
        authenticate(ctx, "mallBearerAuth", MallPrincipal.REALM, null)
                .compose(principal -> {
                    MallChannel channel = resolveChannel(principal);
                    String tenantId = MallScope.resolveTenantId(
                            ctx.get("mallTenantId"), ctx.request().getHeader("X-Tenant-Id"),
                            principal.tenantScope() != null ? principal.tenantScope().tenantId() : 0L);
                    MallScope scope = MallScope.customer(tenantId, channel, principal.id());
                    return MediaStreamReader.readIntoMemory(ctx.request(), MAX_BYTES).compose(data -> mediaService.streamUpload(
                            scope,
                            MediaOwnerType.MEMBER,
                            principal.id(),
                            resolveFileName(ctx),
                            ctx.request().getHeader("Content-Type"),
                            data,
                            ctx.request().getParam("bizFolder")));
                })
                .onSuccess(asset -> replyJson(ctx, 201, MallCoreJson.mediaAsset(asset)))
                .onFailure(err -> replyFailure(ctx, err));
    }

    private void handleAdminStreamUpload(RoutingContext ctx) {
        ctx.request().pause();
        authenticate(ctx, "bearerAuth", "admin", "mall:media:write")
                .compose(principal -> {
                    String tenantId = MallScope.resolveTenantId(
                            ctx.get("mallTenantId"), ctx.request().getHeader("X-Tenant-Id"),
                            principal.tenantScope() != null ? principal.tenantScope().tenantId() : 0L);
                    MallScope scope = MallScope.adminPlatform(tenantId, principal.id());
                    return MediaStreamReader.readIntoMemory(ctx.request(), MAX_BYTES).compose(data -> mediaService.streamUpload(
                            scope,
                            MediaOwnerType.ADMIN,
                            principal.id(),
                            resolveFileName(ctx),
                            ctx.request().getHeader("Content-Type"),
                            data,
                            ctx.request().getParam("bizFolder")));
                })
                .onSuccess(asset -> replyJson(ctx, 201, MallCoreJson.mediaAsset(asset)))
                .onFailure(err -> replyFailure(ctx, err));
    }

    private void handleInMemoryPresignedPut(RoutingContext ctx, InMemoryObjectStorage memStorage) {
        ctx.request().pause();
        String token = ctx.pathParam("token");
        InMemoryObjectStorage.PresignedTicket ticket = memStorage.consumeTicket(token);
        if (ticket == null) {
            replyFailure(ctx, ApiException.invalid("token", "Invalid or expired presigned upload token"));
            return;
        }
        MediaStreamReader.readIntoMemory(ctx.request(), ticket.maxSizeBytes()).compose(data -> {
            try {
                var detected = MediaMagicValidator.validateBytes(
                        data, ctx.request().getHeader("Content-Type"), ticket.maxSizeBytes());
                return memStorage.putObject(ticket.objectKey(), detected.contentType(), data);
            } catch (MallException ex) {
                return Future.failedFuture(ex);
            }
        }).onSuccess(stored -> replyJson(ctx, 200, new JsonObject()
                .put("objectKey", stored.objectKey())
                .put("publicUrl", stored.publicUrl())
                .put("sizeBytes", stored.sizeBytes())))
          .onFailure(err -> replyFailure(ctx, err));
    }

    private void handleReadObject(RoutingContext ctx) {
        String prefix = "/api/v1/mall/media/objects/";
        String path = ctx.normalizedPath();
        if (!path.startsWith(prefix) || path.length() <= prefix.length()) {
            ctx.fail(ApiException.missing());
            return;
        }
        String key = path.substring(prefix.length());
        objectStorage.getObject(key)
                .onSuccess(blob -> ctx.response()
                        .setStatusCode(200)
                        .putHeader("Content-Type", blob.contentType())
                        .putHeader("X-Content-Type-Options", "nosniff")
                        .putHeader("Cache-Control", "public, max-age=86400")
                        .end(blob.data()))
                .onFailure(err -> replyFailure(ctx, ApiException.missing()));
    }

    private Future<AuthPrincipal> authenticate(RoutingContext ctx, String scheme, String expectedRealm,
                                               String requiredPermission) {
        RealmAuthenticator authenticator = extensionContext.getAuthenticator(scheme).orElse(null);
        if (authenticator == null) {
            return Future.failedFuture(new ApiException(
                    500, "INTERNAL_ERROR", "Authentication scheme is not configured: " + scheme));
        }
        List<String> headers = ctx.request().headers().getAll("Authorization");
        if (headers.size() != 1 || !headers.getFirst().matches("(?i:Bearer) [A-Za-z0-9_.-]+")) {
            return Future.failedFuture(ApiException.unauthorized());
        }
        return authenticator.authenticate(ctx, headers.getFirst().substring(7)).compose(principal -> {
            if (principal == null || (expectedRealm != null && !expectedRealm.equals(principal.realm()))) {
                return Future.failedFuture(ApiException.unauthorized());
            }
            if (requiredPermission != null && !principal.permits(requiredPermission)) {
                return Future.failedFuture(new ApiException(403, "FORBIDDEN", "Missing permission: " + requiredPermission));
            }
            return Future.succeededFuture(principal);
        });
    }

    private static String resolveFileName(RoutingContext ctx) {
        String name = ctx.request().getHeader("X-File-Name");
        if (name == null || name.isBlank()) {
            name = ctx.request().getParam("fileName");
        }
        return (name == null || name.isBlank()) ? "upload.bin" : name.strip();
    }

    private static MallChannel resolveChannel(AuthPrincipal member) {
        String ch = member.tenantScope() != null ? member.tenantScope().channel() : null;
        if (ch != null && !ch.isBlank()) {
            try {
                return MallChannel.valueOf(ch);
            } catch (IllegalArgumentException ignored) {
                return MallChannel.H5;
            }
        }
        return MallChannel.H5;
    }

    private static void replyJson(RoutingContext ctx, int statusCode, JsonObject body) {
        if (!ctx.response().ended() && !ctx.response().headWritten()) {
            ctx.response()
                    .setStatusCode(statusCode)
                    .putHeader("Content-Type", "application/json;charset=UTF-8")
                    .end(body.encode());
        }
    }

    private static void replyFailure(RoutingContext ctx, Throwable failure) {
        Throwable mapped = MallHttpHandlers.mapThrowable(failure);
        if (mapped instanceof ApiException apiEx) {
            replyJson(ctx, apiEx.status(), new JsonObject()
                    .put("code", apiEx.code())
                    .put("message", apiEx.getMessage()));
            return;
        }
        replyJson(ctx, 500, new JsonObject()
                .put("code", "INTERNAL_ERROR")
                .put("message", mapped.getMessage() == null ? "Internal error" : mapped.getMessage()));
    }
}
