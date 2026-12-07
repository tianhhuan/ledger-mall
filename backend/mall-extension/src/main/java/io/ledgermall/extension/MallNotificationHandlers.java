package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.core.model.NotificationDeliveryLog;
import io.ledgermall.core.model.NotificationMessage;
import io.ledgermall.core.model.NotificationTemplate;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.service.NotificationService;
import io.ledgermall.core.service.NotificationTemplateService;
import io.ledgermall.extension.MallNotificationDeliveryOpsService.ChannelStatus;
import io.ledgermall.extension.MallNotificationDeliveryOpsService.TestSendResult;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class MallNotificationHandlers {

    private final NotificationService notificationService;
    private final NotificationTemplateService templateService;
    private final MallNotificationDeliveryOpsService deliveryOpsService;

    MallNotificationHandlers(
            NotificationService notificationService,
            NotificationTemplateService templateService,
            MallNotificationDeliveryOpsService deliveryOpsService) {
        this.notificationService = Objects.requireNonNull(notificationService, "notificationService");
        this.templateService = Objects.requireNonNull(templateService, "templateService");
        this.deliveryOpsService = Objects.requireNonNull(deliveryOpsService, "deliveryOpsService");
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
                Map.entry("mallAdminMarkAllNotificationsRead", this::adminMarkAllRead),
                Map.entry("mallAdminListNotificationChannels", this::adminListChannels),
                Map.entry("mallAdminListNotificationTemplates", this::adminListTemplates),
                Map.entry("mallAdminUpsertNotificationTemplate", this::adminUpsertTemplate),
                Map.entry("mallAdminTestNotificationTemplate", this::adminTestTemplate),
                Map.entry("mallAdminListNotificationDeliveryLogs", this::adminListDeliveryLogs),
                Map.entry("mallAdminRetryNotificationDeliveryLog", this::adminRetryDeliveryLog)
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

    private Future<JsonObject> adminListChannels(RoutingContext ctx) {
        MallHttpSupport.requireAdminPrincipal(ctx);
        List<ChannelStatus> statuses = deliveryOpsService.listChannelStatuses();
        JsonArray items = new JsonArray();
        for (ChannelStatus st : statuses) {
            items.add(new JsonObject()
                    .put("channel", st.channel())
                    .put("provider", st.provider())
                    .put("configured", st.configured())
                    .put("sandboxMode", st.sandboxMode())
                    .put("maskedEndpoint", st.maskedEndpoint()));
        }
        return Future.succeededFuture(new JsonObject().put("items", items));
    }

    private Future<JsonObject> adminListTemplates(RoutingContext ctx) {
        AuthPrincipal admin = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, admin);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        String eventType = (String) params.get("eventType");
        String channel = (String) params.get("channel");
        return templateService.listTemplates(tenantId, eventType, channel)
                .map(list -> {
                    JsonArray items = new JsonArray();
                    for (NotificationTemplate tpl : list) {
                        items.add(toTemplateJson(tpl));
                    }
                    return new JsonObject().put("items", items);
                });
    }

    private Future<JsonObject> adminUpsertTemplate(RoutingContext ctx) {
        AuthPrincipal admin = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, admin);
        String eventType = ctx.pathParam("eventType");
        String channel = ctx.pathParam("channel");
        JsonObject body = MallHttpSupport.body(ctx);
        boolean enabled = Boolean.TRUE.equals(body.getBoolean("enabled"));
        String titleTemplate = body.getString("titleTemplate");
        String contentTemplate = body.getString("contentTemplate");
        String smsTemplateCode = body.getString("smsTemplateCode");
        String signName = body.getString("signName");
        String webhookTarget = body.getString("webhookTarget");
        String remark = body.getString("remark");
        return templateService.upsertTemplate(
                        tenantId, eventType, channel, enabled, titleTemplate, contentTemplate,
                        smsTemplateCode, signName, webhookTarget, remark)
                .map(MallNotificationHandlers::toTemplateJson);
    }

    private Future<JsonObject> adminTestTemplate(RoutingContext ctx) {
        AuthPrincipal admin = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, admin);
        String eventType = ctx.pathParam("eventType");
        String channel = ctx.pathParam("channel");
        JsonObject body = ctx.body() == null || ctx.body().asJsonObject() == null
                ? new JsonObject() : ctx.body().asJsonObject();
        String recipientRealm = body.getString("recipientRealm");
        long recipientId = admin.id();
        String rawRecipientId = body.getString("recipientId");
        if (rawRecipientId != null && !rawRecipientId.isBlank()) {
            recipientId = MallHttpSupport.parsePositiveId(rawRecipientId);
        }
        String target = body.getString("target");
        String bizNo = body.getString("bizNo");
        JsonObject variables = body.getJsonObject("variables");
        return deliveryOpsService.testSendTemplate(
                        tenantId, eventType, channel, recipientRealm, recipientId, target, bizNo, variables)
                .map(MallNotificationHandlers::toTestSendJson);
    }

    private Future<JsonObject> adminListDeliveryLogs(RoutingContext ctx) {
        AuthPrincipal admin = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, admin);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String channel = (String) params.get("channel");
        String status = (String) params.get("status");
        String eventType = (String) params.get("eventType");
        String bizNo = (String) params.get("bizNo");
        return templateService.listDeliveryLogs(tenantId, channel, status, eventType, bizNo, page, pageSize)
                .map(p -> MallJson.page(p, MallNotificationHandlers::toDeliveryLogJson));
    }

    private Future<JsonObject> adminRetryDeliveryLog(RoutingContext ctx) {
        AuthPrincipal admin = MallHttpSupport.requireAdminPrincipal(ctx);
        String tenantId = MallHttpSupport.resolveTenant(ctx, admin);
        long logId = MallHttpSupport.parsePositiveId(ctx.pathParam("logId"));
        return deliveryOpsService.retryDeliveryLog(tenantId, logId)
                .map(MallNotificationHandlers::toDeliveryLogJson);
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

    private static JsonObject toTemplateJson(NotificationTemplate tpl) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(tpl.id()))
                .put("eventType", tpl.eventType())
                .put("channel", tpl.channel())
                .put("enabled", tpl.enabled())
                .put("titleTemplate", tpl.titleTemplate())
                .put("contentTemplate", tpl.contentTemplate())
                .put("smsTemplateCode", tpl.smsTemplateCode())
                .put("signName", tpl.signName())
                .put("webhookTarget", tpl.webhookTarget())
                .put("remark", tpl.remark())
                .put("createdAt", tpl.createdAt() == null ? null : MallJson.utc(tpl.createdAt()))
                .put("updatedAt", tpl.updatedAt() == null ? null : MallJson.utc(tpl.updatedAt()));
    }

    private static JsonObject toTestSendJson(TestSendResult res) {
        return new JsonObject()
                .put("success", res.success())
                .put("channel", res.channel())
                .put("provider", res.provider())
                .put("latencyMs", res.latencyMs())
                .put("renderedTitle", res.renderedTitle())
                .put("renderedContent", res.renderedContent())
                .put("errorCode", res.errorCode())
                .put("errorMessage", res.errorMessage())
                .put("deliveryLogId", res.deliveryLogId());
    }

    private static JsonObject toDeliveryLogJson(NotificationDeliveryLog log) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(log.id()))
                .put("eventType", log.eventType())
                .put("channel", log.channel())
                .put("recipientRealm", log.recipientRealm())
                .put("recipientId", Long.toUnsignedString(log.recipientId()))
                .put("recipientTarget", log.recipientTarget())
                .put("bizNo", log.bizNo())
                .put("title", log.title())
                .put("content", log.content())
                .put("status", log.status())
                .put("provider", log.provider())
                .put("latencyMs", log.latencyMs())
                .put("errorCode", log.errorCode())
                .put("errorMessage", log.errorMessage())
                .put("retryCount", log.retryCount())
                .put("maxRetries", log.maxRetries())
                .put("nextRetryAt", log.nextRetryAt() == null ? null : MallJson.utc(log.nextRetryAt()))
                .put("sentAt", log.sentAt() == null ? null : MallJson.utc(log.sentAt()))
                .put("createdAt", log.createdAt() == null ? null : MallJson.utc(log.createdAt()))
                .put("updatedAt", log.updatedAt() == null ? null : MallJson.utc(log.updatedAt()));
    }
}
