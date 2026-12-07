package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.core.model.NotificationMessage;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.service.NotificationService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class MallNotificationHandlers {

    private final NotificationService notificationService;

    MallNotificationHandlers(NotificationService notificationService) {
        this.notificationService = Objects.requireNonNull(notificationService, "notificationService");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallGetNotificationUnreadCount", this::mallGetUnreadCount),
                Map.entry("mallListNotifications", this::mallList),
                Map.entry("mallMarkNotificationRead", this::mallMarkRead),
                Map.entry("mallMarkAllNotificationsRead", this::mallMarkAllRead),
                Map.entry("mallAdminGetNotificationUnreadCount", this::adminGetUnreadCount),
                Map.entry("mallAdminListNotifications", this::adminList),
                Map.entry("mallAdminMarkNotificationRead", this::adminMarkRead),
                Map.entry("mallAdminMarkAllNotificationsRead", this::adminMarkAllRead)
        );
    }

    private Future<JsonObject> mallGetUnreadCount(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        return notificationService.countUnread(
                        principal.mallTenantId(), NotificationService.REALM_MALL, principal.id())
                .map(count -> new JsonObject().put("unreadCount", count));
    }

    private Future<JsonObject> mallList(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        return listForRecipient(ctx, principal.mallTenantId(), NotificationService.REALM_MALL, principal.id());
    }

    private Future<JsonObject> mallMarkRead(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        long notificationId = MallHttpSupport.parsePositiveId(ctx.pathParam("notificationId"));
        return notificationService.markRead(
                        principal.mallTenantId(), NotificationService.REALM_MALL, principal.id(), notificationId)
                .map(MallNotificationHandlers::toJson);
    }

    private Future<JsonObject> mallMarkAllRead(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        return markAllReadForRecipient(ctx, principal.mallTenantId(), NotificationService.REALM_MALL, principal.id());
    }

    private Future<JsonObject> adminGetUnreadCount(RoutingContext ctx) {
        AuthPrincipal admin = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, admin);
        return notificationService.countUnread(tenantId, NotificationService.REALM_ADMIN, admin.id())
                .map(count -> new JsonObject().put("unreadCount", count));
    }

    private Future<JsonObject> adminList(RoutingContext ctx) {
        AuthPrincipal admin = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, admin);
        return listForRecipient(ctx, tenantId, NotificationService.REALM_ADMIN, admin.id());
    }

    private Future<JsonObject> adminMarkRead(RoutingContext ctx) {
        AuthPrincipal admin = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, admin);
        long notificationId = MallHttpSupport.parsePositiveId(ctx.pathParam("notificationId"));
        return notificationService.markRead(tenantId, NotificationService.REALM_ADMIN, admin.id(), notificationId)
                .map(MallNotificationHandlers::toJson);
    }

    private Future<JsonObject> adminMarkAllRead(RoutingContext ctx) {
        AuthPrincipal admin = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, admin);
        return markAllReadForRecipient(ctx, tenantId, NotificationService.REALM_ADMIN, admin.id());
    }

    private Future<JsonObject> listForRecipient(
            RoutingContext ctx, String tenantId, String realm, long recipientId) {
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Object rawUnread = params.get("unreadOnly");
        Boolean unreadOnly = rawUnread instanceof Boolean b
                ? b
                : (rawUnread == null ? null : parseOptionalBoolean(rawUnread.toString(), "unreadOnly"));
        String eventType = (String) params.get("eventType");
        return notificationService.listMessages(tenantId, realm, recipientId, unreadOnly, eventType, page, pageSize)
                .map(MallNotificationHandlers::toPageJson);
    }

    private Future<JsonObject> markAllReadForRecipient(
            RoutingContext ctx, String tenantId, String realm, long recipientId) {
        JsonObject body = ctx.body() == null ? null : ctx.body().asJsonObject();
        String eventType = body == null ? null : body.getString("eventType");
        return notificationService.markAllRead(tenantId, realm, recipientId, eventType)
                .map(updated -> new JsonObject().put("updatedCount", updated));
    }

    private static Boolean parseOptionalBoolean(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if ("true".equalsIgnoreCase(trimmed)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(trimmed)) {
            return Boolean.FALSE;
        }
        throw ApiException.invalid(field, field + " must be true or false");
    }

    private static JsonObject toPageJson(PageResult<NotificationMessage> page) {
        return MallJson.page(page, MallNotificationHandlers::toJson);
    }

    private static JsonObject toJson(NotificationMessage msg) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(msg.id()))
                .put("recipientRealm", msg.recipientRealm())
                .put("recipientId", Long.toUnsignedString(msg.recipientId()))
                .put("eventType", msg.eventType())
                .put("bizNo", msg.bizNo())
                .put("title", msg.title())
                .put("content", msg.content())
                .put("payload", msg.payload())
                .put("read", msg.read())
                .put("readAt", msg.readAt() == null ? null : MallJson.utc(msg.readAt()))
                .put("createdAt", msg.createdAt() == null ? null : MallJson.utc(msg.createdAt()));
    }
}
