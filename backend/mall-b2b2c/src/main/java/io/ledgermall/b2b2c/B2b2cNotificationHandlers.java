package io.ledgermall.b2b2c;

import io.adminplatform.api.ApiException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.NotificationMessage;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.service.NotificationService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class B2b2cNotificationHandlers {

    private static final DateTimeFormatter UTC_ISO = DateTimeFormatter.ISO_INSTANT;
    private final NotificationService notificationService;

    B2b2cNotificationHandlers(NotificationService notificationService) {
        this.notificationService = Objects.requireNonNull(notificationService, "notificationService");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallMerchantGetNotificationUnreadCount", this::getUnreadCount),
                Map.entry("mallMerchantListNotifications", this::list),
                Map.entry("mallMerchantMarkNotificationRead", this::markRead),
                Map.entry("mallMerchantMarkAllNotificationsRead", this::markAllRead)
        );
    }

    private Future<JsonObject> getUnreadCount(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        return notificationService.countUnread(
                        scope.tenantId(), NotificationService.REALM_MERCHANT, principal.merchantId())
                .map(count -> new JsonObject().put("unreadCount", count));
    }

    private Future<JsonObject> list(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Object rawUnread = params.get("unreadOnly");
        Boolean unreadOnly = rawUnread instanceof Boolean b
                ? b
                : (rawUnread == null ? null : parseOptionalBoolean(rawUnread.toString(), "unreadOnly"));
        String eventType = (String) params.get("eventType");
        return notificationService.listMessages(
                        scope.tenantId(), NotificationService.REALM_MERCHANT, principal.merchantId(),
                        unreadOnly, eventType, page, pageSize)
                .map(B2b2cNotificationHandlers::toPageJson);
    }

    private Future<JsonObject> markRead(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        long notificationId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("notificationId"));
        return notificationService.markRead(
                        scope.tenantId(), NotificationService.REALM_MERCHANT, principal.merchantId(), notificationId)
                .map(B2b2cNotificationHandlers::toJson);
    }

    private Future<JsonObject> markAllRead(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        JsonObject body = ctx.body() == null ? null : ctx.body().asJsonObject();
        String eventType = body == null ? null : body.getString("eventType");
        return notificationService.markAllRead(
                        scope.tenantId(), NotificationService.REALM_MERCHANT, principal.merchantId(), eventType)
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
        JsonArray items = new JsonArray();
        for (NotificationMessage item : page.items()) {
            items.add(toJson(item));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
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
                .put("readAt", msg.readAt() == null ? null : UTC_ISO.format(msg.readAt().atOffset(ZoneOffset.UTC)))
                .put("createdAt", msg.createdAt() == null ? null
                        : UTC_ISO.format(msg.createdAt().atOffset(ZoneOffset.UTC)));
    }
}
