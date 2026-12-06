package io.ledgermall.b2b2c;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.b2b2c.MerchantSettlement.SettlementDetail;
import io.ledgermall.b2b2c.MerchantSettlement.SettlementItem;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.service.MallCsvStream;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.vertx.core.Future;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.RowSet;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.ledgermall.b2b2c.B2b2cSql.*;

/**
 * Service generating and confirming merchant settlement statements aligned with Caliber B ledger postings.
 */
public final class MerchantSettlementService {
    private static final String SETTLEMENT_CSV_HEADER = MallCsvStream.row(
            "settlement_no", "merchant_id", "status",
            "period_start", "period_end", "order_count", "after_sale_count",
            "gross_order_amount_cents", "commission_cents", "refund_clawback_cents",
            "debt_advance_cents", "debt_offset_cents", "net_settlement_cents", "net_settlement_yuan",
            "ledger_balance_snapshot_cents", "debt_balance_snapshot_cents",
            "withdrawal_no", "confirmed_at", "paid_at", "created_at");

    private final Pool pool;
    private final MallLedgerPort ledgerPort;
    private final BizIdGenerator idGenerator;
    private final int defaultSettlementDelayDays;

    public MerchantSettlementService(Pool pool, MallLedgerPort ledgerPort, BizIdGenerator idGenerator) {
        this(pool, ledgerPort, idGenerator, 0);
    }

    public MerchantSettlementService(Pool pool, MallLedgerPort ledgerPort, BizIdGenerator idGenerator,
                                     int defaultSettlementDelayDays) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.ledgerPort = Objects.requireNonNull(ledgerPort, "ledgerPort");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
        if (defaultSettlementDelayDays < 0 || defaultSettlementDelayDays > 90) {
            throw new IllegalArgumentException("defaultSettlementDelayDays must be between 0 and 90");
        }
        this.defaultSettlementDelayDays = defaultSettlementDelayDays;
    }

    public Future<SettlementDetail> generateSettlement(MallScope scope, long merchantId,
                                                       Instant periodStart, Instant periodEnd) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(merchantId > 0, "merchantId", "merchantId must be positive");
            require(periodStart != null, "periodStart", "periodStart is required");
            require(periodEnd != null, "periodEnd", "periodEnd is required");
            require(periodEnd.isAfter(periodStart), "periodEnd", "periodEnd must be after periodStart");
            String tenantId = scope.tenantId();
            LocalDateTime startUtc = utc(periodStart);
            LocalDateTime endUtc = utc(periodEnd);

            return first(pool, """
                            SELECT m.id, p.settlement_delay_days
                            FROM mall_merchant m
                            LEFT JOIN mall_merchant_profile p
                                   ON p.tenant_id = m.tenant_id AND p.merchant_id = m.id
                            WHERE m.tenant_id = ? AND m.id = ?
                            """, tenantId, merchantId)
                    .compose(mRow -> {
                        if (mRow == null) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.MERCHANT_NOT_FOUND, "merchantId",
                                    "Merchant not found: " + merchantId));
                        }
                        Integer merchantDelay = mRow.getInteger("settlement_delay_days");
                        int effectiveDelayDays = merchantDelay != null ? merchantDelay : defaultSettlementDelayDays;
                        Instant effectiveOrderEnd = periodEnd;
                        if (effectiveDelayDays > 0) {
                            Instant cutoff = Instant.now().minus(effectiveDelayDays, ChronoUnit.DAYS);
                            if (cutoff.isBefore(effectiveOrderEnd)) {
                                effectiveOrderEnd = cutoff;
                            }
                        }
                        Instant finalOrderEnd = effectiveOrderEnd;
                        return Future.all(
                                        ledgerPort.getAccountBalance(scope,
                                                new AccountSpec("MERCHANT_SETTLEMENT_PAYABLE", merchantId, "CNY")),
                                        ledgerPort.getAccountBalance(scope,
                                                new AccountSpec("MERCHANT_CLAWBACK_RECEIVABLE", merchantId, "CNY")))
                                .compose(balAll -> {
                                    long snapshotCents = ((MallLedgerPort.LedgerAccountBalance) balAll.resultAt(0))
                                            .totalBalanceCents();
                                    long debtSnapshotCents = Math.max(0L,
                                            ((MallLedgerPort.LedgerAccountBalance) balAll.resultAt(1)).totalBalanceCents());
                                    String settlementNo = idGenerator.nextId("STL");

                                    return pool.withTransaction(conn -> {
                                        Future<List<Row>> orderRowsFut = !finalOrderEnd.isAfter(periodStart)
                                                ? Future.succeededFuture(List.of())
                                                : query(conn, """
                                                        SELECT o.order_no, o.payable_amount_cents, o.settled_platform_promo_cents,
                                                               o.settled_commission_cents, o.completed_at,
                                                               COALESCE((
                                                                   SELECT SUM(a.refund_buyer_cents)
                                                                   FROM mall_after_sale a
                                                                   WHERE a.tenant_id = o.tenant_id
                                                                     AND a.order_no = o.order_no
                                                                     AND a.status = 'REFUNDED'
                                                                     AND a.order_settled_snapshot = 0
                                                               ), 0) AS pre_complete_refund_buyer
                                                        FROM mall_order o
                                                        WHERE o.tenant_id = ?
                                                          AND o.merchant_id = ?
                                                          AND o.status = 'COMPLETED'
                                                          AND o.completed_at >= ?
                                                          AND o.completed_at < ?
                                                          AND NOT EXISTS (
                                                              SELECT 1 FROM mall_merchant_settlement_item si
                                                              WHERE si.tenant_id = o.tenant_id
                                                                AND si.item_type = 'ORDER'
                                                                AND si.biz_no = o.order_no
                                                                AND si.active_flag = 1
                                                          )
                                                        ORDER BY o.id ASC
                                                        """, tenantId, merchantId, startUtc, utc(finalOrderEnd))
                                                        .map(MerchantSettlementService::toRowList);

                                        return orderRowsFut.compose(orderRows -> query(conn, """
                                                SELECT a.after_sale_no, a.order_no, a.refund_buyer_cents,
                                                       a.refund_platform_promo_cents, a.refund_commission_cents,
                                                       a.receivable_advance_cents, a.receivable_advance_flag,
                                                       a.refunded_at
                                                FROM mall_after_sale a
                                                WHERE a.tenant_id = ?
                                                  AND a.merchant_id = ?
                                                  AND a.status = 'REFUNDED'
                                                  AND a.order_settled_snapshot = 1
                                                  AND a.refunded_at >= ?
                                                  AND a.refunded_at < ?
                                                  AND NOT EXISTS (
                                                      SELECT 1 FROM mall_merchant_settlement_item si
                                                      WHERE si.tenant_id = a.tenant_id
                                                        AND si.item_type = 'AFTER_SALE'
                                                        AND si.biz_no = a.after_sale_no
                                                        AND si.active_flag = 1
                                                  )
                                                ORDER BY a.id ASC
                                                """, tenantId, merchantId, startUtc, endUtc)
                                        .compose(afterSaleRows -> {
                                            if (orderRows.size() == 0 && afterSaleRows.size() == 0) {
                                                return Future.failedFuture(new B2b2cException(
                                                        B2b2cErrorCode.SETTLEMENT_EMPTY_PERIOD, "periodStart",
                                                        "No unclaimed completed orders or post-settlement refunds in period"));
                                            }
                                            var drafts = new ArrayList<DraftItem>(
                                                    orderRows.size() + afterSaleRows.size());
                                            var claimedOrderNos = new ArrayList<String>(orderRows.size());
                                            int orderCount = 0;
                                            int afterSaleCount = 0;
                                            long grossOrderAmountCents = 0L;
                                            long commissionCents = 0L;
                                            long refundClawbackCents = 0L;
                                            long debtAdvanceCents = 0L;
                                            long netSettlementCents = 0L;

                                            for (Row row : orderRows) {
                                                String orderNo = row.getString("order_no");
                                                claimedOrderNos.add(orderNo);
                                                long payable = row.getLong("payable_amount_cents");
                                                long preRefund = row.getLong("pre_complete_refund_buyer");
                                                long promo = row.getLong("settled_platform_promo_cents");
                                                long comm = row.getLong("settled_commission_cents");
                                                long grossBase = Math.addExact(payable - preRefund, promo);
                                                long netImpact = grossBase - comm;
                                                orderCount++;
                                                grossOrderAmountCents = Math.addExact(grossOrderAmountCents, grossBase);
                                                commissionCents = Math.addExact(commissionCents, comm);
                                                netSettlementCents = Math.addExact(netSettlementCents, netImpact);
                                                drafts.add(new DraftItem("ORDER", orderNo, orderNo,
                                                        grossBase, promo, comm, netImpact,
                                                        row.getLocalDateTime("completed_at")));
                                            }
                                            for (Row row : afterSaleRows) {
                                                String asNo = row.getString("after_sale_no");
                                                String orderNo = row.getString("order_no");
                                                long refundBuyer = row.getLong("refund_buyer_cents");
                                                long refundPromo = row.getLong("refund_platform_promo_cents");
                                                long refundComm = row.getLong("refund_commission_cents");
                                                long clawback = Math.addExact(refundBuyer, refundPromo) - refundComm;
                                                long netImpact = -clawback;
                                                if (row.getInteger("receivable_advance_flag") != 0) {
                                                    debtAdvanceCents = Math.addExact(
                                                            debtAdvanceCents, row.getLong("receivable_advance_cents"));
                                                }
                                                afterSaleCount++;
                                                refundClawbackCents = Math.addExact(refundClawbackCents, clawback);
                                                netSettlementCents = Math.addExact(netSettlementCents, netImpact);
                                                drafts.add(new DraftItem("AFTER_SALE", asNo, orderNo,
                                                        refundBuyer, refundPromo, refundComm, netImpact,
                                                        row.getLocalDateTime("refunded_at")));
                                            }

                                            int finalOrderCount = orderCount;
                                            int finalAfterSaleCount = afterSaleCount;
                                            long finalGross = grossOrderAmountCents;
                                            long finalComm = commissionCents;
                                            long finalClawback = refundClawbackCents;
                                            long finalDebtAdvance = debtAdvanceCents;
                                            long finalNet = netSettlementCents;

                                            return sumDebtOffsetsForOrders(conn, tenantId, merchantId, claimedOrderNos)
                                                    .compose(debtOffsetCents -> query(conn, """
                                                                    INSERT INTO mall_merchant_settlement (
                                                                        tenant_id, settlement_no, merchant_id,
                                                                        period_start, period_end,
                                                                        order_count, after_sale_count,
                                                                        gross_order_amount_cents, commission_cents,
                                                                        refund_clawback_cents, debt_advance_cents,
                                                                        debt_offset_cents, net_settlement_cents,
                                                                        ledger_balance_snapshot_cents,
                                                                        debt_balance_snapshot_cents, status
                                                                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'GENERATED')
                                                                    """,
                                                                    tenantId, settlementNo, merchantId,
                                                                    startUtc, endUtc,
                                                                    finalOrderCount, finalAfterSaleCount,
                                                                    finalGross, finalComm,
                                                                    finalClawback, finalDebtAdvance,
                                                                    debtOffsetCents, finalNet,
                                                                    snapshotCents, debtSnapshotCents)
                                                            .compose(res -> {
                                                                long settlementId = insertedId(res);
                                                                Future<Void> itemChain = Future.succeededFuture();
                                                                for (DraftItem item : drafts) {
                                                                    itemChain = itemChain.compose(ignored -> query(conn, """
                                                                            INSERT INTO mall_merchant_settlement_item (
                                                                                tenant_id, settlement_id, settlement_no,
                                                                                merchant_id, item_type, biz_no, order_no,
                                                                                gross_amount_cents, platform_promo_cents,
                                                                                commission_cents, net_impact_cents,
                                                                                biz_settled_at, active_flag
                                                                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)
                                                                            """,
                                                                            tenantId, settlementId, settlementNo,
                                                                            merchantId, item.itemType(), item.bizNo(),
                                                                            item.orderNo(), item.grossAmountCents(),
                                                                            item.platformPromoCents(), item.commissionCents(),
                                                                            item.netImpactCents(), item.bizSettledAt())
                                                                            .mapEmpty());
                                                                }
                                                                return itemChain
                                                                        .recover(cause -> {
                                                                            if (duplicateConstraint(cause,
                                                                                    "uk_mall_m_settle_item_active")) {
                                                                                return Future.failedFuture(new B2b2cException(
                                                                                        B2b2cErrorCode.SETTLEMENT_STATE_CONFLICT,
                                                                                        "settlementNo",
                                                                                        "Settlement items already claimed concurrently"));
                                                                            }
                                                                            return Future.failedFuture(cause);
                                                                        })
                                                                        .compose(ignored -> loadDetail(conn, tenantId, settlementId));
                                                            }));
                                        }));
                                    });
                                });
                    });
        });
    }

    public Future<SettlementDetail> cancelSettlement(MallScope scope, String settlementNo) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            String normalizedNo = requireNonBlank(settlementNo, "settlementNo", 64);
            String tenantId = scope.tenantId();
            return pool.withTransaction(conn -> first(conn,
                            "SELECT * FROM mall_merchant_settlement WHERE tenant_id = ? AND settlement_no = ? FOR UPDATE",
                            tenantId, normalizedNo)
                    .compose(row -> {
                        if (row == null) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.SETTLEMENT_NOT_FOUND, "settlementNo",
                                    "Settlement not found: " + normalizedNo));
                        }
                        String status = row.getString("status");
                        if (!"GENERATED".equals(status) && !"CONFIRMED".equals(status)) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.SETTLEMENT_STATE_CONFLICT, "status",
                                    "Settlement cannot be cancelled in status: " + status));
                        }
                        long id = row.getLong("id");
                        return query(conn, """
                                        UPDATE mall_merchant_settlement
                                        SET status = 'CANCELLED', version = version + 1, updated_at = ?
                                        WHERE tenant_id = ? AND id = ?
                                        """, now(), tenantId, id)
                                .compose(ignored -> query(conn, """
                                        UPDATE mall_merchant_settlement_item
                                        SET active_flag = NULL
                                        WHERE tenant_id = ? AND settlement_id = ?
                                        """, tenantId, id))
                                .compose(ignored -> loadDetail(conn, tenantId, id));
                    }));
        });
    }

    public Future<Void> exportSettlementsCsv(MallScope scope, Long merchantId, String status,
                                             Instant from, Instant to, boolean bom,
                                             HttpServerResponse response) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(response != null, "response", "response is required");
            if (from != null && to != null) {
                require(to.isAfter(from), "to", "to must be after from");
            }
            String normStatus = normalizeOptional(status, "status", 24);
            var where = new StringBuilder("WHERE tenant_id = ?");
            var args = new ArrayList<Object>();
            args.add(scope.tenantId());
            if (merchantId != null) {
                where.append(" AND merchant_id = ?");
                args.add(merchantId);
            }
            if (normStatus != null) {
                where.append(" AND status = ?");
                args.add(normStatus);
            }
            if (from != null) {
                where.append(" AND created_at >= ?");
                args.add(utc(from));
            }
            if (to != null) {
                where.append(" AND created_at < ?");
                args.add(utc(to));
            }
            String sql = """
                    SELECT settlement_no, merchant_id, status, period_start, period_end,
                           order_count, after_sale_count, gross_order_amount_cents, commission_cents,
                           refund_clawback_cents, debt_advance_cents, debt_offset_cents,
                           net_settlement_cents, ledger_balance_snapshot_cents, debt_balance_snapshot_cents,
                           withdrawal_no, confirmed_at, paid_at, created_at
                    FROM mall_merchant_settlement
                    """ + where + " ORDER BY id DESC";
            String scopeTag = merchantId == null ? "all" : "m" + merchantId;
            String filename = "mall-settlements-" + scopeTag + "-" + MallCsvStream.todaySuffix() + ".csv";
            return MallCsvStream.stream(pool, sql, Tuple.from(args), filename, SETTLEMENT_CSV_HEADER, bom,
                    response, MerchantSettlementService::formatSettlementCsvRow);
        });
    }

    private static String formatSettlementCsvRow(Row row) {
        long net = row.getLong("net_settlement_cents");
        return MallCsvStream.row(
                MallCsvStream.text(row.getString("settlement_no")),
                Long.toUnsignedString(row.getLong("merchant_id")),
                MallCsvStream.text(row.getString("status")),
                MallCsvStream.utcCell(row, "period_start"),
                MallCsvStream.utcCell(row, "period_end"),
                Integer.toString(row.getInteger("order_count")),
                Integer.toString(row.getInteger("after_sale_count")),
                MallCsvStream.cents(row.getLong("gross_order_amount_cents")),
                MallCsvStream.cents(row.getLong("commission_cents")),
                MallCsvStream.cents(row.getLong("refund_clawback_cents")),
                MallCsvStream.cents(row.getLong("debt_advance_cents")),
                MallCsvStream.cents(row.getLong("debt_offset_cents")),
                MallCsvStream.cents(net),
                MallCsvStream.yuan(net),
                MallCsvStream.cents(row.getLong("ledger_balance_snapshot_cents")),
                MallCsvStream.cents(row.getLong("debt_balance_snapshot_cents")),
                MallCsvStream.text(row.getString("withdrawal_no")),
                MallCsvStream.utcCell(row, "confirmed_at"),
                MallCsvStream.utcCell(row, "paid_at"),
                MallCsvStream.utcCell(row, "created_at"));
    }

    private static List<Row> toRowList(RowSet<Row> rs) {
        var list = new ArrayList<Row>(rs.size());
        for (Row row : rs) {
            list.add(row);
        }
        return list;
    }

    public Future<SettlementDetail> confirmSettlement(MallScope scope, MerchantPrincipal actor, String settlementNo) {
        return checked(() -> {
            require(scope != null && actor != null, "principal", "Merchant authentication is required");
            if (actor.roleCode() != MerchantRole.OWNER && actor.roleCode() != MerchantRole.FINANCE) {
                return Future.failedFuture(new B2b2cException(
                        B2b2cErrorCode.MERCHANT_ROLE_FORBIDDEN, "roleCode",
                        "Only OWNER or FINANCE can confirm settlements"));
            }
            String normalizedNo = requireNonBlank(settlementNo, "settlementNo", 64);
            String tenantId = scope.tenantId();
            long merchantId = actor.merchantId();
            return pool.withTransaction(conn -> first(conn,
                            "SELECT * FROM mall_merchant_settlement WHERE tenant_id = ? AND settlement_no = ? FOR UPDATE",
                            tenantId, normalizedNo)
                    .compose(row -> {
                        if (row == null || row.getLong("merchant_id") != merchantId) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.SETTLEMENT_NOT_FOUND, "settlementNo",
                                    "Settlement not found: " + normalizedNo));
                        }
                        if (!"GENERATED".equals(row.getString("status"))) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.SETTLEMENT_STATE_CONFLICT, "status",
                                    "Settlement cannot be confirmed in status: " + row.getString("status")));
                        }
                        long id = row.getLong("id");
                        return query(conn, """
                                        UPDATE mall_merchant_settlement
                                        SET status = 'CONFIRMED', confirmed_by = ?, confirmed_at = ?, version = version + 1
                                        WHERE id = ?
                                        """, actor.operatorId(), now(), id)
                                .compose(ignored -> loadDetail(conn, tenantId, id));
                    }));
        });
    }

    public Future<PageResult<SettlementDetail>> listAdminSettlements(MallScope scope, Long merchantId,
                                                                     String status, int page, int pageSize) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            return listSettlements(scope.tenantId(), merchantId, status, page, pageSize);
        });
    }

    public Future<PageResult<SettlementDetail>> listMerchantSettlements(MallScope scope, MerchantPrincipal actor,
                                                                        String status, int page, int pageSize) {
        return checked(() -> {
            require(scope != null && actor != null, "principal", "Merchant authentication is required");
            if (actor.roleCode() != MerchantRole.OWNER && actor.roleCode() != MerchantRole.FINANCE) {
                return Future.failedFuture(new B2b2cException(
                        B2b2cErrorCode.MERCHANT_ROLE_FORBIDDEN, "roleCode",
                        "Only OWNER or FINANCE can read settlements"));
            }
            return listSettlements(scope.tenantId(), actor.merchantId(), status, page, pageSize);
        });
    }

    private Future<PageResult<SettlementDetail>> listSettlements(String tenantId, Long merchantId,
                                                                 String status, int page, int pageSize) {
        require(page >= 1, "page", "page must be >= 1");
        require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
        String normStatus = normalizeOptional(status, "status", 24);
        var where = new StringBuilder("WHERE tenant_id = ?");
        var args = new ArrayList<Object>();
        args.add(tenantId);
        if (merchantId != null) {
            where.append(" AND merchant_id = ?");
            args.add(merchantId);
        }
        if (normStatus != null) {
            where.append(" AND status = ?");
            args.add(normStatus);
        }
        return first(pool, "SELECT COUNT(*) AS cnt FROM mall_merchant_settlement " + where, args.toArray())
                .compose(countRow -> {
                    long total = countRow == null ? 0L : countRow.getLong("cnt");
                    if (total == 0L) {
                        return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                    }
                    var listArgs = new ArrayList<>(args);
                    listArgs.add(pageSize);
                    listArgs.add((page - 1) * pageSize);
                    return query(pool, "SELECT * FROM mall_merchant_settlement " + where
                                    + " ORDER BY id DESC LIMIT ? OFFSET ?", listArgs.toArray())
                            .compose(rs -> {
                                List<MerchantSettlement> settlements = rows(rs, MerchantSettlementService::mapSettlement);
                                return attachItems(pool, tenantId, settlements)
                                        .map(details -> new PageResult<>(details, total, page, pageSize));
                            });
                });
    }

    private Future<SettlementDetail> loadDetail(SqlClient client, String tenantId, long settlementId) {
        return first(client, "SELECT * FROM mall_merchant_settlement WHERE tenant_id = ? AND id = ?",
                tenantId, settlementId).compose(row -> {
            if (row == null) {
                return Future.failedFuture(new B2b2cException(
                        B2b2cErrorCode.SETTLEMENT_NOT_FOUND, "Settlement not found"));
            }
            MerchantSettlement s = mapSettlement(row);
            return query(client, """
                            SELECT * FROM mall_merchant_settlement_item
                            WHERE tenant_id = ? AND settlement_id = ?
                            ORDER BY id ASC
                            """, tenantId, settlementId)
                    .map(rs -> new SettlementDetail(s, rows(rs, MerchantSettlementService::mapItem)));
        });
    }

    private Future<List<SettlementDetail>> attachItems(SqlClient client, String tenantId,
                                                       List<MerchantSettlement> settlements) {
        if (settlements.isEmpty()) {
            return Future.succeededFuture(List.of());
        }
        var placeholders = new StringBuilder();
        var args = new ArrayList<Object>(settlements.size() + 1);
        args.add(tenantId);
        for (int i = 0; i < settlements.size(); i++) {
            if (i > 0) {
                placeholders.append(',');
            }
            placeholders.append('?');
            args.add(settlements.get(i).id());
        }
        return query(client, "SELECT * FROM mall_merchant_settlement_item WHERE tenant_id = ? AND settlement_id IN ("
                        + placeholders + ") ORDER BY id ASC", args.toArray())
                .map(rs -> {
                    Map<Long, List<SettlementItem>> bySettleId = new LinkedHashMap<>();
                    for (Row row : rs) {
                        SettlementItem item = mapItem(row);
                        bySettleId.computeIfAbsent(item.settlementId(), k -> new ArrayList<>()).add(item);
                    }
                    var out = new ArrayList<SettlementDetail>(settlements.size());
                    for (MerchantSettlement s : settlements) {
                        out.add(new SettlementDetail(s, List.copyOf(bySettleId.getOrDefault(s.id(), List.of()))));
                    }
                    return out;
                });
    }

    private static Future<Long> sumDebtOffsetsForOrders(SqlConnection conn, String tenantId, long merchantId,
                                                        List<String> orderNos) {
        if (orderNos.isEmpty()) {
            return Future.succeededFuture(0L);
        }
        String marks = String.join(",", Collections.nCopies(orderNos.size(), "?"));
        var args = new ArrayList<Object>(orderNos.size() + 2);
        args.add(tenantId);
        args.add(merchantId);
        args.addAll(orderNos);
        return conn.preparedQuery("""
                        SELECT COALESCE(SUM(-delta_cents), 0) AS total_offset
                        FROM mall_merchant_debt_log
                        WHERE tenant_id = ?
                          AND merchant_id = ?
                          AND change_type = 'SETTLEMENT_AUTO_OFFSET'
                          AND ref_type = 'ORDER'
                          AND ref_no IN (%s)
                        """.formatted(marks))
                .execute(Tuple.from(args))
                .map(rs -> rs.size() == 0 ? 0L : Math.max(0L, rs.iterator().next().getLong("total_offset")));
    }

    private static MerchantSettlement mapSettlement(Row row) {
        return new MerchantSettlement(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("settlement_no"),
                row.getLong("merchant_id"),
                instant(row, "period_start"),
                instant(row, "period_end"),
                row.getInteger("order_count"),
                row.getInteger("after_sale_count"),
                row.getLong("gross_order_amount_cents"),
                row.getLong("commission_cents"),
                row.getLong("refund_clawback_cents"),
                row.getLong("debt_advance_cents"),
                row.getLong("debt_offset_cents"),
                row.getLong("net_settlement_cents"),
                row.getLong("ledger_balance_snapshot_cents"),
                row.getLong("debt_balance_snapshot_cents"),
                row.getString("status"),
                row.getString("withdrawal_no"),
                row.getLong("confirmed_by"),
                instant(row, "confirmed_at"),
                instant(row, "paid_at"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static SettlementItem mapItem(Row row) {
        return new SettlementItem(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("settlement_id"),
                row.getString("settlement_no"),
                row.getLong("merchant_id"),
                row.getString("item_type"),
                row.getString("biz_no"),
                row.getString("order_no"),
                row.getLong("gross_amount_cents"),
                row.getLong("platform_promo_cents"),
                row.getLong("commission_cents"),
                row.getLong("net_impact_cents"),
                instant(row, "biz_settled_at"),
                instant(row, "created_at"));
    }

    private record DraftItem(
            String itemType,
            String bizNo,
            String orderNo,
            long grossAmountCents,
            long platformPromoCents,
            long commissionCents,
            long netImpactCents,
            LocalDateTime bizSettledAt) {}
}
