package io.ledgermall.core.internal;

import io.ledgermall.core.command.OrderLineInput;
import io.ledgermall.core.command.PlaceOrderCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.GroupBuyActivity;
import io.ledgermall.core.model.GroupBuyActivityDetail;
import io.ledgermall.core.model.GroupBuyActivityStatus;
import io.ledgermall.core.model.GroupBuyGroup;
import io.ledgermall.core.model.GroupBuyGroupDetail;
import io.ledgermall.core.model.GroupBuyGroupRecord;
import io.ledgermall.core.model.GroupBuyGroupStatus;
import io.ledgermall.core.model.GroupBuyItem;
import io.ledgermall.core.model.GroupBuyItemStatus;
import io.ledgermall.core.model.GroupBuyMineItem;
import io.ledgermall.core.model.GroupBuyOrderResult;
import io.ledgermall.core.model.GroupBuyParticipant;
import io.ledgermall.core.model.GroupBuyParticipantStatus;
import io.ledgermall.core.model.GroupBuyPendingGroup;
import io.ledgermall.core.model.GroupBuyShareView;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.GroupBuyService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.ledgermall.core.internal.MallSql.checked;
import static io.ledgermall.core.internal.MallSql.require;
import static io.ledgermall.core.internal.MallSql.requireNonBlank;

public final class DefaultGroupBuyService implements GroupBuyService {

    private static final Logger LOG = LoggerFactory.getLogger(DefaultGroupBuyService.class);

    private final Pool pool;
    private final MerchantScopePolicy scopePolicy;
    private final SqlMerchantGuard merchantGuard;
    private final OrderService orderService;
    private final AfterSaleService afterSaleService;
    private final MallOutboxPort outboxPort;
    private final GroupBuyRepository repository = new GroupBuyRepository();

    public DefaultGroupBuyService(Pool pool, MerchantScopePolicy scopePolicy, OrderService orderService,
                                  AfterSaleService afterSaleService, MallOutboxPort outboxPort) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.scopePolicy = Objects.requireNonNull(scopePolicy, "scopePolicy");
        this.merchantGuard = new SqlMerchantGuard(scopePolicy);
        this.orderService = Objects.requireNonNull(orderService, "orderService");
        this.afterSaleService = Objects.requireNonNull(afterSaleService, "afterSaleService");
        this.outboxPort = Objects.requireNonNull(outboxPort, "outboxPort");
    }

    @Override
    public Future<PageResult<GroupBuyActivity>> listAdminActivities(MallScope scope, Long merchantId,
                                                                    GroupBuyActivityStatus status,
                                                                    int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            return merchantGuard.requireReadScope(scope).compose(resolved -> {
                if (merchantId != null && !resolved.platformGlobalRead()
                        && !Objects.equals(resolved.scopedMerchantId(), merchantId)) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                            "Cannot query group-buy activities of another merchant"));
                }
                return merchantGuard.merchantFilter(scope, "merchant_id")
                        .compose(filter -> repository.listActivities(
                                pool, scope.tenantId(), filter, merchantId, status, page, pageSize));
            });
        });
    }

    @Override
    public Future<GroupBuyActivityDetail> createActivity(MallScope scope, Long rawMerchantId, String rawTitle,
                                                         Instant startAt, Instant endAt,
                                                         Boolean rawBuyerEntryEnabled,
                                                         GroupBuyActivityStatus status) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String title = requireNonBlank(rawTitle, "title", 128);
            require(startAt != null, "startAt", "startAt is required");
            require(endAt != null && endAt.isAfter(startAt), "endAt", "endAt must be after startAt");
            boolean buyerEntryEnabled = Boolean.TRUE.equals(rawBuyerEntryEnabled);
            GroupBuyActivityStatus effectiveStatus = status == null ? GroupBuyActivityStatus.DRAFT : status;
            return scopePolicy.resolveScope(scope).compose(resolved -> {
                Future<Long> targetMerchantFuture;
                if (rawMerchantId == null) {
                    targetMerchantFuture = Future.succeededFuture(
                            resolved.platformGlobalRead() ? 0L : resolved.scopedMerchantId());
                } else if (rawMerchantId == 0L) {
                    targetMerchantFuture = resolved.platformGlobalRead()
                            ? Future.succeededFuture(0L)
                            : Future.failedFuture(new MallException(
                                    MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                                    "Cannot create platform-wide group-buy activity without global platform scope"));
                } else {
                    targetMerchantFuture = merchantGuard.assertWriteAllowed(scope, rawMerchantId)
                            .map(rawMerchantId);
                }
                return targetMerchantFuture.compose(merchantId -> pool.withTransaction(conn ->
                                repository.insertActivity(conn, scope.tenantId(), merchantId, title,
                                        startAt, endAt, buyerEntryEnabled, effectiveStatus))
                        .map(act -> new GroupBuyActivityDetail(act, List.of())));
            });
        });
    }

    @Override
    public Future<GroupBuyActivityDetail> updateActivity(MallScope scope, long activityId, String rawTitle,
                                                         Instant startAt, Instant endAt,
                                                         Boolean rawBuyerEntryEnabled,
                                                         GroupBuyActivityStatus status, long version) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(activityId > 0L, "activityId", "activityId must be positive");
            require(version >= 1L, "version", "version must be >= 1");
            String cleanTitle = rawTitle == null || rawTitle.isBlank()
                    ? null : requireNonBlank(rawTitle, "title", 128);
            return pool.withTransaction(conn -> repository.lockActivityById(conn, scope.tenantId(), activityId)
                    .compose(act -> {
                        if (act == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.GROUP_BUY_ACTIVITY_NOT_FOUND, "activityId",
                                    "Group-buy activity not found: " + activityId));
                        }
                        Future<Void> writeCheck = act.merchantId() == 0L
                                ? scopePolicy.resolveScope(scope).compose(r -> r.platformGlobalRead()
                                        ? Future.succeededFuture()
                                        : Future.failedFuture(new MallException(
                                                MallErrorCode.MERCHANT_SCOPE_DENIED, "activityId",
                                                "Only platform admin may edit platform-wide group-buy activity")))
                                : merchantGuard.assertWriteAllowed(scope, act.merchantId());
                        return writeCheck.compose(ignored -> {
                            String nextTitle = cleanTitle != null ? cleanTitle : act.title();
                            Instant nextStart = startAt != null ? startAt : act.startAt();
                            Instant nextEnd = endAt != null ? endAt : act.endAt();
                            if (!nextEnd.isAfter(nextStart)) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.INVALID_ARGUMENT, "endAt",
                                        "endAt must be after startAt"));
                            }
                            boolean nextBuyerEntry = rawBuyerEntryEnabled != null
                                    ? rawBuyerEntryEnabled : act.buyerEntryEnabled();
                            GroupBuyActivityStatus nextStatus = status != null ? status : act.status();
                            if (act.version() != version) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                        "Group-buy activity version mismatch"));
                            }
                            return repository.updateActivity(conn, scope.tenantId(), activityId, nextTitle,
                                            nextStart, nextEnd, nextBuyerEntry, nextStatus, version)
                                    .compose(rows -> rows == 0
                                            ? Future.failedFuture(new MallException(
                                                    MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                                    "Group-buy activity updated concurrently"))
                                            : Future.all(
                                                    repository.findActivityById(conn, scope.tenantId(), activityId),
                                                    repository.findItemsByActivityId(
                                                            conn, scope.tenantId(), activityId, false))
                                                    .map(all -> new GroupBuyActivityDetail(
                                                            all.resultAt(0), all.resultAt(1))));
                        });
                    }));
        });
    }

    @Override
    public Future<GroupBuyItem> upsertItem(MallScope scope, long activityId, long skuId,
                                           long groupPriceCents, int groupSize, int totalStock,
                                           int purchaseLimit, int groupValidMinutes, int sortOrder,
                                           GroupBuyItemStatus status) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(activityId > 0L, "activityId", "activityId must be positive");
            require(skuId > 0L, "skuId", "skuId must be positive");
            require(groupPriceCents >= 0L, "groupPriceCents", "groupPriceCents must be >= 0");
            require(groupSize >= 2, "groupSize", "groupSize must be >= 2");
            require(totalStock > 0, "totalStock", "totalStock must be positive");
            require(purchaseLimit > 0, "purchaseLimit", "purchaseLimit must be positive");
            require(groupValidMinutes > 0, "groupValidMinutes", "groupValidMinutes must be positive");
            GroupBuyItemStatus effectiveStatus = status == null ? GroupBuyItemStatus.ACTIVE : status;
            return pool.withTransaction(conn -> repository.lockActivityById(conn, scope.tenantId(), activityId)
                    .compose(act -> {
                        if (act == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.GROUP_BUY_ACTIVITY_NOT_FOUND, "activityId",
                                    "Group-buy activity not found: " + activityId));
                        }
                        Future<Void> writeCheck = act.merchantId() == 0L
                                ? scopePolicy.resolveScope(scope).compose(r -> r.platformGlobalRead()
                                        ? Future.succeededFuture()
                                        : Future.failedFuture(new MallException(
                                                MallErrorCode.MERCHANT_SCOPE_DENIED, "activityId",
                                                "Only platform admin may edit platform-wide group-buy items")))
                                : merchantGuard.assertWriteAllowed(scope, act.merchantId());
                        return writeCheck.compose(ignored -> repository.findSkuInfo(conn, scope.tenantId(), skuId)
                                .compose(sku -> {
                                    if (sku == null) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.SKU_NOT_FOUND, "skuId", "SKU not found: " + skuId));
                                    }
                                    if (act.merchantId() > 0L && sku.merchantId() != act.merchantId()) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.MERCHANT_SCOPE_DENIED, "skuId",
                                                "SKU does not belong to group-buy activity merchant"));
                                    }
                                    return repository.upsertItem(conn, scope.tenantId(), activityId,
                                            sku.merchantId(), sku.spuId(), skuId, groupPriceCents,
                                            groupSize, totalStock, purchaseLimit, groupValidMinutes,
                                            sortOrder, effectiveStatus);
                                }));
                    }));
        });
    }

    @Override
    public Future<List<GroupBuyActivityDetail>> listStoreActivities(MallScope scope) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            return repository.listStoreActiveActivities(pool, scope.tenantId()).compose(activities -> {
                if (activities.isEmpty()) {
                    return Future.succeededFuture(List.of());
                }
                List<Long> ids = activities.stream().map(GroupBuyActivity::id).toList();
                return repository.findItemsByActivityIds(pool, scope.tenantId(), ids, true).map(itemsByAct -> {
                    var details = new ArrayList<GroupBuyActivityDetail>(activities.size());
                    for (GroupBuyActivity act : activities) {
                        details.add(new GroupBuyActivityDetail(
                                act, itemsByAct.getOrDefault(act.id(), List.of())));
                    }
                    return details;
                });
            });
        });
    }

    @Override
    public Future<GroupBuyActivityDetail> getStoreActivity(MallScope scope, long activityId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(activityId > 0L, "activityId", "activityId must be positive");
            return repository.findActivityById(pool, scope.tenantId(), activityId).compose(act -> {
                Instant now = Instant.now();
                if (act == null
                        || act.status() != GroupBuyActivityStatus.ACTIVE
                        || !act.buyerEntryEnabled()
                        || now.isBefore(act.startAt())
                        || !now.isBefore(act.endAt())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_ACTIVITY_NOT_FOUND, "activityId",
                            "Group-buy activity not found or entry disabled: " + activityId));
                }
                return repository.findItemsByActivityId(pool, scope.tenantId(), activityId, true)
                        .map(items -> new GroupBuyActivityDetail(act, items));
            });
        });
    }

    @Override
    public Future<GroupBuyGroupDetail> getGroup(MallScope scope, String rawGroupNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String groupNo = requireNonBlank(rawGroupNo, "groupNo", 64);
            return repository.findGroupByNo(pool, scope.tenantId(), groupNo).compose(group -> {
                if (group == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_GROUP_NOT_FOUND, "groupNo",
                            "Group-buy group not found: " + groupNo));
                }
                return repository.findParticipantsByGroupId(pool, scope.tenantId(), group.id())
                        .map(participants -> new GroupBuyGroupDetail(group, participants));
            });
        });
    }

    @Override
    public Future<PageResult<GroupBuyPendingGroup>> listPendingGroups(MallScope scope, long activityId,
                                                                       Long itemId, int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(activityId > 0L, "activityId", "activityId must be positive");
            if (itemId != null) {
                require(itemId > 0L, "itemId", "itemId must be positive");
            }
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            return repository.findActivityById(pool, scope.tenantId(), activityId).compose(act -> {
                Instant now = Instant.now();
                if (act == null
                        || act.status() != GroupBuyActivityStatus.ACTIVE
                        || !act.buyerEntryEnabled()
                        || now.isBefore(act.startAt())
                        || !now.isBefore(act.endAt())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_ACTIVITY_NOT_FOUND, "activityId",
                            "Group-buy activity not found or entry disabled: " + activityId));
                }
                return repository.listPendingGroups(pool, scope.tenantId(), activityId,
                        itemId, page, pageSize);
            });
        });
    }

    @Override
    public Future<GroupBuyShareView> getGroupShare(MallScope scope, String rawGroupNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String groupNo = requireNonBlank(rawGroupNo, "groupNo", 64);
            return repository.findGroupShare(pool, scope.tenantId(), groupNo).compose(share -> {
                if (share == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_GROUP_NOT_FOUND, "groupNo",
                            "Group-buy group not found: " + groupNo));
                }
                return Future.succeededFuture(share);
            });
        });
    }

    @Override
    public Future<PageResult<GroupBuyMineItem>> listMyGroupBuys(MallScope scope, long memberId,
                                                                 GroupBuyParticipantStatus status,
                                                                 int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            return repository.listMine(pool, scope.tenantId(), memberId, status, page, pageSize);
        });
    }

    @Override
    public Future<PageResult<GroupBuyGroupRecord>> listAdminGroupRecords(MallScope scope, Long rawMerchantId,
                                                                         Long activityId, GroupBuyGroupStatus status,
                                                                         int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            if (rawMerchantId != null) {
                require(rawMerchantId >= 0L, "merchantId", "merchantId must be >= 0");
            }
            if (activityId != null) {
                require(activityId > 0L, "activityId", "activityId must be positive");
            }
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            return merchantGuard.requireReadScope(scope).compose(resolved -> {
                if (rawMerchantId != null && !resolved.platformGlobalRead()
                        && !Objects.equals(resolved.scopedMerchantId(), rawMerchantId)) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                            "Cannot query group-buy records of another merchant"));
                }
                return merchantGuard.merchantFilter(scope, "g.merchant_id")
                        .compose(filter -> repository.listGroupRecords(
                                pool, scope.tenantId(), filter, rawMerchantId, activityId,
                                status, page, pageSize));
            });
        });
    }

    @Override
    public Future<GroupBuyOrderResult> placeGroupBuyOrder(MallScope scope, long memberId, long itemId,
                                                          Long groupId, int quantity,
                                                          PlaceOrderCommand baseCommand) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            require(itemId > 0L, "itemId", "itemId must be positive");
            require(quantity > 0, "quantity", "quantity must be positive");
            require(baseCommand != null, "command", "command is required");
            if (groupId != null && groupId <= 0L) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "groupId", "groupId must be positive"));
            }
            if ((baseCommand.couponNo() != null && !baseCommand.couponNo().isBlank())
                    || !baseCommand.couponNos().isEmpty()
                    || baseCommand.pointsToUse() > 0L) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.GROUP_BUY_PROMO_NOT_ALLOWED, "couponNo",
                        "Group-buy orders cannot stack coupons or points"));
            }
            return repository.findItemById(pool, scope.tenantId(), itemId).compose(item -> {
                if (item == null || item.status() != GroupBuyItemStatus.ACTIVE) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_ITEM_NOT_FOUND, "itemId",
                            "Group-buy item not found or inactive: " + itemId));
                }
                if (quantity > item.purchaseLimit()) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_LIMIT_EXCEEDED, "quantity",
                            "Quantity exceeds purchaseLimit " + item.purchaseLimit()));
                }
                return repository.findActivityById(pool, scope.tenantId(), item.activityId()).compose(act -> {
                    if (act == null) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.GROUP_BUY_ACTIVITY_NOT_FOUND, "itemId",
                                "Group-buy activity not found for item: " + itemId));
                    }
                    if (!act.buyerEntryEnabled()) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.GROUP_BUY_ENTRY_DISABLED, "itemId",
                                "Group-buy buyer entry is disabled"));
                    }
                    Instant now = Instant.now();
                    if (act.status() != GroupBuyActivityStatus.ACTIVE
                            || now.isBefore(act.startAt())
                            || !now.isBefore(act.endAt())) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.GROUP_BUY_NOT_ACTIVE, "itemId",
                                "Group-buy activity is not active: " + act.id()));
                    }
                    var cmd = new PlaceOrderCommand(
                            baseCommand.idempotencyKey(),
                            List.of(new OrderLineInput(item.skuId(), quantity)),
                            false,
                            null,
                            List.of(),
                            0L,
                            null,
                            baseCommand.payChannel(),
                            baseCommand.tradeType(),
                            baseCommand.openId(),
                            baseCommand.returnUrl(),
                            baseCommand.addressId(),
                            baseCommand.receiverName(),
                            baseCommand.receiverMobile(),
                            baseCommand.receiverAddress(),
                            baseCommand.receiverProvince(),
                            baseCommand.receiverCity(),
                            baseCommand.receiverDistrict(),
                            baseCommand.buyerRemark(),
                            baseCommand.ttlSeconds(),
                            baseCommand.receiverRegionCode(),
                            itemId,
                            groupId);
                    return orderService.placeOrder(scope, memberId, cmd).compose(result ->
                            repository.findParticipantByPayOrderNo(
                                    pool, scope.tenantId(), result.payOrder().payOrderNo())
                                    .compose(participant -> {
                                        if (participant == null) {
                                            return Future.failedFuture(new MallException(
                                                    MallErrorCode.CONFLICT, "payOrderNo",
                                                    "Group-buy participant missing for pay order "
                                                            + result.payOrder().payOrderNo()));
                                        }
                                        return repository.findGroupById(
                                                        pool, scope.tenantId(), participant.groupId())
                                                .map(group -> new GroupBuyOrderResult(group, participant, result));
                                    }));
                });
            });
        });
    }

    @Override
    public Future<Void> handleGroupExpireEvent(MallScope scope, String rawGroupNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String groupNo = requireNonBlank(rawGroupNo, "groupNo", 64);
            return repository.findGroupByNo(pool, scope.tenantId(), groupNo).compose(group -> {
                if (group == null || group.status() == GroupBuyGroupStatus.SUCCESS) {
                    return Future.succeededFuture();
                }
                if (group.status() == GroupBuyGroupStatus.FAILED) {
                    return processFailedGroup(scope, group.id()).mapEmpty();
                }
                return failGroupIfDueById(scope, group.id()).compose(changed ->
                        changed
                                ? processFailedGroup(scope, group.id()).mapEmpty()
                                : Future.succeededFuture());
            });
        });
    }

    @Override
    public Future<Void> handleGroupFailedEvent(MallScope scope, String rawGroupNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String groupNo = requireNonBlank(rawGroupNo, "groupNo", 64);
            return repository.findGroupByNo(pool, scope.tenantId(), groupNo).compose(group -> {
                if (group == null || group.status() != GroupBuyGroupStatus.FAILED) {
                    return Future.succeededFuture();
                }
                return processFailedGroup(scope, group.id()).mapEmpty();
            });
        });
    }

    @Override
    public Future<GroupBuyCompensationResult> compensate(MallScope scope, int limit) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            int safeLimit = Math.max(1, Math.min(200, limit));
            String tenantId = scope.tenantId();
            int[] checkedExpired = new int[1];
            int[] failedGroups = new int[1];
            int[] checkedFailed = new int[1];
            int[] refundedParticipants = new int[1];
            int[] failedRefunds = new int[1];
            return repository.listExpiredPendingGroupIds(pool, tenantId, safeLimit).compose(ids -> {
                checkedExpired[0] = ids.size();
                Future<Void> chain = Future.succeededFuture();
                for (Long groupId : ids) {
                    chain = chain.compose(ignored -> failGroupIfDueById(scope, groupId)
                            .map(changed -> {
                                if (changed) {
                                    failedGroups[0]++;
                                }
                                return (Void) null;
                            })
                            .recover(err -> {
                                LOG.warn("Failed to expire pending group-buy group {}", groupId, err);
                                return Future.succeededFuture();
                            }));
                }
                return chain;
            }).compose(ignored -> repository.listFailedGroupIdsWithWork(pool, tenantId, safeLimit)
                    .compose(ids -> {
                        checkedFailed[0] = ids.size();
                        Future<Void> chain = Future.succeededFuture();
                        for (Long groupId : ids) {
                            chain = chain.compose(v -> processFailedGroup(scope, groupId)
                                    .map(outcome -> {
                                        refundedParticipants[0] += outcome.refundedParticipants();
                                        failedRefunds[0] += outcome.failedRefunds();
                                        return (Void) null;
                                    })
                                    .recover(err -> {
                                        LOG.warn("Failed group-buy refund patrol for group {}", groupId, err);
                                        failedRefunds[0]++;
                                        return Future.succeededFuture();
                                    }));
                        }
                        return chain;
                    })).map(ignored -> new GroupBuyCompensationResult(
                    checkedExpired[0], failedGroups[0], checkedFailed[0],
                    refundedParticipants[0], failedRefunds[0]));
        });
    }

    private Future<Boolean> failGroupIfDueById(MallScope scope, long groupId) {
        String tenantId = scope.tenantId();
        return pool.withTransaction(conn -> repository.lockGroupById(conn, tenantId, groupId)
                .compose(group -> {
                    if (group == null || group.status() != GroupBuyGroupStatus.PENDING
                            || Instant.now().isBefore(group.expiresAt())) {
                        return Future.succeededFuture(false);
                    }
                    return repository.markGroupFailed(conn, tenantId, groupId, "GROUP_BUY_EXPIRED")
                            .compose(changed -> changed
                                    ? publishGroupFailed(conn, tenantId, group, "GROUP_BUY_EXPIRED")
                                            .map(v -> true)
                                    : Future.succeededFuture(false));
                }));
    }

    private Future<Void> publishGroupFailed(SqlConnection conn, String tenantId, GroupBuyGroup group,
                                            String failureReason) {
        String payload = new JsonObject()
                .put("tenantId", tenantId)
                .put("groupId", Long.toUnsignedString(group.id()))
                .put("groupNo", group.groupNo())
                .put("failureReason", failureReason)
                .encode();
        return outboxPort.publish(conn, TOPIC_GROUP_BUY_FAILED,
                "GROUP_BUY_FAILED:" + group.groupNo() + ":EXPIRED", payload, Instant.now()).mapEmpty();
    }

    private Future<FailedGroupOutcome> processFailedGroup(MallScope scope, long groupId) {
        String tenantId = scope.tenantId();
        return repository.findGroupById(pool, tenantId, groupId).compose(group -> {
            if (group == null || group.status() != GroupBuyGroupStatus.FAILED) {
                return Future.succeededFuture(new FailedGroupOutcome(0, 0, 0));
            }
            return repository.findParticipantsByGroupId(pool, tenantId, groupId).compose(initial -> {
                Future<Void> closeChain = Future.succeededFuture();
                for (GroupBuyParticipant participant : initial) {
                    if (participant.status() != GroupBuyParticipantStatus.RESERVED) {
                        continue;
                    }
                    closeChain = closeChain.compose(ignored -> {
                        Future<Void> closeOne = orderService
                                .timeoutClosePayOrder(scope, participant.payOrderNo())
                                .mapEmpty();
                        return closeOne.recover(err -> {
                            LOG.warn("Failed to close unpaid group-buy placeholder {} for group {}",
                                    participant.payOrderNo(), group.groupNo(), err);
                            return Future.<Void>succeededFuture();
                        });
                    });
                }
                return closeChain.compose(ignored ->
                        repository.findParticipantsByGroupId(pool, tenantId, groupId).compose(participants -> {
                            int[] counts = new int[3];
                            Future<Void> chain = Future.succeededFuture();
                            for (GroupBuyParticipant participant : participants) {
                                chain = chain.compose(v -> processFailedParticipant(
                                        scope, group, participant, counts)
                                        .recover(err -> {
                                            LOG.warn("Failed to process group-buy refund for participant {}",
                                                    participant.id(), err);
                                            return Future.succeededFuture();
                                        }));
                            }
                            return chain.map(v -> new FailedGroupOutcome(
                                    counts[0], counts[1], counts[2]));
                        }));
            });
        });
    }

    private Future<Void> processFailedParticipant(MallScope scope, GroupBuyGroup group,
                                                  GroupBuyParticipant participant, int[] counts) {
        if (participant.status() == GroupBuyParticipantStatus.REFUNDED
                || participant.status() == GroupBuyParticipantStatus.RELEASED
                || participant.status() == GroupBuyParticipantStatus.SUCCESS) {
            return Future.succeededFuture();
        }
        if (participant.status() != GroupBuyParticipantStatus.PAID
                && participant.status() != GroupBuyParticipantStatus.REFUNDING
                && participant.status() != GroupBuyParticipantStatus.REFUND_FAILED) {
            // Unpaid RESERVED placeholders are retried by the next patrol after close recovery.
            return Future.succeededFuture();
        }
        counts[0]++;
        Future<GroupBuyParticipant> participantFuture = participant.status() == GroupBuyParticipantStatus.PAID
                ? pool.withTransaction(conn -> repository.beginParticipantRefund(
                        conn, scope.tenantId(), participant.id()))
                : Future.succeededFuture(participant);
        return participantFuture.compose(active -> {
            if (active == null) {
                return Future.<Void>succeededFuture();
            }
            if (active.status() != GroupBuyParticipantStatus.REFUNDING
                    && active.status() != GroupBuyParticipantStatus.REFUND_FAILED) {
                return Future.<Void>succeededFuture();
            }
            return refundParticipant(scope, group, active)
                    .map(refunded -> {
                        if (refunded) {
                            counts[1]++;
                        }
                        return (Void) null;
                    })
                    .recover(err -> {
                        counts[2]++;
                        LOG.warn("Group-buy refund attempt failed for participant {}", active.id(), err);
                        return Future.succeededFuture();
                    });
        });
    }

    private Future<Boolean> refundParticipant(MallScope scope, GroupBuyGroup group,
                                              GroupBuyParticipant participant) {
        String tenantId = scope.tenantId();
        String idempotencyKey = "GROUP_BUY_FAILED:" + participant.payOrderNo();
        return repository.findOrderNoByPayOrderNo(pool, tenantId, participant.payOrderNo())
                .compose(orderNo -> {
                    if (orderNo == null || orderNo.isBlank()) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.ORDER_NOT_FOUND, "payOrderNo",
                                "Order not found for group-buy payOrderNo " + participant.payOrderNo()));
                    }
                    String description = "Group-buy group " + group.groupNo() + " failed: "
                            + (group.failureReason() == null ? "FAILED" : group.failureReason());
                    return afterSaleService.ensureSystemRefund(scope, participant.memberId(), orderNo,
                                    "GROUP_BUY_FAILED", description, idempotencyKey, true)
                            .compose(detail -> {
                                String afterSaleNo = detail.afterSale().afterSaleNo();
                                if (detail.afterSale().status()
                                        == io.ledgermall.core.model.AfterSaleStatus.REFUNDED) {
                                    return repository.updateParticipantRefundState(
                                            pool, tenantId, participant.id(),
                                            GroupBuyParticipantStatus.REFUNDED, afterSaleNo, null)
                                            .map(v -> true);
                                }
                                return repository.updateParticipantRefundState(
                                                pool, tenantId, participant.id(),
                                                GroupBuyParticipantStatus.REFUNDING, afterSaleNo, null)
                                        .compose(v -> afterSaleService.executeSystemRefund(scope, afterSaleNo))
                                        .compose(done -> {
                                            boolean refunded = done.afterSale().status()
                                                    == io.ledgermall.core.model.AfterSaleStatus.REFUNDED;
                                            return repository.updateParticipantRefundState(
                                                            pool, tenantId, participant.id(),
                                                            refunded
                                                                    ? GroupBuyParticipantStatus.REFUNDED
                                                                    : GroupBuyParticipantStatus.REFUNDING,
                                                            afterSaleNo, null)
                                                    .map(v -> refunded);
                                        });
                            })
                            .recover(err -> {
                                String reason = err.getMessage() == null
                                        ? err.getClass().getSimpleName() : err.getMessage();
                                return repository.updateParticipantRefundState(
                                                pool, tenantId, participant.id(),
                                                GroupBuyParticipantStatus.REFUND_FAILED, null, reason)
                                        .compose(v -> Future.failedFuture(err));
                            });
                });
    }

    private record FailedGroupOutcome(int checkedParticipants, int refundedParticipants, int failedRefunds) {}

}
