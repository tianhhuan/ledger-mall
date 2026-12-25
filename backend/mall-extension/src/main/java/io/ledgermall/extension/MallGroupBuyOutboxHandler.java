package io.ledgermall.extension;

import io.adminplatform.api.OutboxEvent;
import io.adminplatform.api.OutboxHandler;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.service.GroupBuyService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import java.util.Objects;

/**
 * Outbox consumer for group-buy expiry and failure compensation events.
 */
public final class MallGroupBuyOutboxHandler implements OutboxHandler {
    private final GroupBuyService groupBuyService;

    public MallGroupBuyOutboxHandler(GroupBuyService groupBuyService) {
        this.groupBuyService = Objects.requireNonNull(groupBuyService, "groupBuyService");
    }

    @Override
    public Future<Void> handle(OutboxEvent event) {
        JsonObject payload = event.payload();
        String tenantId = payload.getString("tenantId", MallScope.DEFAULT_TENANT);
        String groupNo = payload.getString("groupNo");
        if (groupNo == null || groupNo.isBlank()) {
            return Future.failedFuture(new IllegalArgumentException(
                    "Missing groupNo in group-buy outbox payload for event " + event.id()));
        }
        MallScope scope = MallScope.system(tenantId);
        if (GroupBuyService.TOPIC_GROUP_BUY_EXPIRE.equals(event.topic())) {
            return groupBuyService.handleGroupExpireEvent(scope, groupNo);
        }
        if (GroupBuyService.TOPIC_GROUP_BUY_FAILED.equals(event.topic())) {
            return groupBuyService.handleGroupFailedEvent(scope, groupNo);
        }
        return Future.failedFuture(new IllegalArgumentException(
                "Unsupported group-buy outbox topic: " + event.topic()));
    }
}
