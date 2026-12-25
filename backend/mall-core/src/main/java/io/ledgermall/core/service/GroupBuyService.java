package io.ledgermall.core.service;

import io.ledgermall.core.command.PlaceOrderCommand;
import io.ledgermall.core.internal.DefaultGroupBuyService;
import io.ledgermall.core.model.GroupBuyActivity;
import io.ledgermall.core.model.GroupBuyActivityDetail;
import io.ledgermall.core.model.GroupBuyActivityStatus;
import io.ledgermall.core.model.GroupBuyGroupDetail;
import io.ledgermall.core.model.GroupBuyGroupRecord;
import io.ledgermall.core.model.GroupBuyGroupStatus;
import io.ledgermall.core.model.GroupBuyItem;
import io.ledgermall.core.model.GroupBuyItemStatus;
import io.ledgermall.core.model.GroupBuyMineItem;
import io.ledgermall.core.model.GroupBuyOrderResult;
import io.ledgermall.core.model.GroupBuyParticipantStatus;
import io.ledgermall.core.model.GroupBuyPendingGroup;
import io.ledgermall.core.model.GroupBuyShareView;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.time.Instant;
import java.util.List;

/**
 * Group-buy activity configuration, stock/slot reservation and group state machine.
 */
public interface GroupBuyService {
    String TOPIC_GROUP_BUY_EXPIRE = "mall.group_buy.expire";
    String TOPIC_GROUP_BUY_FAILED = "mall.group_buy.failed";
    String TOPIC_GROUP_BUY_SUCCESS = "mall.group_buy.success";


    Future<PageResult<GroupBuyActivity>> listAdminActivities(MallScope scope, Long merchantId,
                                                              GroupBuyActivityStatus status,
                                                              int page, int pageSize);

    Future<GroupBuyActivityDetail> createActivity(MallScope scope, Long merchantId, String title,
                                                  Instant startAt, Instant endAt,
                                                  Boolean buyerEntryEnabled,
                                                  GroupBuyActivityStatus status);

    Future<GroupBuyActivityDetail> updateActivity(MallScope scope, long activityId, String title,
                                                  Instant startAt, Instant endAt,
                                                  Boolean buyerEntryEnabled,
                                                  GroupBuyActivityStatus status, long version);

    Future<GroupBuyItem> upsertItem(MallScope scope, long activityId, long skuId, long groupPriceCents,
                                    int groupSize, int totalStock, int purchaseLimit,
                                    int groupValidMinutes, int sortOrder, GroupBuyItemStatus status);

    Future<List<GroupBuyActivityDetail>> listStoreActivities(MallScope scope);

    Future<GroupBuyActivityDetail> getStoreActivity(MallScope scope, long activityId);

    Future<GroupBuyGroupDetail> getGroup(MallScope scope, String groupNo);

    Future<PageResult<GroupBuyPendingGroup>> listPendingGroups(MallScope scope, long activityId,
                                                                Long itemId, int page, int pageSize);

    Future<GroupBuyShareView> getGroupShare(MallScope scope, String groupNo);

    Future<PageResult<GroupBuyMineItem>> listMyGroupBuys(MallScope scope, long memberId,
                                                         GroupBuyParticipantStatus status,
                                                         int page, int pageSize);

    Future<PageResult<GroupBuyGroupRecord>> listAdminGroupRecords(MallScope scope, Long merchantId,
                                                                  Long activityId, GroupBuyGroupStatus status,
                                                                  int page, int pageSize);

    Future<GroupBuyOrderResult> placeGroupBuyOrder(MallScope scope, long memberId, long itemId,
                                                   Long groupId, int quantity, PlaceOrderCommand baseCommand);

    Future<Void> handleGroupExpireEvent(MallScope scope, String groupNo);

    Future<Void> handleGroupFailedEvent(MallScope scope, String groupNo);

    Future<GroupBuyCompensationResult> compensate(MallScope scope, int limit);

    static GroupBuyService create(Pool pool, MerchantScopePolicy scopePolicy, OrderService orderService,
                                  AfterSaleService afterSaleService, MallOutboxPort outboxPort) {
        return new DefaultGroupBuyService(pool, scopePolicy, orderService, afterSaleService, outboxPort);
    }

    record GroupBuyCompensationResult(int checkedExpiredGroupCount, int failedGroupCount,
                                      int checkedFailedGroupCount, int refundedParticipantCount,
                                      int failedRefundCount) {}
}
