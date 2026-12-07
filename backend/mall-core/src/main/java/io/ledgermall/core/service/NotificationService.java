package io.ledgermall.core.service;

import io.ledgermall.core.internal.DefaultNotificationService;
import io.ledgermall.core.model.NotificationMessage;
import io.ledgermall.core.model.PageResult;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;

/**
 * Realm-isolated inbox service for buyer ({@code mall}), merchant ({@code merchant}), and admin ({@code admin})
 * in-app notifications.
 */
public interface NotificationService {

    String REALM_MALL = "mall";
    String REALM_MERCHANT = "merchant";
    String REALM_ADMIN = "admin";

    static NotificationService create(Pool pool) {
        return new DefaultNotificationService(pool);
    }

    Future<Long> countUnread(String tenantId, String recipientRealm, long recipientId);

    Future<PageResult<NotificationMessage>> listMessages(
            String tenantId,
            String recipientRealm,
            long recipientId,
            Boolean unreadOnly,
            String eventType,
            int page,
            int pageSize);

    Future<NotificationMessage> markRead(
            String tenantId,
            String recipientRealm,
            long recipientId,
            long notificationId);

    Future<Long> markAllRead(
            String tenantId,
            String recipientRealm,
            long recipientId,
            String eventType);
}
