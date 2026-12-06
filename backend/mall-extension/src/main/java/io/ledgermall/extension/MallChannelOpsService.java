package io.ledgermall.extension;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.PaymentGateway;
import io.ledgermall.core.spi.PaymentGateway.GatewayBillItem;
import io.ledgermall.core.spi.PaymentGateway.GatewayBillRequest;
import io.ledgermall.core.spi.PaymentGateway.GatewayBillResult;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.mysqlclient.MySQLClient;
import io.vertx.mysqlclient.MySQLException;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Manages payment channel configuration/health, callback audit &amp; anti-replay logs,
 * and T+1 channel bill reconciliation against local trade/refund records and ledger clearing accounts.
 */
public final class MallChannelOpsService {
    private static final String DEFAULT_TENANT = MallScope.DEFAULT_TENANT;

    private final Pool pool;
    private final PaymentGatewayRegistry gatewayRegistry;
    private final MallLedgerPort ledgerPort;
    private final BizIdGenerator idGenerator;

    public MallChannelOpsService(Pool pool,
                                 PaymentGatewayRegistry gatewayRegistry,
                                 MallLedgerPort ledgerPort,
                                 BizIdGenerator idGenerator) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.gatewayRegistry = Objects.requireNonNull(gatewayRegistry, "gatewayRegistry");
        this.ledgerPort = Objects.requireNonNull(ledgerPort, "ledgerPort");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
    }

    public Future<List<ChannelStatusView>> listPublicChannels(String tenantId) {
        return listAdminChannels(tenantId).map(list -> list.stream()
                .filter(c -> c.enabled() && c.configured())
                .toList());
    }

    public Future<List<ChannelStatusView>> listAdminChannels(String tenantId) {
        String effectiveTenant = (tenantId == null || tenantId.isBlank()) ? DEFAULT_TENANT : tenantId;
        return pool.preparedQuery("""
                        SELECT channel_code, display_name, enabled, remark, updated_at
                        FROM mall_payment_channel_config
                        WHERE tenant_id = ?
                        ORDER BY id ASC
                        """)
                .execute(Tuple.of(effectiveTenant))
                .map(rs -> {
                    var cfgMap = new LinkedHashMap<String, DbChannelRow>();
                    for (Row row : rs) {
                        cfgMap.put(row.getString("channel_code"), new DbChannelRow(
                                row.getString("channel_code"),
                                row.getString("display_name"),
                                row.getInteger("enabled") != 0,
                                row.getString("remark"),
                                instant(row, "updated_at")));
                    }
                    var views = new ArrayList<ChannelStatusView>();
                    // 1. LEDGER_BALANCE
                    DbChannelRow balCfg = cfgMap.get("LEDGER_BALANCE");
                    boolean balEnabled = balCfg == null || balCfg.enabled();
                    views.add(new ChannelStatusView(
                            "LEDGER_BALANCE",
                            balCfg != null ? balCfg.displayName() : "账本余额支付",
                            balEnabled,
                            true,
                            balEnabled,
                            "INTERNAL_LEDGER",
                            List.of("BALANCE"),
                            balCfg != null ? balCfg.remark() : null,
                            balCfg != null ? balCfg.updatedAt() : null));

                    // 2. Registered PaymentGateways
                    for (PaymentGateway gw : gatewayRegistry.listAll()) {
                        String code = gw.channelCode();
                        DbChannelRow db = cfgMap.get(code);
                        boolean enabled = db == null || db.enabled();
                        boolean configured = gw.isConfigured();
                        views.add(new ChannelStatusView(
                                code,
                                db != null ? db.displayName() : code,
                                enabled,
                                configured,
                                enabled && configured,
                                gw.credentialMode(),
                                gw.supportedTradeTypes(),
                                db != null ? db.remark() : null,
                                db != null ? db.updatedAt() : null));
                    }
                    return List.copyOf(views);
                });
    }

    public Future<ChannelStatusView> updateChannelEnabled(String tenantId, String channelCode,
                                                          boolean enabled, String remark, Long operatorId) {
        String effectiveTenant = (tenantId == null || tenantId.isBlank()) ? DEFAULT_TENANT : tenantId;
        String code = channelCode == null ? "" : channelCode.strip().toUpperCase(Locale.ROOT);
        if (!"LEDGER_BALANCE".equals(code) && gatewayRegistry.find(code).isEmpty()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_NOT_FOUND, "channelCode",
                    "Unsupported payment channel: " + channelCode));
        }
        String normRemark = (remark == null || remark.isBlank()) ? null : remark.strip();
        return pool.preparedQuery("""
                        INSERT INTO mall_payment_channel_config
                            (tenant_id, channel_code, display_name, enabled, remark, updated_by, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                        ON DUPLICATE KEY UPDATE
                            enabled = VALUES(enabled),
                            remark = COALESCE(VALUES(remark), remark),
                            updated_by = VALUES(updated_by),
                            updated_at = UTC_TIMESTAMP(3)
                        """)
                .execute(Tuple.of(effectiveTenant, code, code, enabled ? 1 : 0, normRemark, operatorId))
                .compose(ignored -> listAdminChannels(effectiveTenant))
                .map(list -> list.stream()
                        .filter(v -> v.channelCode().equals(code))
                        .findFirst()
                        .orElseThrow());
    }

    /**
     * Records a callback audit entry and guards against replay using {@code uk_mall_pay_cb_event}
     * when {@code eventId} is non-null and signature verification succeeded.
     */
    public Future<CallbackRecordResult> recordVerifiedCallbackAndCheckReplay(
            String tenantId, String channelCode, String eventType, String eventId,
            String bizNo, String gatewayTradeNo, Map<String, String> headers,
            String rawBody, String decryptedPayload) {
        String effectiveTenant = (tenantId == null || tenantId.isBlank()) ? DEFAULT_TENANT : tenantId;
        String cbNo = idGenerator.nextId("CB");
        String normEventId = (eventId == null || eventId.isBlank()) ? null : eventId.strip();
        String headersJson = encodeHeaders(headers);
        return pool.preparedQuery("""
                        INSERT INTO mall_payment_callback_log
                            (tenant_id, callback_no, channel_code, event_type, event_id,
                             biz_no, gateway_trade_no, verify_status, process_status,
                             raw_headers_json, raw_body, decrypted_payload,
                             received_at, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 'VERIFIED', 'RECEIVED', ?, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                        """)
                .execute(Tuple.of(effectiveTenant, cbNo, channelCode, eventType, normEventId,
                        bizNo, gatewayTradeNo, headersJson, rawBody, decryptedPayload))
                .map(res -> {
                    long id = res.property(MySQLClient.LAST_INSERTED_ID);
                    return new CallbackRecordResult(id, cbNo, false);
                })
                .recover(cause -> {
                    if (isDuplicateKey(cause, "uk_mall_pay_cb_event")) {
                        return recordAuditOnly(effectiveTenant, channelCode, eventType, bizNo, gatewayTradeNo,
                                "VERIFIED", "DUPLICATE_IGNORED", headersJson, rawBody,
                                decryptedPayload, "Duplicate eventId ignored: " + normEventId)
                                .map(id -> new CallbackRecordResult(id, cbNo, true));
                    }
                    return Future.failedFuture(cause);
                });
    }

    public Future<Void> markCallbackProcessed(String tenantId, long logId, String processStatus, String errorMsg) {
        String effectiveTenant = (tenantId == null || tenantId.isBlank()) ? DEFAULT_TENANT : tenantId;
        String truncatedErr = truncate(errorMsg, 500);
        return pool.preparedQuery("""
                        UPDATE mall_payment_callback_log
                        SET process_status = ?, error_message = ?, processed_at = UTC_TIMESTAMP(3)
                        WHERE tenant_id = ? AND id = ?
                        """)
                .execute(Tuple.of(processStatus, truncatedErr, effectiveTenant, logId))
                .mapEmpty();
    }

    public Future<Void> recordFailedCallback(String tenantId, String channelCode, String eventType,
                                             String verifyStatus, Map<String, String> headers,
                                             String rawBody, String errorMsg) {
        String effectiveTenant = (tenantId == null || tenantId.isBlank()) ? DEFAULT_TENANT : tenantId;
        String headersJson = encodeHeaders(headers);
        // Store event_id = NULL on signature/parse failure so spoofed requests cannot poison anti-replay!
        return recordAuditOnly(effectiveTenant, channelCode, eventType, null, null,
                verifyStatus, "FAILED", headersJson, rawBody, null, errorMsg).mapEmpty();
    }

    private static String encodeHeaders(Map<String, String> headers) {
        var json = new JsonObject();
        if (headers != null) {
            headers.forEach(json::put);
        }
        return json.encode();
    }

    private Future<Long> recordAuditOnly(String tenantId, String channelCode, String eventType,
                                         String bizNo, String gatewayTradeNo,
                                         String verifyStatus, String processStatus,
                                         String headersJson, String rawBody,
                                         String decryptedPayload, String errorMsg) {
        String cbNo = idGenerator.nextId("CB");
        return pool.preparedQuery("""
                        INSERT INTO mall_payment_callback_log
                            (tenant_id, callback_no, channel_code, event_type, event_id,
                             biz_no, gateway_trade_no, verify_status, process_status,
                             raw_headers_json, raw_body, decrypted_payload, error_message,
                             received_at, processed_at, created_at)
                        VALUES (?, ?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                        """)
                .execute(Tuple.of(tenantId, cbNo, channelCode, eventType, bizNo, gatewayTradeNo,
                        verifyStatus, processStatus, headersJson, rawBody, decryptedPayload,
                        truncate(errorMsg, 500)))
                .map(res -> res.property(MySQLClient.LAST_INSERTED_ID));
    }

    public Future<PageResult<CallbackLogRecord>> listCallbackLogs(String tenantId, String channelCode,
                                                                  String verifyStatus, String bizNo,
                                                                  int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "page", "Invalid pagination parameters"));
        }
        String effectiveTenant = (tenantId == null || tenantId.isBlank()) ? DEFAULT_TENANT : tenantId;
        var where = new StringBuilder(" WHERE tenant_id = ?");
        var params = new ArrayList<Object>();
        params.add(effectiveTenant);
        if (channelCode != null && !channelCode.isBlank()) {
            where.append(" AND channel_code = ?");
            params.add(channelCode.strip().toUpperCase(Locale.ROOT));
        }
        if (verifyStatus != null && !verifyStatus.isBlank()) {
            where.append(" AND verify_status = ?");
            params.add(verifyStatus.strip().toUpperCase(Locale.ROOT));
        }
        if (bizNo != null && !bizNo.isBlank()) {
            where.append(" AND biz_no = ?");
            params.add(bizNo.strip());
        }
        return pool.preparedQuery("SELECT COUNT(*) AS cnt FROM mall_payment_callback_log" + where)
                .execute(Tuple.from(params))
                .compose(countRs -> {
                    long total = countRs.iterator().next().getLong("cnt");
                    if (total == 0L) {
                        return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                    }
                    var dataParams = new ArrayList<Object>(params);
                    dataParams.add(pageSize);
                    dataParams.add((page - 1) * pageSize);
                    return pool.preparedQuery("""
                                    SELECT id, callback_no, channel_code, event_type, event_id,
                                           biz_no, gateway_trade_no, verify_status, process_status,
                                           error_message, received_at, processed_at, created_at
                                    FROM mall_payment_callback_log
                                    """ + where + " ORDER BY id DESC LIMIT ? OFFSET ?")
                            .execute(Tuple.from(dataParams))
                            .map(rs -> {
                                var items = new ArrayList<CallbackLogRecord>(rs.size());
                                for (Row row : rs) {
                                    items.add(new CallbackLogRecord(
                                            row.getLong("id"),
                                            row.getString("callback_no"),
                                            row.getString("channel_code"),
                                            row.getString("event_type"),
                                            row.getString("event_id"),
                                            row.getString("biz_no"),
                                            row.getString("gateway_trade_no"),
                                            row.getString("verify_status"),
                                            row.getString("process_status"),
                                            row.getString("error_message"),
                                            instant(row, "received_at"),
                                            instant(row, "processed_at"),
                                            instant(row, "created_at")));
                                }
                                return new PageResult<>(items, total, page, pageSize);
                            });
                });
    }

    // ---- Channel T+1 Bill Reconciliation ----

    public Future<ChannelBillBatchRecord> reconcileChannelBill(MallScope scope, String channelCode,
                                                               String billDateStr, String rawBillType) {
        if (scope == null || channelCode == null || channelCode.isBlank()
                || billDateStr == null || billDateStr.isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "channelCode", "channelCode and billDate are required"));
        }
        String code = channelCode.strip().toUpperCase(Locale.ROOT);
        LocalDate billDate;
        try {
            billDate = LocalDate.parse(billDateStr.strip());
        } catch (Exception ex) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "billDate", "billDate must be yyyy-MM-dd"));
        }
        String billType = (rawBillType == null || rawBillType.isBlank())
                ? "ALL" : rawBillType.strip().toUpperCase(Locale.ROOT);
        PaymentGateway gateway = gatewayRegistry.require(code);
        if (!gateway.isConfigured()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.PAYMENT_CHANNEL_DISABLED, "channelCode",
                    "Channel is not configured: " + code));
        }

        Instant dayStart = billDate.atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant dayEnd = billDate.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);

        // Phase A: download bill outside DB TX, load local paid orders, refunded after-sales, and check ledger accounts
        return gateway.downloadBill(scope, new GatewayBillRequest(billDate.toString(), billType))
                .compose(billResult -> Future.all(
                                loadLocalPaidPayOrders(scope.tenantId(), code, dayStart, dayEnd),
                                loadLocalRefundedAfterSales(scope.tenantId(), code, dayStart, dayEnd),
                                ledgerPort.ensureAccounts(scope, List.of(
                                        new AccountSpec("PLATFORM_CASH_CLEARING", 1L, "CNY"),
                                        new AccountSpec("PLATFORM_REFUND_PAYABLE", 1L, "CNY"))))
                        .compose(all -> {
                            Map<String, LocalBizRow> localPays = all.resultAt(0);
                            Map<String, LocalBizRow> localRefunds = all.resultAt(1);
                            return persistReconcileBatch(
                                    scope.tenantId(), code, billDate, billType,
                                    billResult, localPays, localRefunds);
                        }));
    }

    private Future<Map<String, LocalBizRow>> loadLocalPaidPayOrders(String tenantId, String channelCode,
                                                                    Instant dayStart, Instant dayEnd) {
        return pool.preparedQuery("""
                        SELECT pay_order_no, gateway_trade_no, pay_amount_cents, ledger_tx_id
                        FROM mall_pay_order
                        WHERE tenant_id = ? AND pay_channel = ? AND status = 'PAID'
                          AND paid_at >= ? AND paid_at < ?
                        """)
                .execute(Tuple.of(tenantId, channelCode, utc(dayStart), utc(dayEnd)))
                .map(rs -> {
                    var map = new LinkedHashMap<String, LocalBizRow>();
                    for (Row row : rs) {
                        String no = row.getString("pay_order_no");
                        map.put(no, new LocalBizRow(no, row.getString("gateway_trade_no"),
                                row.getLong("pay_amount_cents"), row.getLong("ledger_tx_id") != null));
                    }
                    return map;
                });
    }

    private Future<Map<String, LocalBizRow>> loadLocalRefundedAfterSales(String tenantId, String channelCode,
                                                                         Instant dayStart, Instant dayEnd) {
        return pool.preparedQuery("""
                        SELECT a.after_sale_no, a.refund_no, a.gateway_refund_no,
                               a.refund_buyer_cents, a.refund_ledger_tx_id
                        FROM mall_after_sale a
                        JOIN mall_pay_order p ON p.tenant_id = a.tenant_id AND p.pay_order_no = a.pay_order_no
                        WHERE a.tenant_id = ? AND a.status = 'REFUNDED'
                          AND COALESCE(a.refund_channel, p.pay_channel) = ?
                          AND a.refunded_at >= ? AND a.refunded_at < ?
                        """)
                .execute(Tuple.of(tenantId, channelCode, utc(dayStart), utc(dayEnd)))
                .map(rs -> {
                    var map = new LinkedHashMap<String, LocalBizRow>();
                    for (Row row : rs) {
                        String asNo = row.getString("after_sale_no");
                        String rfNo = row.getString("refund_no");
                        var item = new LocalBizRow(asNo, row.getString("gateway_refund_no"),
                                row.getLong("refund_buyer_cents"), row.getLong("refund_ledger_tx_id") != null);
                        map.put(asNo, item);
                        if (rfNo != null && !rfNo.isBlank()) {
                            map.put(rfNo, item);
                        }
                    }
                    return map;
                });
    }

    private Future<ChannelBillBatchRecord> persistReconcileBatch(
            String tenantId, String channelCode, LocalDate billDate, String billType,
            GatewayBillResult billResult, Map<String, LocalBizRow> localPays,
            Map<String, LocalBizRow> localRefunds) {
        long channelPaidTotal = 0L;
        long channelRefundTotal = 0L;
        long channelFeeTotal = 0L;
        long ledgerClearingTotal = 0L;
        long ledgerRefundTotal = 0L;
        int matchedCount = 0;
        int discrepancyCount = 0;

        var matchedLocalPays = new java.util.HashSet<String>();
        var matchedLocalRefunds = new java.util.HashSet<String>();
        var itemRows = new ArrayList<BillItemDraft>();

        for (LocalBizRow lr : localPays.values()) {
            if (lr.hasLedgerTx()) {
                ledgerClearingTotal = Math.addExact(ledgerClearingTotal, lr.amountCents());
            }
        }
        var seenRefundAs = new java.util.HashSet<String>();
        for (LocalBizRow lr : localRefunds.values()) {
            if (seenRefundAs.add(lr.bizNo()) && lr.hasLedgerTx()) {
                ledgerRefundTotal = Math.addExact(ledgerRefundTotal, lr.amountCents());
            }
        }

        for (GatewayBillItem item : billResult.items()) {
            boolean isRefund = "REFUND".equalsIgnoreCase(item.tradeType());
            if (isRefund) {
                channelRefundTotal = Math.addExact(channelRefundTotal, item.amountCents());
            } else {
                channelPaidTotal = Math.addExact(channelPaidTotal, item.amountCents());
            }
            channelFeeTotal = Math.addExact(channelFeeTotal, item.feeCents());

            LocalBizRow local = isRefund
                    ? localRefunds.get(item.bizNo())
                    : localPays.get(item.bizNo());
            if (local == null) {
                discrepancyCount++;
                itemRows.add(new BillItemDraft(item.tradeType(), item.bizNo(), item.gatewayTradeNo(),
                        item.amountCents(), item.feeCents(), 0L, "LOCAL_MISSING",
                        "Local record missing for channel item " + item.bizNo(), item.tradeTime()));
            } else {
                if (isRefund) {
                    matchedLocalRefunds.add(local.bizNo());
                } else {
                    matchedLocalPays.add(local.bizNo());
                }
                if (local.amountCents() != item.amountCents()) {
                    discrepancyCount++;
                    itemRows.add(new BillItemDraft(item.tradeType(), local.bizNo(), item.gatewayTradeNo(),
                            item.amountCents(), item.feeCents(), local.amountCents(), "AMOUNT_MISMATCH",
                            "Channel=" + item.amountCents() + ", Local=" + local.amountCents(), item.tradeTime()));
                } else if (!local.hasLedgerTx() && local.amountCents() > 0L) {
                    discrepancyCount++;
                    itemRows.add(new BillItemDraft(item.tradeType(), local.bizNo(), item.gatewayTradeNo(),
                            item.amountCents(), item.feeCents(), local.amountCents(), "AMOUNT_MISMATCH",
                            "Missing ledger posting tx for matched record", item.tradeTime()));
                } else {
                    matchedCount++;
                    itemRows.add(new BillItemDraft(item.tradeType(), local.bizNo(), item.gatewayTradeNo(),
                            item.amountCents(), item.feeCents(), local.amountCents(), "MATCHED",
                            null, item.tradeTime()));
                }
            }
        }

        if (!"REFUND".equals(billType)) {
            for (LocalBizRow lp : localPays.values()) {
                if (!matchedLocalPays.contains(lp.bizNo())) {
                    discrepancyCount++;
                    itemRows.add(new BillItemDraft("PAY", lp.bizNo(), lp.gatewayTradeNo(),
                            0L, 0L, lp.amountCents(), "CHANNEL_MISSING",
                            "Local PAID payOrder missing from channel bill", null));
                }
            }
        }
        if (!"TRADE".equals(billType)) {
            var missingChecked = new java.util.HashSet<String>();
            for (LocalBizRow lr : localRefunds.values()) {
                if (missingChecked.add(lr.bizNo()) && !matchedLocalRefunds.contains(lr.bizNo())) {
                    discrepancyCount++;
                    itemRows.add(new BillItemDraft("REFUND", lr.bizNo(), lr.gatewayTradeNo(),
                            0L, 0L, lr.amountCents(), "CHANNEL_MISSING",
                            "Local REFUNDED after-sale missing from channel bill", null));
                }
            }
        }

        String status = discrepancyCount == 0 ? "RECONCILED" : "DISCREPANCY";
        String batchNo = idGenerator.nextId("CBILL");
        JsonObject detailJson = new JsonObject()
                .put("summary", billResult.rawSummary())
                .put("grossClearingInvariant", "FULL_GROSS_TO_PLATFORM_CASH_CLEARING")
                .put("channelFeeTotalCents", channelFeeTotal);

        final long fPaid = channelPaidTotal;
        final long fRefund = channelRefundTotal;
        final long fFee = channelFeeTotal;
        final long fLedgerClear = ledgerClearingTotal;
        final long fLedgerRef = ledgerRefundTotal;
        final int fMatched = matchedCount;
        final int fDiscrepancy = discrepancyCount;

        return pool.withTransaction(conn -> conn.preparedQuery("""
                        DELETE i FROM mall_channel_bill_item i
                        JOIN mall_channel_bill_batch b ON b.id = i.batch_id
                        WHERE b.tenant_id = ? AND b.channel_code = ? AND b.bill_date = ? AND b.bill_type = ?
                        """)
                .execute(Tuple.of(tenantId, channelCode, billDate.toString(), billType))
                .compose(ignored -> conn.preparedQuery("""
                        DELETE FROM mall_channel_bill_batch
                        WHERE tenant_id = ? AND channel_code = ? AND bill_date = ? AND bill_type = ?
                        """).execute(Tuple.of(tenantId, channelCode, billDate.toString(), billType)))
                .compose(ignored -> conn.preparedQuery("""
                        INSERT INTO mall_channel_bill_batch
                            (tenant_id, batch_no, channel_code, bill_date, bill_type, status,
                             channel_trade_count, channel_paid_total_cents, channel_refund_total_cents,
                             channel_fee_total_cents, ledger_clearing_total_cents, ledger_refund_total_cents,
                             matched_count, discrepancy_count, detail_json, reconciled_at, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                        """)
                        .execute(Tuple.from(new Object[]{
                                tenantId, batchNo, channelCode, billDate.toString(), billType, status,
                                billResult.items().size(), fPaid, fRefund, fFee,
                                fLedgerClear, fLedgerRef, fMatched, fDiscrepancy, detailJson.encode()
                        })))
                .compose(res -> {
                    long batchId = res.property(MySQLClient.LAST_INSERTED_ID);
                    Future<Void> itemChain = Future.succeededFuture();
                    for (BillItemDraft d : itemRows) {
                        itemChain = itemChain.compose(v -> conn.preparedQuery("""
                                        INSERT INTO mall_channel_bill_item
                                            (tenant_id, batch_id, batch_no, channel_code, bill_date, trade_type,
                                             biz_no, gateway_trade_no, channel_amount_cents, channel_fee_cents,
                                             local_amount_cents, reconcile_status, discrepancy_reason,
                                             trade_time, created_at)
                                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3))
                                        """)
                                .execute(Tuple.from(new Object[]{
                                        tenantId, batchId, batchNo, channelCode, billDate.toString(),
                                        d.tradeType(), d.bizNo(), d.gatewayTradeNo(),
                                        d.channelAmountCents(), d.channelFeeCents(), d.localAmountCents(),
                                        d.reconcileStatus(), d.reason(), utc(d.tradeTime())
                                }))
                                .mapEmpty());
                    }
                    return itemChain.compose(v -> conn.preparedQuery("""
                                    SELECT id, batch_no, channel_code, bill_date, bill_type, status,
                                           channel_trade_count, channel_paid_total_cents, channel_refund_total_cents,
                                           channel_fee_total_cents, ledger_clearing_total_cents,
                                           ledger_refund_total_cents, matched_count, discrepancy_count,
                                           error_message, reconciled_at, created_at
                                    FROM mall_channel_bill_batch
                                    WHERE id = ?
                                    """)
                            .execute(Tuple.of(batchId))
                            .map(rs -> mapBillBatch(rs.iterator().next())));
                }));
    }

    public Future<PageResult<ChannelBillBatchRecord>> listBillBatches(String tenantId, String channelCode,
                                                                      int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "page", "Invalid pagination parameters"));
        }
        String effectiveTenant = (tenantId == null || tenantId.isBlank()) ? DEFAULT_TENANT : tenantId;
        var where = new StringBuilder(" WHERE tenant_id = ?");
        var params = new ArrayList<Object>();
        params.add(effectiveTenant);
        if (channelCode != null && !channelCode.isBlank()) {
            where.append(" AND channel_code = ?");
            params.add(channelCode.strip().toUpperCase(Locale.ROOT));
        }
        return pool.preparedQuery("SELECT COUNT(*) AS cnt FROM mall_channel_bill_batch" + where)
                .execute(Tuple.from(params))
                .compose(countRs -> {
                    long total = countRs.iterator().next().getLong("cnt");
                    if (total == 0L) {
                        return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                    }
                    var dataParams = new ArrayList<Object>(params);
                    dataParams.add(pageSize);
                    dataParams.add((page - 1) * pageSize);
                    return pool.preparedQuery("""
                                    SELECT id, batch_no, channel_code, bill_date, bill_type, status,
                                           channel_trade_count, channel_paid_total_cents, channel_refund_total_cents,
                                           channel_fee_total_cents, ledger_clearing_total_cents,
                                           ledger_refund_total_cents, matched_count, discrepancy_count,
                                           error_message, reconciled_at, created_at
                                    FROM mall_channel_bill_batch
                                    """ + where + " ORDER BY bill_date DESC, id DESC LIMIT ? OFFSET ?")
                            .execute(Tuple.from(dataParams))
                            .map(rs -> {
                                var items = new ArrayList<ChannelBillBatchRecord>(rs.size());
                                for (Row row : rs) {
                                    items.add(mapBillBatch(row));
                                }
                                return new PageResult<>(items, total, page, pageSize);
                            });
                });
    }

    public Future<PageResult<ChannelBillItemRecord>> listBillItems(String tenantId, String batchNo,
                                                                   String reconcileStatus,
                                                                   int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "page", "Invalid pagination parameters"));
        }
        String effectiveTenant = (tenantId == null || tenantId.isBlank()) ? DEFAULT_TENANT : tenantId;
        var where = new StringBuilder(" WHERE tenant_id = ? AND batch_no = ?");
        var params = new ArrayList<Object>();
        params.add(effectiveTenant);
        params.add(batchNo.strip());
        if (reconcileStatus != null && !reconcileStatus.isBlank()) {
            where.append(" AND reconcile_status = ?");
            params.add(reconcileStatus.strip().toUpperCase(Locale.ROOT));
        }
        return pool.preparedQuery("SELECT COUNT(*) AS cnt FROM mall_channel_bill_item" + where)
                .execute(Tuple.from(params))
                .compose(countRs -> {
                    long total = countRs.iterator().next().getLong("cnt");
                    if (total == 0L) {
                        return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                    }
                    var dataParams = new ArrayList<Object>(params);
                    dataParams.add(pageSize);
                    dataParams.add((page - 1) * pageSize);
                    return pool.preparedQuery("""
                                    SELECT id, batch_no, channel_code, bill_date, trade_type,
                                           biz_no, gateway_trade_no, channel_amount_cents,
                                           channel_fee_cents, local_amount_cents, reconcile_status,
                                           discrepancy_reason, trade_time, created_at
                                    FROM mall_channel_bill_item
                                    """ + where + " ORDER BY id ASC LIMIT ? OFFSET ?")
                            .execute(Tuple.from(dataParams))
                            .map(rs -> {
                                var items = new ArrayList<ChannelBillItemRecord>(rs.size());
                                for (Row row : rs) {
                                    items.add(new ChannelBillItemRecord(
                                            row.getLong("id"),
                                            row.getString("batch_no"),
                                            row.getString("channel_code"),
                                            String.valueOf(row.getValue("bill_date")),
                                            row.getString("trade_type"),
                                            row.getString("biz_no"),
                                            row.getString("gateway_trade_no"),
                                            row.getLong("channel_amount_cents"),
                                            row.getLong("channel_fee_cents"),
                                            row.getLong("local_amount_cents"),
                                            row.getString("reconcile_status"),
                                            row.getString("discrepancy_reason"),
                                            instant(row, "trade_time"),
                                            instant(row, "created_at")));
                                }
                                return new PageResult<>(items, total, page, pageSize);
                            });
                });
    }

    private static ChannelBillBatchRecord mapBillBatch(Row row) {
        return new ChannelBillBatchRecord(
                row.getLong("id"),
                row.getString("batch_no"),
                row.getString("channel_code"),
                String.valueOf(row.getValue("bill_date")),
                row.getString("bill_type"),
                row.getString("status"),
                row.getInteger("channel_trade_count"),
                row.getLong("channel_paid_total_cents"),
                row.getLong("channel_refund_total_cents"),
                row.getLong("channel_fee_total_cents"),
                row.getLong("ledger_clearing_total_cents"),
                row.getLong("ledger_refund_total_cents"),
                row.getInteger("matched_count"),
                row.getInteger("discrepancy_count"),
                row.getString("error_message"),
                instant(row, "reconciled_at"),
                instant(row, "created_at"));
    }

    private static boolean isDuplicateKey(Throwable cause, String keyName) {
        Throwable cur = cause;
        while (cur != null) {
            if (cur instanceof MySQLException sqlEx && sqlEx.getErrorCode() == 1062) {
                return keyName == null || (sqlEx.getMessage() != null && sqlEx.getMessage().contains(keyName));
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static Instant instant(Row row, String col) {
        LocalDateTime dt = row.getLocalDateTime(col);
        return dt == null ? null : dt.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return null;
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }

    private record DbChannelRow(String channelCode, String displayName, boolean enabled,
                                String remark, Instant updatedAt) {}

    private record LocalBizRow(String bizNo, String gatewayTradeNo, long amountCents, boolean hasLedgerTx) {}

    private record BillItemDraft(String tradeType, String bizNo, String gatewayTradeNo,
                                 long channelAmountCents, long channelFeeCents, long localAmountCents,
                                 String reconcileStatus, String reason, Instant tradeTime) {}

    public record CallbackRecordResult(long id, String callbackNo, boolean duplicateIgnored) {}

    public record ChannelStatusView(
            String channelCode,
            String displayName,
            boolean enabled,
            boolean configured,
            boolean healthy,
            String credentialMode,
            List<String> supportedTradeTypes,
            String remark,
            Instant updatedAt) {}

    public record CallbackLogRecord(
            long id,
            String callbackNo,
            String channelCode,
            String eventType,
            String eventId,
            String bizNo,
            String gatewayTradeNo,
            String verifyStatus,
            String processStatus,
            String errorMessage,
            Instant receivedAt,
            Instant processedAt,
            Instant createdAt) {}

    public record ChannelBillBatchRecord(
            long id,
            String batchNo,
            String channelCode,
            String billDate,
            String billType,
            String status,
            int channelTradeCount,
            long channelPaidTotalCents,
            long channelRefundTotalCents,
            long channelFeeTotalCents,
            long ledgerClearingTotalCents,
            long ledgerRefundTotalCents,
            int matchedCount,
            int discrepancyCount,
            String errorMessage,
            Instant reconciledAt,
            Instant createdAt) {}

    public record ChannelBillItemRecord(
            long id,
            String batchNo,
            String channelCode,
            String billDate,
            String tradeType,
            String bizNo,
            String gatewayTradeNo,
            long channelAmountCents,
            long channelFeeCents,
            long localAmountCents,
            String reconcileStatus,
            String discrepancyReason,
            Instant tradeTime,
            Instant createdAt) {}
}
