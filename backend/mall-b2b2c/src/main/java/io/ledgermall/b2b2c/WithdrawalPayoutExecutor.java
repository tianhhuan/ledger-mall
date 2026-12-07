package io.ledgermall.b2b2c;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.b2b2c.MerchantWithdrawal.WithdrawalDetail;
import io.ledgermall.b2b2c.PayoutGateway.PayoutRequest;
import io.ledgermall.b2b2c.PayoutGateway.PayoutResult;
import io.ledgermall.b2b2c.PayoutGateway.PayoutStatus;
import io.ledgermall.channels.ChannelTransferOutcome.VerifiedTransferCallback;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.PayoutCompensatorHook.CompensateCounts;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static io.ledgermall.b2b2c.B2b2cSql.checked;
import static io.ledgermall.b2b2c.B2b2cSql.first;
import static io.ledgermall.b2b2c.B2b2cSql.now;
import static io.ledgermall.b2b2c.B2b2cSql.normalizeOptional;
import static io.ledgermall.b2b2c.B2b2cSql.query;
import static io.ledgermall.b2b2c.B2b2cSql.require;
import static io.ledgermall.b2b2c.B2b2cSql.requireNonBlank;
import static io.ledgermall.b2b2c.B2b2cSql.utc;
import static io.ledgermall.b2b2c.MerchantWithdrawalService.insertLog;
import static io.ledgermall.b2b2c.MerchantWithdrawalService.mapWithdrawal;
import static io.ledgermall.b2b2c.MerchantWithdrawalService.truncate;

/**
 * Package-private executor for merchant withdrawal payout attempts, channel RPCs,
 * async callbacks, pending payout convergence, and failure/success ledger transitions.
 */
final class WithdrawalPayoutExecutor {

    private final Pool pool;
    private final MallLedgerPort ledgerPort;
    private final MallOutboxPort outboxPort;
    private final BankAccountCipher bankAccountCipher;
    private final PayoutGatewayRegistry payoutGatewayRegistry;
    private final MerchantPayoutAccountService payoutAccountService;
    private final BizIdGenerator idGenerator;
    private final MerchantWithdrawalService parent;

    WithdrawalPayoutExecutor(Pool pool,
                             MallLedgerPort ledgerPort,
                             MallOutboxPort outboxPort,
                             BankAccountCipher bankAccountCipher,
                             PayoutGatewayRegistry payoutGatewayRegistry,
                             MerchantPayoutAccountService payoutAccountService,
                             BizIdGenerator idGenerator,
                             MerchantWithdrawalService parent) {
        this.pool = pool;
        this.ledgerPort = ledgerPort;
        this.outboxPort = outboxPort;
        this.bankAccountCipher = bankAccountCipher;
        this.payoutGatewayRegistry = payoutGatewayRegistry;
        this.payoutAccountService = payoutAccountService;
        this.idGenerator = idGenerator;
        this.parent = parent;
    }

    Future<WithdrawalDetail> approveAndPayout(MallScope scope, String withdrawalNo, String remark) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            String wdNo = requireNonBlank(withdrawalNo, "withdrawalNo", 64);
            String normRemark = normalizeOptional(remark, "remark", 500);
            String tenantId = scope.tenantId();
            String requestNo = idGenerator.nextId("PAYREQ");
            LocalDateTime nowTime = now();

            // Stage 1 (TX 1): Short lock transitioning PENDING_APPROVAL/PAYOUT_FAILED -> PAYING
            // PAYING and WAIT_USER_CONFIRM are rejected to guarantee single active payoutRequestNo per attempt.
            return pool.withTransaction(conn -> first(conn,
                            "SELECT * FROM mall_merchant_withdrawal WHERE tenant_id = ? AND withdrawal_no = ? FOR UPDATE",
                            tenantId, wdNo)
                    .compose(row -> {
                        if (row == null) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.WITHDRAWAL_NOT_FOUND, "withdrawalNo",
                                    "Withdrawal not found: " + wdNo));
                        }
                        String status = row.getString("status");
                        if ("PAID".equals(status)) {
                            return parent.loadDetailById(conn, tenantId, row.getLong("id"), true)
                                    .map(detail -> new Stage1Outcome(true, detail, null));
                        }
                        if (!"PENDING_APPROVAL".equals(status) && !"PAYOUT_FAILED".equals(status)) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.WITHDRAWAL_STATE_CONFLICT, "status",
                                    "Withdrawal cannot be paid out in status: " + status));
                        }
                        long wdId = row.getLong("id");
                        String cipher = row.getString("bank_account_cipher");
                        String payoutAccNo = row.getString("payout_account_no");
                        return payoutAccountService.findByAccountNo(conn, tenantId, payoutAccNo)
                                .compose(acc -> first(conn, """
                                        SELECT COALESCE(MAX(attempt_no), 0) AS max_attempt
                                        FROM mall_merchant_payout_attempt
                                        WHERE tenant_id = ? AND withdrawal_id = ?
                                        """, tenantId, wdId).compose(cntRow -> {
                                    int attemptNo = (cntRow == null || cntRow.getInteger("max_attempt") == null
                                            ? 0 : cntRow.getInteger("max_attempt")) + 1;
                                    String channelType = acc == null ? "BANK_CARD" : acc.channelType();
                                    String extraMeta = acc == null ? null : acc.extraMetaJson();
                                    String channel = payoutGatewayRegistry.resolveChannelCodeForType(channelType);
                                    return query(conn, """
                                                    UPDATE mall_merchant_withdrawal
                                                    SET status = 'PAYING', payout_channel = ?, payout_request_no = ?,
                                                        payout_outcome_status = 'PENDING', reviewed_by = ?, reviewed_at = ?,
                                                        failed_reason = NULL, version = version + 1
                                                    WHERE id = ?
                                                    """, channel, requestNo, scope.operatorId(), nowTime, wdId)
                                            .compose(ignored -> query(conn, """
                                                    INSERT INTO mall_merchant_payout_attempt (
                                                        tenant_id, withdrawal_id, withdrawal_no, payout_request_no,
                                                        attempt_no, payout_channel, outcome_status
                                                    ) VALUES (?, ?, ?, ?, ?, ?, 'PENDING')
                                                    """, tenantId, wdId, wdNo, requestNo, attemptNo, channel))
                                            .compose(ignored -> insertLog(conn, tenantId, wdId, wdNo,
                                                    status, "PAYING", "APPROVE_PAYOUT",
                                                    "PLATFORM_ADMIN", scope.operatorId(), normRemark))
                                            .compose(ignored -> first(conn,
                                                    "SELECT * FROM mall_merchant_withdrawal WHERE id = ?", wdId))
                                            .map(updated -> new Stage1Outcome(false, null, new PayoutContext(
                                                    mapWithdrawal(updated), cipher, channel, channelType,
                                                    attemptNo, extraMeta)));
                                }));
                    })).compose(stage1 -> {
                if (stage1.alreadyPaid()) {
                    return Future.succeededFuture(stage1.existingDetail());
                }
                PayoutContext ctx = stage1.payoutContext();
                MerchantWithdrawal wd = ctx.withdrawal();
                PayoutGateway gateway = payoutGatewayRegistry.get(ctx.channel());

                // Stage 2 (outside transaction, ZERO DB locks held): decrypt account, call gateway, ensureAccounts
                String plainAccount = bankAccountCipher.decrypt(ctx.bankAccountCipher());
                var payoutReq = new PayoutRequest(
                        wd.withdrawalNo(),
                        wd.payoutRequestNo(),
                        wd.merchantId(),
                        wd.amountCents(),
                        wd.currency(),
                        wd.bankName(),
                        wd.bankAccountHolder(),
                        plainAccount,
                        ctx.channelType(),
                        ctx.attemptNo(),
                        ctx.extraMetaJson());

                return gateway.payout(scope, payoutReq)
                        .recover(cause -> Future.succeededFuture(new PayoutResult(
                                PayoutStatus.UNKNOWN, null, null, "GATEWAY_EXCEPTION",
                                cause.getMessage() != null ? cause.getMessage() : "Payout gateway error", null)))
                        .compose(gwResult -> parent.ensureSettlementAndClearingAccounts(
                                        scope, wd.merchantId(), wd.currency())
                                .compose(ignored -> applyPayoutOutcomeTx(
                                        scope, wd.withdrawalNo(), wd.payoutRequestNo(), gwResult,
                                        "SYSTEM", scope.operatorId())));
            });
        });
    }

    Future<WithdrawalDetail> syncPayout(MallScope scope, String withdrawalNo) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            String wdNo = requireNonBlank(withdrawalNo, "withdrawalNo", 64);
            String tenantId = scope.tenantId();
            return first(pool, """
                    SELECT * FROM mall_merchant_withdrawal
                    WHERE tenant_id = ? AND withdrawal_no = ?
                    """, tenantId, wdNo).compose(row -> {
                if (row == null) {
                    return Future.failedFuture(new B2b2cException(
                            B2b2cErrorCode.WITHDRAWAL_NOT_FOUND, "withdrawalNo",
                            "Withdrawal not found: " + wdNo));
                }
                MerchantWithdrawal wd = mapWithdrawal(row);
                if ("PAID".equals(wd.status())) {
                    return parent.loadDetailById(pool, tenantId, wd.id(), true);
                }
                if (!"PAYING".equals(wd.status()) && !"WAIT_USER_CONFIRM".equals(wd.status())) {
                    return Future.failedFuture(new B2b2cException(
                            B2b2cErrorCode.WITHDRAWAL_STATE_CONFLICT, "status",
                            "Withdrawal cannot sync payout in status: " + wd.status()));
                }
                if (wd.payoutRequestNo() == null || wd.payoutChannel() == null) {
                    return Future.failedFuture(new B2b2cException(
                            B2b2cErrorCode.WITHDRAWAL_STATE_CONFLICT, "payoutRequestNo",
                            "Withdrawal has no active payoutRequestNo"));
                }
                PayoutGateway gateway = payoutGatewayRegistry.get(wd.payoutChannel());
                return gateway.queryPayout(scope, wd.payoutRequestNo(), wd.gatewayPayoutNo())
                        .recover(cause -> Future.succeededFuture(new PayoutResult(
                                PayoutStatus.UNKNOWN, wd.gatewayPayoutNo(), null, "QUERY_EXCEPTION",
                                cause.getMessage(), null)))
                        .compose(gwResult -> parent.ensureSettlementAndClearingAccounts(
                                        scope, wd.merchantId(), wd.currency())
                                .compose(ignored -> applyPayoutOutcomeTx(
                                        scope, wdNo, wd.payoutRequestNo(), gwResult,
                                        "PLATFORM_ADMIN", scope.operatorId())));
            });
        });
    }

    Future<WithdrawalDetail> handleWechatTransferCallback(MallScope scope, VerifiedTransferCallback verified) {
        return checked(() -> {
            require(scope != null && verified != null, "callback", "Verified transfer callback required");
            String tenantId = scope.tenantId();
            String requestNo = requireNonBlank(verified.outBillNo(), "outBillNo", 64);
            return first(pool, """
                    SELECT * FROM mall_merchant_withdrawal
                    WHERE tenant_id = ? AND payout_request_no = ?
                    """, tenantId, requestNo).compose(row -> {
                if (row == null) {
                    return Future.failedFuture(new B2b2cException(
                            B2b2cErrorCode.WITHDRAWAL_NOT_FOUND, "outBillNo",
                            "Withdrawal not found for payoutRequestNo: " + requestNo));
                }
                MerchantWithdrawal wd = mapWithdrawal(row);
                PayoutStatus mappedStatus = switch (verified.status()) {
                    case SUCCEEDED -> PayoutStatus.SUCCEEDED;
                    case PENDING -> PayoutStatus.PENDING;
                    case UNKNOWN -> PayoutStatus.UNKNOWN;
                    case FAILED -> PayoutStatus.FAILED;
                };
                var gwResult = new PayoutResult(
                        mappedStatus,
                        verified.transferBillNo(),
                        verified.subStatus(),
                        mappedStatus == PayoutStatus.FAILED ? "TRANSFER_WEBHOOK_FAIL" : null,
                        verified.failReason(),
                        verified.rawPayload());
                return parent.ensureSettlementAndClearingAccounts(scope, wd.merchantId(), wd.currency())
                        .compose(ignored -> applyPayoutOutcomeTx(
                                scope, wd.withdrawalNo(), requestNo, gwResult, "WEBHOOK", null));
            });
        });
    }

    Future<CompensateCounts> compensatePendingPayouts(MallScope scope) {
        MallScope effectiveScope = scope == null ? MallScope.system(MallScope.DEFAULT_TENANT) : scope;
        LocalDateTime genericCutoff = utc(Instant.now().minusSeconds(30));
        return query(pool, """
                SELECT withdrawal_no FROM mall_merchant_withdrawal
                WHERE tenant_id = ?
                  AND payout_request_no IS NOT NULL
                  AND (
                    status = 'WAIT_USER_CONFIRM'
                    OR (status = 'PAYING' AND (payout_outcome_status = 'UNKNOWN' OR updated_at <= ?))
                  )
                ORDER BY id ASC
                LIMIT 50
                """, effectiveScope.tenantId(), genericCutoff).compose(rs -> {
            List<String> candidates = new ArrayList<>();
            for (Row row : rs) {
                candidates.add(row.getString("withdrawal_no"));
            }
            Future<Integer> chain = Future.succeededFuture(0);
            for (String wdNo : candidates) {
                chain = chain.compose(count -> syncPayout(effectiveScope, wdNo)
                        .map(detail -> {
                            String st = detail.withdrawal().status();
                            return ("PAID".equals(st) || "PAYOUT_FAILED".equals(st)) ? count + 1 : count;
                        })
                        .recover(err -> Future.succeededFuture(count)));
            }
            return chain.map(converged -> new CompensateCounts(candidates.size(), converged));
        });
    }

    private Future<WithdrawalDetail> applyPayoutOutcomeTx(MallScope scope,
                                                           String wdNo,
                                                           String requestNo,
                                                           PayoutResult gwResult,
                                                           String actorType,
                                                           Long actorId) {
        String tenantId = scope.tenantId();
        LocalDateTime nowTime = now();

        return pool.withTransaction(conn -> first(conn,
                        "SELECT * FROM mall_merchant_withdrawal WHERE tenant_id = ? AND withdrawal_no = ? FOR UPDATE",
                        tenantId, wdNo)
                .compose(row -> {
                    if (row == null) {
                        return Future.failedFuture(new B2b2cException(
                                B2b2cErrorCode.WITHDRAWAL_NOT_FOUND, "withdrawalNo",
                                "Withdrawal not found: " + wdNo));
                    }
                    long wdId = row.getLong("id");
                    String status = row.getString("status");
                    if ("PAID".equals(status)) {
                        return parent.loadDetailById(conn, tenantId, wdId, true);
                    }
                    if (!"PAYING".equals(status) && !"WAIT_USER_CONFIRM".equals(status)) {
                        return Future.failedFuture(new B2b2cException(
                                B2b2cErrorCode.WITHDRAWAL_STATE_CONFLICT, "status",
                                "Unexpected withdrawal status in payout stage 3: " + status));
                    }

                    String attemptUpdateSql = """
                            UPDATE mall_merchant_payout_attempt
                            SET outcome_status = ?, sub_status = ?,
                                gateway_payout_no = COALESCE(?, gateway_payout_no),
                                failure_code = ?, failure_reason = ?, raw_response = ?,
                                updated_at = ?
                            WHERE tenant_id = ? AND payout_request_no = ?
                            """;
                    String safeReason = truncate(gwResult.failureReason(), 500);
                    Future<Void> recordAttempt = query(conn, attemptUpdateSql,
                            gwResult.status().name(),
                            truncate(gwResult.subStatus(), 32),
                            truncate(gwResult.gatewayPayoutNo(), 128),
                            truncate(gwResult.failureCode(), 64),
                            safeReason,
                            gwResult.rawResponse(),
                            nowTime,
                            tenantId,
                            requestNo).mapEmpty();

                    return recordAttempt.compose(ignored -> {
                        if (gwResult.status() == PayoutStatus.UNKNOWN) {
                            // Keep PAYING and hold locked; never fall back to PAYOUT_FAILED on indeterminate timeout/5xx.
                            String reason = safeReason != null ? safeReason : "Indeterminate payout outcome";
                            return query(conn, """
                                            UPDATE mall_merchant_withdrawal
                                            SET status = 'PAYING', payout_outcome_status = 'UNKNOWN',
                                                gateway_payout_no = COALESCE(?, gateway_payout_no),
                                                last_queried_at = ?, failed_reason = ?, version = version + 1
                                            WHERE id = ?
                                            """, truncate(gwResult.gatewayPayoutNo(), 128), nowTime, reason, wdId)
                                    .compose(v -> insertLog(conn, tenantId, wdId, wdNo,
                                            status, "PAYING", "PAYOUT_UNKNOWN",
                                            actorType, actorId, reason))
                                    .compose(v -> parent.loadDetailById(conn, tenantId, wdId, false));
                        }

                        if (gwResult.status() == PayoutStatus.PENDING) {
                            String nextStatus = "WAIT_USER_CONFIRM".equalsIgnoreCase(gwResult.subStatus())
                                    ? "WAIT_USER_CONFIRM" : "PAYING";
                            return query(conn, """
                                            UPDATE mall_merchant_withdrawal
                                            SET status = ?, payout_outcome_status = 'PENDING',
                                                gateway_payout_no = COALESCE(?, gateway_payout_no),
                                                last_queried_at = ?, failed_reason = NULL, version = version + 1
                                            WHERE id = ?
                                            """, nextStatus, truncate(gwResult.gatewayPayoutNo(), 128), nowTime, wdId)
                                    .compose(v -> insertLog(conn, tenantId, wdId, wdNo,
                                            status, nextStatus,
                                            "WAIT_USER_CONFIRM".equals(nextStatus) ? "WAIT_USER_CONFIRM" : "PAYOUT_PENDING",
                                            actorType, actorId,
                                            gwResult.gatewayPayoutNo() != null
                                                    ? gwResult.gatewayPayoutNo() : gwResult.subStatus()))
                                    .compose(v -> parent.loadDetailById(conn, tenantId, wdId, false));
                        }

                        if (gwResult.status() == PayoutStatus.FAILED) {
                            // Stage 3B: mark PAYOUT_FAILED and INTENTIONALLY KEEP ledger hold locked!
                            long merchantId = row.getLong("merchant_id");
                            long amountCents = row.getLong("amount_cents");
                            String reason = safeReason != null ? safeReason : "Payout failed";
                            return query(conn, """
                                            UPDATE mall_merchant_withdrawal
                                            SET status = 'PAYOUT_FAILED', payout_outcome_status = 'FAILED',
                                                last_queried_at = ?, failed_reason = ?, version = version + 1
                                            WHERE id = ?
                                            """, nowTime, reason, wdId)
                                    .compose(v -> insertLog(conn, tenantId, wdId, wdNo,
                                            status, "PAYOUT_FAILED", "PAYOUT_FAILED",
                                            actorType, actorId, reason))
                                    .compose(v -> {
                                        String payload = new JsonObject()
                                                .put("tenantId", tenantId)
                                                .put("withdrawalNo", wdNo)
                                                .put("merchantId", merchantId)
                                                .put("amountCents", amountCents)
                                                .put("status", "PAYOUT_FAILED")
                                                .put("reason", reason)
                                                .encode();
                                        return outboxPort.publish(conn, MerchantWithdrawalService.TOPIC_WITHDRAWAL_FAILED,
                                                "WITHDRAWAL_PAYOUT_FAILED:" + wdNo + ":" + row.getLong("version"),
                                                payload, Instant.now());
                                    })
                                    .compose(v -> parent.loadDetailById(conn, tenantId, wdId, false));
                        }

                        // Stage 3A: SUCCEEDED -> settle ledger hold directly to PLATFORM_PAYOUT_CLEARING(1), mark PAID
                        long merchantId = row.getLong("merchant_id");
                        long amountCents = row.getLong("amount_cents");
                        String currency = row.getString("currency");
                        String holdId = row.getString("ledger_hold_id");
                        String settleNo = row.getString("settlement_no");
                        String gwPayoutNo = gwResult.gatewayPayoutNo() != null
                                ? gwResult.gatewayPayoutNo() : row.getString("gateway_payout_no");

                        return ledgerPort.settleHoldDirectWithConnection(
                                        conn, scope, holdId,
                                        new AccountSpec("PLATFORM_PAYOUT_CLEARING", 1L, currency),
                                        amountCents,
                                        "MALL:WITHDRAWAL_PAID:" + wdNo,
                                        "Merchant withdrawal payout " + wdNo)
                                .compose(txId -> query(conn, """
                                                UPDATE mall_merchant_withdrawal
                                                SET status = 'PAID', payout_outcome_status = 'SUCCEEDED',
                                                    gateway_payout_no = ?, payout_ledger_tx_id = ?,
                                                    paid_at = ?, last_queried_at = ?, failed_reason = NULL,
                                                    version = version + 1
                                                WHERE id = ?
                                                """, gwPayoutNo, txId, nowTime, nowTime, wdId)
                                        .compose(v -> settleNo == null
                                                ? Future.succeededFuture()
                                                : first(conn,
                                                        "SELECT id FROM mall_merchant_settlement WHERE tenant_id = ? AND settlement_no = ? FOR UPDATE",
                                                        tenantId, settleNo)
                                                        .compose(sRow -> sRow == null
                                                                ? Future.succeededFuture()
                                                                : query(conn, """
                                                                        UPDATE mall_merchant_settlement
                                                                        SET status = 'PAID', paid_at = ?, version = version + 1
                                                                        WHERE id = ?
                                                                        """, nowTime, sRow.getLong("id"))))
                                        .compose(v -> insertLog(conn, tenantId, wdId, wdNo,
                                                status, "PAID", "PAYOUT_SUCCEEDED",
                                                actorType, actorId, gwPayoutNo))
                                        .compose(v -> {
                                            String payload = new JsonObject()
                                                    .put("tenantId", tenantId)
                                                    .put("withdrawalNo", wdNo)
                                                    .put("merchantId", merchantId)
                                                    .put("amountCents", amountCents)
                                                    .put("gatewayPayoutNo", gwPayoutNo)
                                                    .put("payoutLedgerTxId", txId)
                                                    .encode();
                                            return outboxPort.publish(conn, MerchantWithdrawalService.TOPIC_WITHDRAWAL_PAID,
                                                    "WITHDRAWAL_PAID:" + wdNo, payload, Instant.now());
                                        })
                                        .compose(v -> parent.loadDetailById(conn, tenantId, wdId, false)));
                    });
                }));
    }

    private record PayoutContext(MerchantWithdrawal withdrawal, String bankAccountCipher,
                                 String channel, String channelType, int attemptNo, String extraMetaJson) {}

    private record Stage1Outcome(boolean alreadyPaid, WithdrawalDetail existingDetail, PayoutContext payoutContext) {}
}
