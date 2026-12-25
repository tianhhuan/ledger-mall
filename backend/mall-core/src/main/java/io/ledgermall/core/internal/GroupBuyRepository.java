package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.GroupBuyActivity;
import io.ledgermall.core.model.GroupBuyActivityStatus;
import io.ledgermall.core.model.GroupBuyGroup;
import io.ledgermall.core.model.GroupBuyGroupRecord;
import io.ledgermall.core.model.GroupBuyGroupStatus;
import io.ledgermall.core.model.GroupBuyItem;
import io.ledgermall.core.model.GroupBuyItemStatus;
import io.ledgermall.core.model.GroupBuyMineItem;
import io.ledgermall.core.model.GroupBuyParticipant;
import io.ledgermall.core.model.GroupBuyParticipantStatus;
import io.ledgermall.core.model.GroupBuyPendingGroup;
import io.ledgermall.core.model.GroupBuyShareView;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.service.SqlMerchantGuard.SqlFilterClause;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.ledgermall.core.internal.MallSql.*;

final class GroupBuyRepository {
    private static final String ACT_COLUMNS = """
            id, tenant_id, merchant_id, title, start_at, end_at, buyer_entry_enabled,
            status, version, created_at, updated_at
            """;

    private static final String ITEM_SELECT_COLUMNS = """
            gb.id, gb.tenant_id, gb.activity_id, gb.merchant_id, gb.spu_id, gb.sku_id,
            p.title AS spu_title, k.sku_name, k.sale_price_cents,
            gb.group_price_cents, gb.group_size, gb.total_stock, gb.remaining_stock,
            gb.purchase_limit, gb.group_valid_minutes, gb.sort_order, gb.status,
            gb.version, gb.created_at, gb.updated_at
            """;

    private static final String GROUP_COLUMNS = """
            id, tenant_id, group_no, activity_id, item_id, merchant_id, sku_id,
            leader_member_id, required_members, joined_members, paid_members,
            status, expires_at, succeeded_at, failed_at, failure_reason,
            version, created_at, updated_at
            """;

    private static final String PARTICIPANT_COLUMNS = """
            id, tenant_id, group_id, group_no, activity_id, item_id, member_id,
            pay_order_no, quantity, unit_price_cents, is_leader, status,
            paid_at, released_at, release_reason, after_sale_no, refunded_at,
            refund_failure_reason, created_at, updated_at
            """;

    record SkuInfo(long skuId, long spuId, long merchantId,
                   String skuStatus, String saleStatus, String auditStatus) {}

    record GroupAllocation(GroupBuyGroup group, GroupBuyParticipant participant) {}

    record ConfirmPaidResult(GroupBuyParticipant participant, GroupBuyGroup group,
                             boolean groupFailedNow, boolean latePaidOnFailed,
                             boolean groupSucceededNow) {}

    Future<SkuInfo> findSkuInfo(SqlClient client, String tenantId, long skuId) {
        return first(client, """
                        SELECT k.id AS sku_id, k.spu_id, k.merchant_id,
                               k.status AS sku_status, p.sale_status, p.audit_status
                        FROM mall_sku k
                        JOIN mall_spu p ON p.id = k.spu_id AND p.tenant_id = k.tenant_id
                        WHERE k.tenant_id = ? AND k.id = ?
                        """, tenantId, skuId)
                .map(row -> row == null ? null : new SkuInfo(
                        row.getLong("sku_id"),
                        row.getLong("spu_id"),
                        row.getLong("merchant_id"),
                        row.getString("sku_status"),
                        row.getString("sale_status"),
                        row.getString("audit_status")));
    }

    Future<GroupBuyActivity> insertActivity(SqlConnection conn, String tenantId, long merchantId, String title,
                                            Instant startAt, Instant endAt, boolean buyerEntryEnabled,
                                            GroupBuyActivityStatus status) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_group_buy_activity
                    (tenant_id, merchant_id, title, start_at, end_at, buyer_entry_enabled,
                     status, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                """, tenantId, merchantId, title, utc(startAt), utc(endAt),
                buyerEntryEnabled ? 1 : 0, status.name(), now, now)
                .compose(res -> findActivityById(conn, tenantId, insertedId(res)));
    }

    Future<Integer> updateActivity(SqlConnection conn, String tenantId, long activityId, String title,
                                   Instant startAt, Instant endAt, boolean buyerEntryEnabled,
                                   GroupBuyActivityStatus status, long expectedVersion) {
        return query(conn, """
                UPDATE mall_group_buy_activity
                SET title = ?,
                    start_at = ?,
                    end_at = ?,
                    buyer_entry_enabled = ?,
                    status = ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ? AND version = ?
                """, title, utc(startAt), utc(endAt), buyerEntryEnabled ? 1 : 0,
                status.name(), tenantId, activityId, expectedVersion)
                .map(res -> res.rowCount());
    }

    Future<GroupBuyActivity> findActivityById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT " + ACT_COLUMNS
                        + " FROM mall_group_buy_activity WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapActivity(row));
    }

    Future<GroupBuyActivity> lockActivityById(SqlConnection conn, String tenantId, long id) {
        return first(conn, "SELECT " + ACT_COLUMNS
                        + " FROM mall_group_buy_activity WHERE tenant_id = ? AND id = ? FOR UPDATE",
                tenantId, id).map(row -> row == null ? null : mapActivity(row));
    }

    Future<PageResult<GroupBuyActivity>> listActivities(SqlClient client, String tenantId,
                                                         SqlFilterClause scopeFilter,
                                                         Long merchantId, GroupBuyActivityStatus status,
                                                         int page, int pageSize) {
        var where = new StringBuilder(" WHERE tenant_id = ?").append(scopeFilter.sqlFragment());
        var params = new ArrayList<Object>();
        params.add(tenantId);
        params.addAll(scopeFilter.params());
        if (merchantId != null) {
            where.append(" AND merchant_id = ?");
            params.add(merchantId);
        }
        if (status != null) {
            where.append(" AND status = ?");
            params.add(status.name());
        }
        String countSql = "SELECT COUNT(*) FROM mall_group_buy_activity" + where;
        int offset = (page - 1) * pageSize;
        var dataParams = new ArrayList<Object>(params);
        dataParams.add(pageSize);
        dataParams.add(offset);
        String dataSql = "SELECT " + ACT_COLUMNS + " FROM mall_group_buy_activity" + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?";
        return client.preparedQuery(countSql).execute(Tuple.from(params)).compose(countRs -> {
            long total = countRs.iterator().next().getLong(0);
            if (total == 0L) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
            }
            return client.preparedQuery(dataSql).execute(Tuple.from(dataParams))
                    .map(rs -> new PageResult<>(rows(rs, GroupBuyRepository::mapActivity), total, page, pageSize));
        });
    }

    Future<List<GroupBuyActivity>> listStoreActiveActivities(SqlClient client, String tenantId) {
        return query(client, "SELECT " + ACT_COLUMNS + """
                FROM mall_group_buy_activity
                WHERE tenant_id = ?
                  AND status = 'ACTIVE'
                  AND buyer_entry_enabled = 1
                  AND start_at <= UTC_TIMESTAMP(3)
                  AND end_at > UTC_TIMESTAMP(3)
                ORDER BY start_at ASC, id DESC
                LIMIT 50
                """, tenantId).map(rs -> rows(rs, GroupBuyRepository::mapActivity));
    }

    Future<GroupBuyItem> upsertItem(SqlConnection conn, String tenantId, long activityId, long merchantId,
                                    long spuId, long skuId, long groupPriceCents, int groupSize,
                                    int totalStock, int purchaseLimit, int groupValidMinutes,
                                    int sortOrder, GroupBuyItemStatus status) {
        var now = now();
        return first(conn, """
                        SELECT id, total_stock, remaining_stock
                        FROM mall_group_buy_item
                        WHERE tenant_id = ? AND activity_id = ? AND sku_id = ?
                        FOR UPDATE
                        """, tenantId, activityId, skuId)
                .compose(existing -> {
                    if (existing == null) {
                        return query(conn, """
                                        INSERT INTO mall_group_buy_item
                                            (tenant_id, activity_id, merchant_id, spu_id, sku_id,
                                             group_price_cents, group_size, total_stock, remaining_stock,
                                             purchase_limit, group_valid_minutes, sort_order, status,
                                             version, created_at, updated_at)
                                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                                        """, tenantId, activityId, merchantId, spuId, skuId,
                                        groupPriceCents, groupSize, totalStock, totalStock,
                                        purchaseLimit, groupValidMinutes, sortOrder, status.name(), now, now)
                                .compose(res -> findItemById(conn, tenantId, insertedId(res)));
                    }
                    long itemId = existing.getLong("id");
                    int oldTotal = existing.getInteger("total_stock");
                    int oldRemaining = existing.getInteger("remaining_stock");
                    int used = oldTotal - oldRemaining;
                    if (totalStock < used) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.INVALID_ARGUMENT, "totalStock",
                                "totalStock cannot be lower than consumed/reserved stock " + used));
                    }
                    int nextRemaining = totalStock - used;
                    return query(conn, """
                                    UPDATE mall_group_buy_item
                                    SET group_price_cents = ?,
                                        group_size = ?,
                                        total_stock = ?,
                                        remaining_stock = ?,
                                        purchase_limit = ?,
                                        group_valid_minutes = ?,
                                        sort_order = ?,
                                        status = ?,
                                        version = version + 1,
                                        updated_at = UTC_TIMESTAMP(3)
                                    WHERE tenant_id = ? AND id = ?
                                    """, groupPriceCents, groupSize, totalStock, nextRemaining,
                                    purchaseLimit, groupValidMinutes, sortOrder, status.name(),
                                    tenantId, itemId)
                            .compose(ignored -> findItemById(conn, tenantId, itemId));
                });
    }

    Future<GroupBuyItem> findItemById(SqlClient client, String tenantId, long itemId) {
        return first(client, """
                SELECT %s
                FROM mall_group_buy_item gb
                JOIN mall_spu p ON p.id = gb.spu_id AND p.tenant_id = gb.tenant_id
                JOIN mall_sku k ON k.id = gb.sku_id AND k.tenant_id = gb.tenant_id
                WHERE gb.tenant_id = ? AND gb.id = ?
                """.formatted(ITEM_SELECT_COLUMNS), tenantId, itemId)
                .map(row -> row == null ? null : mapItem(row));
    }

    Future<List<GroupBuyItem>> findItemsByActivityId(SqlClient client, String tenantId, long activityId,
                                                     boolean activeOnly) {
        String activeClause = activeOnly ? " AND gb.status = 'ACTIVE'" : "";
        return query(client, """
                SELECT %s
                FROM mall_group_buy_item gb
                JOIN mall_spu p ON p.id = gb.spu_id AND p.tenant_id = gb.tenant_id
                JOIN mall_sku k ON k.id = gb.sku_id AND k.tenant_id = gb.tenant_id
                WHERE gb.tenant_id = ? AND gb.activity_id = ?%s
                ORDER BY gb.sort_order ASC, gb.id ASC
                """.formatted(ITEM_SELECT_COLUMNS, activeClause), tenantId, activityId)
                .map(rs -> rows(rs, GroupBuyRepository::mapItem));
    }

    Future<Map<Long, List<GroupBuyItem>>> findItemsByActivityIds(SqlClient client, String tenantId,
                                                                 List<Long> activityIds, boolean activeOnly) {
        if (activityIds == null || activityIds.isEmpty()) {
            return Future.succeededFuture(Map.of());
        }
        String marks = String.join(",", Collections.nCopies(activityIds.size(), "?"));
        String activeClause = activeOnly ? " AND gb.status = 'ACTIVE'" : "";
        var params = new ArrayList<Object>(activityIds.size() + 1);
        params.add(tenantId);
        params.addAll(activityIds);
        return client.preparedQuery("""
                SELECT %s
                FROM mall_group_buy_item gb
                JOIN mall_spu p ON p.id = gb.spu_id AND p.tenant_id = gb.tenant_id
                JOIN mall_sku k ON k.id = gb.sku_id AND k.tenant_id = gb.tenant_id
                WHERE gb.tenant_id = ? AND gb.activity_id IN (%s)%s
                ORDER BY gb.sort_order ASC, gb.id ASC
                """.formatted(ITEM_SELECT_COLUMNS, marks, activeClause)).execute(Tuple.from(params))
                .map(rs -> {
                    var grouped = new LinkedHashMap<Long, List<GroupBuyItem>>();
                    for (Row row : rs) {
                        GroupBuyItem item = mapItem(row);
                        grouped.computeIfAbsent(item.activityId(), ignored -> new ArrayList<>()).add(item);
                    }
                    return grouped;
                });
    }

    Future<GroupAllocation> reserveInOrderTx(SqlConnection conn, String tenantId, long memberId,
                                             String payOrderNo, long itemId, long activityId,
                                             Long existingGroupId, int quantity, long unitPriceCents,
                                             String newGroupNo) {
        return lockItemPlain(conn, tenantId, itemId).compose(item -> {
            if (item == null || item.status() != GroupBuyItemStatus.ACTIVE) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.GROUP_BUY_ITEM_NOT_FOUND, "itemId",
                        "Group-buy item not found or inactive: " + itemId));
            }
            if (item.activityId() != activityId) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.GROUP_BUY_ITEM_NOT_FOUND, "itemId",
                        "Group-buy item does not belong to activity: " + activityId));
            }
            if (quantity > item.purchaseLimit()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.GROUP_BUY_LIMIT_EXCEEDED, "quantity",
                        "Quantity " + quantity + " exceeds purchaseLimit " + item.purchaseLimit()));
            }
            return findActivityById(conn, tenantId, item.activityId()).compose(activity -> {
                if (activity == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_ACTIVITY_NOT_FOUND, "activityId",
                            "Group-buy activity not found: " + activityId));
                }
                if (!activity.buyerEntryEnabled()) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_ENTRY_DISABLED, "itemId",
                            "Group-buy buyer entry is disabled"));
                }
                Instant now = Instant.now();
                if (activity.status() != GroupBuyActivityStatus.ACTIVE
                        || now.isBefore(activity.startAt())
                        || !now.isBefore(activity.endAt())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_NOT_ACTIVE, "activityId",
                            "Group-buy activity is not active: " + activityId));
                }
                return first(conn, """
                                SELECT COALESCE(SUM(quantity), 0) AS used_qty
                                FROM mall_group_buy_participant
                                WHERE tenant_id = ? AND item_id = ? AND member_id = ?
                                  AND status IN ('RESERVED', 'PAID', 'SUCCESS')
                                """, tenantId, itemId, memberId)
                        .compose(usedRow -> {
                            long used = usedRow == null ? 0L : usedRow.getLong("used_qty");
                            if (used + quantity > item.purchaseLimit()) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.GROUP_BUY_LIMIT_EXCEEDED, "quantity",
                                        "Member purchase limit exceeded for group-buy item " + itemId));
                            }
                            Future<GroupBuyGroup> groupFuture;
                            if (existingGroupId != null) {
                                groupFuture = lockGroupById(conn, tenantId, existingGroupId)
                                        .compose(group -> validateAndJoinGroup(
                                                conn, tenantId, item, group, existingGroupId, memberId, now));
                            } else {
                                if (newGroupNo == null || newGroupNo.isBlank()) {
                                    return Future.failedFuture(new IllegalStateException("newGroupNo is required"));
                                }
                                Instant expiresAt = now.plus(item.groupValidMinutes(), ChronoUnit.MINUTES);
                                groupFuture = query(conn, """
                                                INSERT INTO mall_group_buy_group
                                                    (tenant_id, group_no, activity_id, item_id, merchant_id, sku_id,
                                                     leader_member_id, required_members, joined_members, paid_members,
                                                     status, expires_at, version, created_at, updated_at)
                                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, 0, 'PENDING', ?, 1, ?, ?)
                                                """, tenantId, newGroupNo, item.activityId(), item.id(),
                                                item.merchantId(), item.skuId(), memberId, item.groupSize(),
                                                utc(expiresAt), now(), now())
                                        .compose(res -> findGroupById(conn, tenantId, insertedId(res)));
                            }
                            return groupFuture.compose(group ->
                                    query(conn, """
                                                    UPDATE mall_group_buy_item
                                                    SET remaining_stock = remaining_stock - ?,
                                                        version = version + 1,
                                                        updated_at = UTC_TIMESTAMP(3)
                                                    WHERE tenant_id = ? AND id = ?
                                                      AND status = 'ACTIVE' AND remaining_stock >= ?
                                                    """, quantity, tenantId, itemId, quantity)
                                            .compose(res -> {
                                                if (res.rowCount() <= 0) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.GROUP_BUY_OUT_OF_STOCK, "itemId",
                                                            "Group-buy stock exhausted for item " + itemId));
                                                }
                                                boolean leader = existingGroupId == null;
                                                return query(conn, """
                                                                INSERT INTO mall_group_buy_participant
                                                                    (tenant_id, group_id, group_no, activity_id, item_id,
                                                                     member_id, pay_order_no, quantity, unit_price_cents,
                                                                     is_leader, status, created_at, updated_at)
                                                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'RESERVED', ?, ?)
                                                                """, tenantId, group.id(), group.groupNo(),
                                                                item.activityId(), item.id(), memberId, payOrderNo,
                                                                quantity, unitPriceCents, leader ? 1 : 0,
                                                                utc(now), utc(now))
                                                        .compose(inserted -> findParticipantByPayOrderNo(
                                                                        conn, tenantId, payOrderNo)
                                                                .map(participant -> new GroupAllocation(
                                                                        group, participant)));
                                            }));
                        });
            });
        });
    }

    private Future<GroupBuyGroup> validateAndJoinGroup(SqlConnection conn, String tenantId, GroupBuyItem item,
                                                       GroupBuyGroup group, long existingGroupId,
                                                       long memberId, Instant now) {
        if (group == null) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.GROUP_BUY_GROUP_NOT_FOUND, "groupId",
                    "Group-buy group not found: " + existingGroupId));
        }
        if (group.activityId() != item.activityId()
                || group.itemId() != item.id()
                || group.merchantId() != item.merchantId()
                || group.skuId() != item.skuId()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.GROUP_BUY_GROUP_NOT_FOUND, "groupId",
                    "Group-buy group does not belong to the same store/activity/SKU"));
        }
        if (group.status() != GroupBuyGroupStatus.PENDING) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.GROUP_BUY_GROUP_CLOSED, "groupId",
                    "Group-buy group is already " + group.status()));
        }
        if (!now.isBefore(group.expiresAt())) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.GROUP_BUY_GROUP_EXPIRED, "groupId",
                    "Group-buy group has expired: " + group.groupNo()));
        }
        if (group.joinedMembers() >= group.requiredMembers()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.GROUP_BUY_GROUP_FULL, "groupId",
                    "Group-buy group is full: " + group.groupNo()));
        }
        return first(conn, """
                        SELECT id FROM mall_group_buy_participant
                        WHERE tenant_id = ? AND group_id = ? AND member_id = ?
                        FOR UPDATE
                        """, tenantId, group.id(), memberId)
                .compose(existing -> {
                    if (existing != null) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.GROUP_BUY_ALREADY_JOINED, "groupId",
                                "Member has already joined this group-buy group"));
                    }
                    return query(conn, """
                                    UPDATE mall_group_buy_group
                                    SET joined_members = joined_members + 1,
                                        version = version + 1,
                                        updated_at = UTC_TIMESTAMP(3)
                                    WHERE tenant_id = ? AND id = ? AND status = 'PENDING'
                                      AND joined_members < required_members
                                    """, tenantId, group.id())
                            .compose(res -> res.rowCount() > 0
                                    ? findGroupById(conn, tenantId, group.id())
                                    : Future.failedFuture(new MallException(
                                            MallErrorCode.GROUP_BUY_GROUP_FULL, "groupId",
                                            "Group-buy group is full: " + group.groupNo())));
                });
    }

    private Future<GroupBuyItem> lockItemPlain(SqlConnection conn, String tenantId, long itemId) {
        return first(conn, """
                        SELECT id, tenant_id, activity_id, merchant_id, spu_id, sku_id,
                               group_price_cents, group_size, total_stock, remaining_stock,
                               purchase_limit, group_valid_minutes, sort_order, status,
                               version, created_at, updated_at
                        FROM mall_group_buy_item
                        WHERE tenant_id = ? AND id = ?
                        FOR UPDATE
                        """, tenantId, itemId)
                .map(row -> row == null ? null : new GroupBuyItem(
                        row.getLong("id"),
                        row.getString("tenant_id"),
                        row.getLong("activity_id"),
                        row.getLong("merchant_id"),
                        row.getLong("spu_id"),
                        row.getLong("sku_id"),
                        null,
                        null,
                        null,
                        row.getLong("group_price_cents"),
                        row.getInteger("group_size"),
                        row.getInteger("total_stock"),
                        row.getInteger("remaining_stock"),
                        row.getInteger("purchase_limit"),
                        row.getInteger("group_valid_minutes"),
                        row.getInteger("sort_order"),
                        GroupBuyItemStatus.valueOf(row.getString("status")),
                        row.getLong("version"),
                        instant(row, "created_at"),
                        instant(row, "updated_at")));
    }

    Future<GroupBuyGroup> findGroupById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT " + GROUP_COLUMNS
                        + " FROM mall_group_buy_group WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapGroup(row));
    }

    Future<GroupBuyGroup> lockGroupById(SqlConnection conn, String tenantId, long id) {
        return first(conn, "SELECT " + GROUP_COLUMNS
                        + " FROM mall_group_buy_group WHERE tenant_id = ? AND id = ? FOR UPDATE",
                tenantId, id).map(row -> row == null ? null : mapGroup(row));
    }

    Future<GroupBuyGroup> findGroupByNo(SqlClient client, String tenantId, String groupNo) {
        return first(client, "SELECT " + GROUP_COLUMNS
                        + " FROM mall_group_buy_group WHERE tenant_id = ? AND group_no = ?",
                tenantId, groupNo).map(row -> row == null ? null : mapGroup(row));
    }

    Future<GroupBuyGroup> findGroupByPayOrderNo(SqlClient client, String tenantId, String payOrderNo) {
        return first(client, "SELECT g.* FROM mall_group_buy_group g"
                        + " JOIN mall_group_buy_participant p"
                        + " ON p.tenant_id = g.tenant_id AND p.group_id = g.id"
                        + " WHERE p.tenant_id = ? AND p.pay_order_no = ?",
                tenantId, payOrderNo).map(row -> row == null ? null : mapGroup(row));
    }

    Future<GroupBuyParticipant> findParticipantByPayOrderNo(SqlClient client, String tenantId,
                                                            String payOrderNo) {
        return first(client, "SELECT " + PARTICIPANT_COLUMNS
                        + " FROM mall_group_buy_participant WHERE tenant_id = ? AND pay_order_no = ?",
                tenantId, payOrderNo).map(row -> row == null ? null : mapParticipant(row));
    }

    Future<GroupBuyParticipant> lockParticipantByPayOrderNo(SqlConnection conn, String tenantId,
                                                            String payOrderNo) {
        return first(conn, "SELECT " + PARTICIPANT_COLUMNS
                        + " FROM mall_group_buy_participant WHERE tenant_id = ? AND pay_order_no = ? FOR UPDATE",
                tenantId, payOrderNo).map(row -> row == null ? null : mapParticipant(row));
    }

    Future<List<GroupBuyParticipant>> findParticipantsByGroupId(SqlClient client, String tenantId, long groupId) {
        return query(client, "SELECT " + PARTICIPANT_COLUMNS + """
                FROM mall_group_buy_participant
                WHERE tenant_id = ? AND group_id = ?
                ORDER BY is_leader DESC, id ASC
                """, tenantId, groupId).map(rs -> rows(rs, GroupBuyRepository::mapParticipant));
    }

    Future<ConfirmPaidResult> confirmParticipantPaid(SqlConnection conn, String tenantId, String payOrderNo) {
        return lockParticipantByPayOrderNo(conn, tenantId, payOrderNo).compose(participant -> {
            if (participant == null) {
                return Future.succeededFuture(new ConfirmPaidResult(null, null, false, false, false));
            }
            if (participant.status() == GroupBuyParticipantStatus.PAID
                    || participant.status() == GroupBuyParticipantStatus.SUCCESS) {
                return findGroupById(conn, tenantId, participant.groupId())
                        .map(group -> new ConfirmPaidResult(participant, group, false, false, false));
            }
            if (participant.status() != GroupBuyParticipantStatus.RESERVED) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.GROUP_BUY_GROUP_CLOSED, "payOrderNo",
                        "Group-buy participant is already " + participant.status()));
            }
            return query(conn, """
                            UPDATE mall_group_buy_participant
                            SET status = 'PAID', paid_at = UTC_TIMESTAMP(3), updated_at = UTC_TIMESTAMP(3)
                            WHERE tenant_id = ? AND id = ? AND status = 'RESERVED'
                            """, tenantId, participant.id())
                    .compose(ignored -> lockGroupById(conn, tenantId, participant.groupId()))
                    .compose(group -> {
                        if (group == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.GROUP_BUY_GROUP_NOT_FOUND, "groupId",
                                    "Group-buy group not found: " + participant.groupId()));
                        }
                        if (group.status() == GroupBuyGroupStatus.SUCCESS) {
                            return markParticipantSuccess(conn, tenantId, participant.id()).compose(done ->
                                    findGroupById(conn, tenantId, group.id())
                                            .map(g -> new ConfirmPaidResult(done, g, false, false, false)));
                        }
                        if (group.status() == GroupBuyGroupStatus.FAILED) {
                            return findParticipantByPayOrderNo(conn, tenantId, payOrderNo)
                                    .map(paid -> new ConfirmPaidResult(paid, group, false, true, false));
                        }
                        if (!Instant.now().isBefore(group.expiresAt())) {
                            // Payment arrived at/after expiry: close the group FAILED and flag the late
                            // payment for system refund without counting it toward group success.
                            return query(conn, """
                                            UPDATE mall_group_buy_group
                                            SET status = 'FAILED',
                                                failed_at = UTC_TIMESTAMP(3),
                                                failure_reason = 'GROUP_BUY_EXPIRED',
                                                version = version + 1,
                                                updated_at = UTC_TIMESTAMP(3)
                                            WHERE tenant_id = ? AND id = ? AND status = 'PENDING'
                                            """, tenantId, group.id())
                                    .compose(rows -> findGroupById(conn, tenantId, group.id())
                                            .compose(updatedGroup -> findParticipantByPayOrderNo(
                                                            conn, tenantId, payOrderNo)
                                                    .map(paid -> new ConfirmPaidResult(
                                                            paid, updatedGroup, rows.rowCount() > 0, true, false))));
                        }
                        return query(conn, """
                                        UPDATE mall_group_buy_group
                                        SET paid_members = paid_members + 1,
                                            version = version + 1,
                                            updated_at = UTC_TIMESTAMP(3)
                                        WHERE tenant_id = ? AND id = ?
                                          AND status = 'PENDING' AND paid_members < required_members
                                        """, tenantId, group.id())
                                .compose(rows -> {
                                    if (rows.rowCount() <= 0) {
                                        return findGroupById(conn, tenantId, group.id())
                                                .compose(current -> findParticipantByPayOrderNo(
                                                                conn, tenantId, payOrderNo)
                                                        .map(paid -> new ConfirmPaidResult(
                                                                paid, current,
                                                                current.status() == GroupBuyGroupStatus.FAILED,
                                                                current.status() == GroupBuyGroupStatus.FAILED,
                                                                false)));
                                    }
                                    return findGroupById(conn, tenantId, group.id()).compose(updated -> {
                                        if (updated.paidMembers() < updated.requiredMembers()) {
                                            return findParticipantByPayOrderNo(conn, tenantId, payOrderNo)
                                                    .map(paid -> new ConfirmPaidResult(paid, updated, false, false, false));
                                        }
                                        return query(conn, """
                                                        UPDATE mall_group_buy_group
                                                        SET status = 'SUCCESS',
                                                            succeeded_at = UTC_TIMESTAMP(3),
                                                            version = version + 1,
                                                            updated_at = UTC_TIMESTAMP(3)
                                                        WHERE tenant_id = ? AND id = ? AND status = 'PENDING'
                                                        """, tenantId, updated.id())
                                                .compose(successRows -> {
                                                    boolean becameSuccess = successRows.rowCount() > 0;
                                                    Future<Void> markPaid = becameSuccess
                                                            ? query(conn, """
                                                                    UPDATE mall_group_buy_participant
                                                                    SET status = 'SUCCESS', updated_at = UTC_TIMESTAMP(3)
                                                                    WHERE tenant_id = ? AND group_id = ? AND status = 'PAID'
                                                                    """, tenantId, updated.id()).mapEmpty()
                                                            : Future.succeededFuture();
                                                    return markPaid
                                                            .compose(ignored -> findGroupById(
                                                                    conn, tenantId, updated.id()))
                                                            .compose(finalGroup -> findParticipantByPayOrderNo(
                                                                    conn, tenantId, payOrderNo)
                                                                    .map(paid -> new ConfirmPaidResult(
                                                                            paid, finalGroup, false, false,
                                                                            becameSuccess)));
                                                });
                                    });
                                });
                    });
        });
    }

    private Future<GroupBuyParticipant> markParticipantSuccess(SqlConnection conn, String tenantId,
                                                               long participantId) {
        return query(conn, """
                        UPDATE mall_group_buy_participant
                        SET status = 'SUCCESS', updated_at = UTC_TIMESTAMP(3)
                        WHERE tenant_id = ? AND id = ? AND status = 'PAID'
                        """, tenantId, participantId)
                .compose(ignored -> first(conn, "SELECT " + PARTICIPANT_COLUMNS
                                + " FROM mall_group_buy_participant WHERE tenant_id = ? AND id = ?",
                        tenantId, participantId))
                .map(row -> row == null ? null : mapParticipant(row));
    }

    Future<Boolean> releaseParticipantOnClose(SqlConnection conn, String tenantId, String payOrderNo,
                                              String releaseReason) {
        return lockParticipantByPayOrderNo(conn, tenantId, payOrderNo).compose(participant -> {
            if (participant == null || participant.status() != GroupBuyParticipantStatus.RESERVED) {
                return Future.succeededFuture(false);
            }
            return lockItemPlain(conn, tenantId, participant.itemId()).compose(item -> {
                if (item == null) {
                    return Future.succeededFuture(false);
                }
                return lockGroupById(conn, tenantId, participant.groupId()).compose(group -> {
                    if (group == null) {
                        return Future.succeededFuture(false);
                    }
                    return query(conn, """
                                    UPDATE mall_group_buy_participant
                                    SET status = 'RELEASED',
                                        released_at = UTC_TIMESTAMP(3),
                                        release_reason = ?,
                                        updated_at = UTC_TIMESTAMP(3)
                                    WHERE tenant_id = ? AND id = ? AND status = 'RESERVED'
                                    """, releaseReason, tenantId, participant.id())
                            .compose(res -> {
                                if (res.rowCount() <= 0) {
                                    return Future.succeededFuture(false);
                                }
                                Future<Void> groupUpdate = group.status() == GroupBuyGroupStatus.PENDING
                                        ? query(conn, """
                                                UPDATE mall_group_buy_group
                                                SET joined_members = GREATEST(0, joined_members - 1),
                                                    version = version + 1,
                                                    updated_at = UTC_TIMESTAMP(3)
                                                WHERE tenant_id = ? AND id = ? AND status = 'PENDING'
                                                """, tenantId, group.id()).mapEmpty()
                                        : Future.succeededFuture();
                                return groupUpdate.compose(ignored -> query(conn, """
                                                UPDATE mall_group_buy_item
                                                SET remaining_stock = LEAST(total_stock, remaining_stock + ?),
                                                    version = version + 1,
                                                    updated_at = UTC_TIMESTAMP(3)
                                                WHERE tenant_id = ? AND id = ?
                                                """, participant.quantity(), tenantId, participant.itemId()))
                                        .map(v -> true);
                            });
                });
            });
        });
    }

    Future<List<Long>> listExpiredPendingGroupIds(SqlClient client, String tenantId, int limit) {
        return query(client, """
                SELECT id
                FROM mall_group_buy_group
                WHERE tenant_id = ? AND status = 'PENDING' AND expires_at <= UTC_TIMESTAMP(3)
                ORDER BY expires_at ASC, id ASC
                LIMIT ?
                """, tenantId, limit).map(rs -> {
            var ids = new ArrayList<Long>(rs.size());
            rs.forEach(row -> ids.add(row.getLong("id")));
            return ids;
        });
    }

    Future<List<Long>> listFailedGroupIdsWithWork(SqlClient client, String tenantId, int limit) {
        return query(client, """
                SELECT g.id
                FROM mall_group_buy_group g
                WHERE g.tenant_id = ? AND g.status = 'FAILED'
                  AND EXISTS (
                      SELECT 1 FROM mall_group_buy_participant p
                      WHERE p.tenant_id = g.tenant_id AND p.group_id = g.id
                        AND p.status IN ('RESERVED', 'PAID', 'REFUNDING', 'REFUND_FAILED')
                  )
                ORDER BY g.id ASC
                LIMIT ?
                """, tenantId, limit).map(rs -> {
            var ids = new ArrayList<Long>(rs.size());
            rs.forEach(row -> ids.add(row.getLong("id")));
            return ids;
        });
    }

    Future<GroupBuyGroup> lockGroupByNo(SqlConnection conn, String tenantId, String groupNo) {
        return first(conn, "SELECT " + GROUP_COLUMNS
                        + " FROM mall_group_buy_group WHERE tenant_id = ? AND group_no = ? FOR UPDATE",
                tenantId, groupNo).map(row -> row == null ? null : mapGroup(row));
    }

    Future<Boolean> markGroupFailed(SqlConnection conn, String tenantId, long groupId, String failureReason) {
        return query(conn, """
                UPDATE mall_group_buy_group
                SET status = 'FAILED',
                    failed_at = UTC_TIMESTAMP(3),
                    failure_reason = ?,
                    version = version + 1,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ? AND status = 'PENDING'
                """, failureReason, tenantId, groupId).map(rows -> rows.rowCount() > 0);
    }

    Future<GroupBuyParticipant> findParticipantById(SqlClient client, String tenantId, long participantId) {
        return first(client, "SELECT " + PARTICIPANT_COLUMNS
                        + " FROM mall_group_buy_participant WHERE tenant_id = ? AND id = ?",
                tenantId, participantId).map(row -> row == null ? null : mapParticipant(row));
    }

    Future<GroupBuyParticipant> lockParticipantById(SqlConnection conn, String tenantId, long participantId) {
        return first(conn, "SELECT " + PARTICIPANT_COLUMNS
                        + " FROM mall_group_buy_participant WHERE tenant_id = ? AND id = ? FOR UPDATE",
                tenantId, participantId).map(row -> row == null ? null : mapParticipant(row));
    }

    Future<GroupBuyParticipant> beginParticipantRefund(SqlConnection conn, String tenantId, long participantId) {
        return lockParticipantById(conn, tenantId, participantId).compose(participant -> {
            if (participant == null || participant.status() != GroupBuyParticipantStatus.PAID) {
                return Future.succeededFuture(participant);
            }
            return lockItemPlain(conn, tenantId, participant.itemId()).compose(item -> {
                if (item == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.GROUP_BUY_ITEM_NOT_FOUND, "itemId",
                            "Group-buy item not found: " + participant.itemId()));
                }
                return query(conn, """
                                UPDATE mall_group_buy_participant
                                SET status = 'REFUNDING',
                                    refund_failure_reason = NULL,
                                    updated_at = UTC_TIMESTAMP(3)
                                WHERE tenant_id = ? AND id = ? AND status = 'PAID'
                                """, tenantId, participant.id())
                        .compose(rows -> rows.rowCount() <= 0
                                ? findParticipantById(conn, tenantId, participant.id())
                                : query(conn, """
                                                UPDATE mall_group_buy_item
                                                SET remaining_stock = LEAST(total_stock, remaining_stock + ?),
                                                    version = version + 1,
                                                    updated_at = UTC_TIMESTAMP(3)
                                                WHERE tenant_id = ? AND id = ?
                                                """, participant.quantity(), tenantId, participant.itemId())
                                        .compose(ignored -> findParticipantById(
                                                conn, tenantId, participant.id())));
            });
        });
    }

    Future<Void> updateParticipantRefundState(SqlClient client, String tenantId, long participantId,
                                              GroupBuyParticipantStatus status, String afterSaleNo,
                                              String refundFailureReason) {
        String cleanReason = refundFailureReason == null ? null
                : refundFailureReason.length() > 500
                ? refundFailureReason.substring(0, 500) : refundFailureReason;
        return query(client, """
                UPDATE mall_group_buy_participant
                SET status = ?,
                    after_sale_no = COALESCE(?, after_sale_no),
                    refunded_at = CASE WHEN ? = 'REFUNDED' THEN UTC_TIMESTAMP(3) ELSE refunded_at END,
                    refund_failure_reason = ?,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                  AND status IN ('PAID', 'REFUNDING', 'REFUND_FAILED', 'REFUNDED')
                  AND (status <> 'REFUNDED' OR ? = 'REFUNDED')
                """, status.name(), afterSaleNo, status.name(), cleanReason,
                tenantId, participantId, status.name()).mapEmpty();
    }

    Future<String> findOrderNoByPayOrderNo(SqlClient client, String tenantId, String payOrderNo) {
        return first(client, """
                SELECT order_no
                FROM mall_order
                WHERE tenant_id = ? AND pay_order_no = ?
                ORDER BY id ASC LIMIT 1
                """, tenantId, payOrderNo).map(row -> row == null ? null : row.getString("order_no"));
    }

    Future<PageResult<GroupBuyPendingGroup>> listPendingGroups(SqlClient client, String tenantId,
                                                                long activityId, Long itemId,
                                                                int page, int pageSize) {
        StringBuilder where = new StringBuilder("""
                WHERE g.tenant_id = ? AND g.activity_id = ? AND g.status = 'PENDING'
                  AND g.joined_members > 0
                  AND g.expires_at > UTC_TIMESTAMP(3) AND it.status = 'ACTIVE'
                """);
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        params.add(activityId);
        if (itemId != null) {
            where.append(" AND g.item_id = ?");
            params.add(itemId);
        }
        String countSql = "SELECT COUNT(*) AS total FROM mall_group_buy_group g "
                + "JOIN mall_group_buy_item it ON it.tenant_id = g.tenant_id AND it.id = g.item_id "
                + where;
        int offset = (page - 1) * pageSize;
        List<Object> dataParams = new ArrayList<>(params);
        dataParams.add(pageSize);
        dataParams.add(offset);
        String dataSql = """
                SELECT g.id AS group_id, g.group_no, g.activity_id, g.item_id, g.merchant_id,
                       it.spu_id, it.sku_id, p.title AS spu_title, k.sku_name, k.sale_price_cents,
                       it.group_price_cents, it.purchase_limit, it.remaining_stock,
                       g.required_members, g.joined_members, g.paid_members,
                       m.nickname AS leader_nickname, g.expires_at, g.created_at
                FROM mall_group_buy_group g
                JOIN mall_group_buy_item it ON it.tenant_id = g.tenant_id AND it.id = g.item_id
                JOIN mall_spu p ON p.tenant_id = it.tenant_id AND p.id = it.spu_id
                JOIN mall_sku k ON k.tenant_id = it.tenant_id AND k.id = it.sku_id
                LEFT JOIN mall_member m ON m.tenant_id = g.tenant_id AND m.id = g.leader_member_id
                """ + where + " ORDER BY g.expires_at ASC, g.id ASC LIMIT ? OFFSET ?";
        return first(client, countSql, params.toArray()).compose(countRow -> {
            long total = countRow == null ? 0L : countRow.getLong("total");
            if (total == 0L) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
            }
            return query(client, dataSql, dataParams.toArray())
                    .map(rs -> new PageResult<>(
                            rows(rs, GroupBuyRepository::mapPendingGroup), total, page, pageSize));
        });
    }

    Future<GroupBuyShareView> findGroupShare(SqlClient client, String tenantId, String groupNo) {
        return first(client, """
                        SELECT g.id AS group_id, g.group_no, g.activity_id, a.title AS activity_title,
                               g.item_id, g.merchant_id, it.spu_id, g.sku_id,
                               p.title AS spu_title, k.sku_name, k.sale_price_cents,
                               it.group_price_cents, it.group_size, it.purchase_limit,
                               g.required_members, g.joined_members, g.paid_members, g.status,
                               g.expires_at, g.succeeded_at, g.failed_at, g.failure_reason,
                               m.nickname AS leader_nickname, g.created_at
                        FROM mall_group_buy_group g
                        JOIN mall_group_buy_activity a ON a.tenant_id = g.tenant_id AND a.id = g.activity_id
                        JOIN mall_group_buy_item it ON it.tenant_id = g.tenant_id AND it.id = g.item_id
                        JOIN mall_spu p ON p.tenant_id = it.tenant_id AND p.id = it.spu_id
                        JOIN mall_sku k ON k.tenant_id = it.tenant_id AND k.id = it.sku_id
                        LEFT JOIN mall_member m ON m.tenant_id = g.tenant_id AND m.id = g.leader_member_id
                        WHERE g.tenant_id = ? AND g.group_no = ?
                        """, tenantId, groupNo)
                .map(row -> row == null ? null : mapShare(row));
    }

    Future<PageResult<GroupBuyMineItem>> listMine(SqlClient client, String tenantId, long memberId,
                                                  GroupBuyParticipantStatus status, int page, int pageSize) {
        StringBuilder where = new StringBuilder(" WHERE gp.tenant_id = ? AND gp.member_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        params.add(memberId);
        if (status != null) {
            where.append(" AND gp.status = ?");
            params.add(status.name());
        }
        String countSql = "SELECT COUNT(*) AS total FROM mall_group_buy_participant gp" + where;
        int offset = (page - 1) * pageSize;
        List<Object> dataParams = new ArrayList<>(params);
        dataParams.add(pageSize);
        dataParams.add(offset);
        String dataSql = """
                SELECT gp.id AS participant_id, gp.group_id, gp.group_no, gp.activity_id,
                       a.title AS activity_title, gp.item_id, g.merchant_id, it.spu_id, it.sku_id,
                       p.title AS spu_title, k.sku_name, k.sale_price_cents,
                       gp.quantity, gp.unit_price_cents, gp.is_leader, gp.status AS participant_status,
                       g.status AS group_status, g.required_members, g.joined_members, g.paid_members,
                       g.expires_at, g.succeeded_at, g.failed_at, g.failure_reason,
                       gp.pay_order_no, o.order_no, o.status AS order_status,
                       gp.paid_at, gp.released_at, gp.release_reason,
                       gp.after_sale_no, gp.refunded_at, gp.refund_failure_reason,
                       s.status AS after_sale_status, s.refund_status_detail, s.refund_buyer_cents,
                       gp.created_at, gp.updated_at
                FROM mall_group_buy_participant gp
                JOIN mall_group_buy_group g ON g.tenant_id = gp.tenant_id AND g.id = gp.group_id
                JOIN mall_group_buy_activity a ON a.tenant_id = gp.tenant_id AND a.id = gp.activity_id
                JOIN mall_group_buy_item it ON it.tenant_id = gp.tenant_id AND it.id = gp.item_id
                JOIN mall_spu p ON p.tenant_id = it.tenant_id AND p.id = it.spu_id
                JOIN mall_sku k ON k.tenant_id = it.tenant_id AND k.id = it.sku_id
                LEFT JOIN mall_order o ON o.tenant_id = gp.tenant_id AND o.pay_order_no = gp.pay_order_no
                LEFT JOIN mall_after_sale s ON s.tenant_id = gp.tenant_id AND s.after_sale_no = gp.after_sale_no
                """ + where + " ORDER BY gp.id DESC LIMIT ? OFFSET ?";
        return first(client, countSql, params.toArray()).compose(countRow -> {
            long total = countRow == null ? 0L : countRow.getLong("total");
            if (total == 0L) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
            }
            return query(client, dataSql, dataParams.toArray())
                    .map(rs -> new PageResult<>(rows(rs, GroupBuyRepository::mapMineItem),
                            total, page, pageSize));
        });
    }

    Future<PageResult<GroupBuyGroupRecord>> listGroupRecords(SqlClient client, String tenantId,
                                                              SqlFilterClause scopeFilter,
                                                              Long requestedMerchantId, Long activityId,
                                                              GroupBuyGroupStatus status,
                                                              int page, int pageSize) {
        StringBuilder where = new StringBuilder(" WHERE g.tenant_id = ?").append(scopeFilter.sqlFragment());
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        params.addAll(scopeFilter.params());
        if (requestedMerchantId != null) {
            where.append(" AND g.merchant_id = ?");
            params.add(requestedMerchantId);
        }
        if (activityId != null) {
            where.append(" AND g.activity_id = ?");
            params.add(activityId);
        }
        if (status != null) {
            where.append(" AND g.status = ?");
            params.add(status.name());
        }
        String countSql = "SELECT COUNT(*) AS total FROM mall_group_buy_group g" + where;
        int offset = (page - 1) * pageSize;
        List<Object> dataParams = new ArrayList<>(params);
        dataParams.add(pageSize);
        dataParams.add(offset);
        String dataSql = """
                SELECT g.id AS group_id, g.group_no, g.activity_id, a.title AS activity_title,
                       g.item_id, g.merchant_id, g.sku_id, it.spu_id,
                       p.title AS spu_title, k.sku_name, it.group_price_cents,
                       g.leader_member_id, g.required_members, g.joined_members, g.paid_members,
                       g.status, g.expires_at, g.succeeded_at, g.failed_at, g.failure_reason,
                       g.version, g.created_at, g.updated_at
                FROM mall_group_buy_group g
                JOIN mall_group_buy_activity a ON a.tenant_id = g.tenant_id AND a.id = g.activity_id
                JOIN mall_group_buy_item it ON it.tenant_id = g.tenant_id AND it.id = g.item_id
                JOIN mall_spu p ON p.tenant_id = it.tenant_id AND p.id = it.spu_id
                JOIN mall_sku k ON k.tenant_id = it.tenant_id AND k.id = it.sku_id
                """ + where + " ORDER BY g.id DESC LIMIT ? OFFSET ?";
        return first(client, countSql, params.toArray()).compose(countRow -> {
            long total = countRow == null ? 0L : countRow.getLong("total");
            if (total == 0L) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
            }
            return query(client, dataSql, dataParams.toArray())
                    .map(rs -> new PageResult<>(rows(rs, GroupBuyRepository::mapGroupRecord),
                            total, page, pageSize));
        });
    }

    private static GroupBuyPendingGroup mapPendingGroup(Row row) {
        return new GroupBuyPendingGroup(
                row.getLong("group_id"),
                row.getString("group_no"),
                row.getLong("activity_id"),
                row.getLong("item_id"),
                row.getLong("merchant_id"),
                row.getLong("spu_id"),
                row.getLong("sku_id"),
                row.getString("spu_title"),
                row.getString("sku_name"),
                nullableLong(row, "sale_price_cents"),
                row.getLong("group_price_cents"),
                row.getInteger("purchase_limit"),
                row.getInteger("remaining_stock"),
                row.getInteger("required_members"),
                row.getInteger("joined_members"),
                row.getInteger("paid_members"),
                maskLeaderName(row.getString("leader_nickname")),
                instant(row, "expires_at"),
                instant(row, "created_at"));
    }

    private static GroupBuyShareView mapShare(Row row) {
        return new GroupBuyShareView(
                row.getLong("group_id"),
                row.getString("group_no"),
                row.getLong("activity_id"),
                row.getString("activity_title"),
                row.getLong("item_id"),
                row.getLong("merchant_id"),
                row.getLong("spu_id"),
                row.getLong("sku_id"),
                row.getString("spu_title"),
                row.getString("sku_name"),
                nullableLong(row, "sale_price_cents"),
                row.getLong("group_price_cents"),
                row.getInteger("group_size"),
                row.getInteger("purchase_limit"),
                row.getInteger("required_members"),
                row.getInteger("joined_members"),
                row.getInteger("paid_members"),
                GroupBuyGroupStatus.valueOf(row.getString("status")),
                instant(row, "expires_at"),
                instant(row, "succeeded_at"),
                instant(row, "failed_at"),
                row.getString("failure_reason"),
                maskLeaderName(row.getString("leader_nickname")),
                instant(row, "created_at"),
                Instant.now());
    }

    private static GroupBuyMineItem mapMineItem(Row row) {
        return new GroupBuyMineItem(
                row.getLong("participant_id"),
                row.getLong("group_id"),
                row.getString("group_no"),
                row.getLong("activity_id"),
                row.getString("activity_title"),
                row.getLong("item_id"),
                row.getLong("merchant_id"),
                row.getLong("spu_id"),
                row.getLong("sku_id"),
                row.getString("spu_title"),
                row.getString("sku_name"),
                nullableLong(row, "sale_price_cents"),
                row.getInteger("quantity"),
                row.getLong("unit_price_cents"),
                row.getInteger("is_leader") != 0,
                GroupBuyParticipantStatus.valueOf(row.getString("participant_status")),
                GroupBuyGroupStatus.valueOf(row.getString("group_status")),
                row.getInteger("required_members"),
                row.getInteger("joined_members"),
                row.getInteger("paid_members"),
                instant(row, "expires_at"),
                instant(row, "succeeded_at"),
                instant(row, "failed_at"),
                row.getString("failure_reason"),
                row.getString("pay_order_no"),
                row.getString("order_no"),
                row.getString("order_status"),
                instant(row, "paid_at"),
                instant(row, "released_at"),
                row.getString("release_reason"),
                row.getString("after_sale_no"),
                instant(row, "refunded_at"),
                row.getString("refund_failure_reason"),
                row.getString("after_sale_status"),
                row.getString("refund_status_detail"),
                nullableLong(row, "refund_buyer_cents"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static GroupBuyGroupRecord mapGroupRecord(Row row) {
        return new GroupBuyGroupRecord(
                row.getLong("group_id"),
                row.getString("group_no"),
                row.getLong("activity_id"),
                row.getString("activity_title"),
                row.getLong("item_id"),
                row.getLong("merchant_id"),
                row.getLong("sku_id"),
                row.getLong("spu_id"),
                row.getString("spu_title"),
                row.getString("sku_name"),
                row.getLong("group_price_cents"),
                row.getLong("leader_member_id"),
                row.getInteger("required_members"),
                row.getInteger("joined_members"),
                row.getInteger("paid_members"),
                GroupBuyGroupStatus.valueOf(row.getString("status")),
                instant(row, "expires_at"),
                instant(row, "succeeded_at"),
                instant(row, "failed_at"),
                row.getString("failure_reason"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static Long nullableLong(Row row, String column) {
        Object value = row.getValue(column);
        return value == null ? null : ((Number) value).longValue();
    }

    private static String maskLeaderName(String rawNickname) {
        if (rawNickname == null || rawNickname.isBlank()) {
            return "团长";
        }
        String trimmed = rawNickname.strip();
        int firstCp = trimmed.codePointAt(0);
        return new String(Character.toChars(firstCp)) + "**";
    }

    private static GroupBuyActivity mapActivity(Row row) {
        return new GroupBuyActivity(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getString("title"),
                instant(row, "start_at"),
                instant(row, "end_at"),
                row.getInteger("buyer_entry_enabled") != 0,
                GroupBuyActivityStatus.valueOf(row.getString("status")),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static GroupBuyItem mapItem(Row row) {
        return new GroupBuyItem(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("activity_id"),
                row.getLong("merchant_id"),
                row.getLong("spu_id"),
                row.getLong("sku_id"),
                row.getString("spu_title"),
                row.getString("sku_name"),
                row.getLong("sale_price_cents"),
                row.getLong("group_price_cents"),
                row.getInteger("group_size"),
                row.getInteger("total_stock"),
                row.getInteger("remaining_stock"),
                row.getInteger("purchase_limit"),
                row.getInteger("group_valid_minutes"),
                row.getInteger("sort_order"),
                GroupBuyItemStatus.valueOf(row.getString("status")),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static GroupBuyGroup mapGroup(Row row) {
        return new GroupBuyGroup(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("group_no"),
                row.getLong("activity_id"),
                row.getLong("item_id"),
                row.getLong("merchant_id"),
                row.getLong("sku_id"),
                row.getLong("leader_member_id"),
                row.getInteger("required_members"),
                row.getInteger("joined_members"),
                row.getInteger("paid_members"),
                GroupBuyGroupStatus.valueOf(row.getString("status")),
                instant(row, "expires_at"),
                instant(row, "succeeded_at"),
                instant(row, "failed_at"),
                row.getString("failure_reason"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static GroupBuyParticipant mapParticipant(Row row) {
        return new GroupBuyParticipant(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("group_id"),
                row.getString("group_no"),
                row.getLong("activity_id"),
                row.getLong("item_id"),
                row.getLong("member_id"),
                row.getString("pay_order_no"),
                row.getInteger("quantity"),
                row.getLong("unit_price_cents"),
                row.getInteger("is_leader") != 0,
                GroupBuyParticipantStatus.valueOf(row.getString("status")),
                instant(row, "paid_at"),
                instant(row, "released_at"),
                row.getString("release_reason"),
                row.getString("after_sale_no"),
                instant(row, "refunded_at"),
                row.getString("refund_failure_reason"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }
}
