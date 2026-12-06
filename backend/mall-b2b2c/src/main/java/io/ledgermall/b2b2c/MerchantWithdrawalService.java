package io.ledgermall.b2b2c;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.b2b2c.MerchantPayoutAccount.DecryptedAccount;
import io.ledgermall.b2b2c.MerchantWithdrawal.WithdrawalDetail;
import io.ledgermall.b2b2c.MerchantWithdrawal.WithdrawalLog;
import io.ledgermall.b2b2c.PayoutGateway.PayoutRequest;
import io.ledgermall.b2b2c.PayoutGateway.PayoutResult;
import io.ledgermall.b2b2c.PayoutGateway.PayoutStatus;
import io.ledgermall.channels.ChannelTransferOutcome;
import io.ledgermall.channels.ChannelTransferOutcome.VerifiedTransferCallback;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.GovernancePolicy.MerchantOperationType;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallLedgerPort.LedgerHoldRequest;
import io.ledgermall.core.spi.MallOutboxPort;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.ledgermall.b2b2c.B2b2cSql.*;

/**
 * Service managing merchant withdrawals: balance hold on application, two-stage non-blocking payout,
 * hold preservation on PAYOUT_FAILED, retry, and manual reject/fail hold release.
 */
public final class MerchantWithdrawalService {
    public static final String TOPIC_WITHDRAWAL_APPLIED = "mall.merchant.withdrawal_applied";
    public static final String TOPIC_WITHDRAWAL_PAID = "mall.merchant.withdrawal_paid";
    private static final String DEFAULT_CURRENCY = "CNY";
    private static final long HOLD_TTL_DAYS = 30L;

    private final Pool pool;
    private final GovernancePolicy governancePolicy;
    private final MallLedgerPort ledgerPort;
    private final MallOutboxPort outboxPort;
    private final BankAccountCipher bankAccountCipher;
    private final PayoutGatewayRegistry payoutGatewayRegistry;
    private final MerchantPayoutAccountService payoutAccountService;
    private final BizIdGenerator idGenerator;

    public MerchantWithdrawalService(Pool pool,
                                     GovernancePolicy governancePolicy,
                                     MallLedgerPort ledgerPort,
                                     MallOutboxPort outboxPort,
                                     BankAccountCipher bankAccountCipher,
                                     PayoutGateway payoutGateway,
                                     BizIdGenerator idGenerator) {
        this(pool, governancePolicy, ledgerPort, outboxPort, bankAccountCipher,
                new PayoutGatewayRegistry(
                        Objects.requireNonNull(payoutGateway, "payoutGateway").channelCode(),
                        payoutGateway),
                new MerchantPayoutAccountService(pool, bankAccountCipher, idGenerator),
                idGenerator);
    }

    public MerchantWithdrawalService(Pool pool,
                                     GovernancePolicy governancePolicy,
                                     MallLedgerPort ledgerPort,
                                     MallOutboxPort outboxPort,
                                     BankAccountCipher bankAccountCipher,
                                     PayoutGatewayRegistry payoutGatewayRegistry,
                                     MerchantPayoutAccountService payoutAccountService,
                                     BizIdGenerator idGenerator) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.governancePolicy = Objects.requireNonNull(governancePolicy, "governancePolicy");
        this.ledgerPort = Objects.requireNonNull(ledgerPort, "ledgerPort");
        this.outboxPort = Objects.requireNonNull(outboxPort, "outboxPort");
        this.bankAccountCipher = Objects.requireNonNull(bankAccountCipher, "bankAccountCipher");
        this.payoutGatewayRegistry = Objects.requireNonNull(payoutGatewayRegistry, "payoutGatewayRegistry");
        this.payoutAccountService = Objects.requireNonNull(payoutAccountService, "payoutAccountService");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
    }

    public Future<WithdrawalDetail> applyWithdrawal(MallScope scope, MerchantPrincipal actor,
                                                    String idempotencyKey, String settlementNo,
                                                    Long requestedAmountCents) {
        return applyWithdrawal(scope, actor, idempotencyKey, settlementNo, requestedAmountCents, null);
    }

    public Future<WithdrawalDetail> applyWithdrawal(MallScope scope, MerchantPrincipal actor,
                                                    String idempotencyKey, String settlementNo,
                                                    Long requestedAmountCents, String payoutAccountNo) {
        return checked(() -> {
            require(scope != null && actor != null, "principal", "Merchant authentication is required");
            requireFinanceRole(actor);
            String tenantId = scope.tenantId();
            long merchantId = actor.merchantId();
            String idemKey = requireNonBlank(idempotencyKey, "idempotencyKey", 128);
            String settleNo = normalizeOptional(settlementNo, "settlementNo", 64);
            String accountNo = normalizeOptional(payoutAccountNo, "payoutAccountNo", 64);
            if (settleNo == null) {
                require(requestedAmountCents != null && requestedAmountCents > 0,
                        "amountCents", "amountCents must be positive");
            }

            // Phase A (outside transaction): governance check, idempotency pre-check, profile/account load, ensureAccounts
            return governancePolicy.evaluateMerchantOperation(
                            scope, merchantId, MerchantOperationType.WITHDRAW_SETTLEMENT)
                    .compose(decision -> {
                        if (!decision.allowed()) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.MERCHANT_FROZEN, "merchantId", decision.reason()));
                        }
                        return findDetailByIdemKey(pool, tenantId, merchantId, idemKey);
                    })
                    .compose(existing -> {
                        if (existing != null) {
                            return Future.succeededFuture(new WithdrawalDetail(
                                    existing.withdrawal(), existing.logs(), true));
                        }
                        return first(pool,
                                "SELECT * FROM mall_merchant_profile WHERE tenant_id = ? AND merchant_id = ?",
                                tenantId, merchantId).compose(profile -> {
                            if (profile == null) {
                                return Future.failedFuture(new B2b2cException(
                                        B2b2cErrorCode.MERCHANT_NOT_FOUND, "merchantId",
                                        "Merchant profile not found: " + merchantId));
                            }
                            long minWithdraw = profile.getLong("min_withdraw_cents");
                            if (settleNo == null && requestedAmountCents < minWithdraw) {
                                return Future.failedFuture(new B2b2cException(
                                        B2b2cErrorCode.WITHDRAWAL_BELOW_MINIMUM, "amountCents",
                                        "Withdrawal amount (" + requestedAmountCents
                                                + ") is below minimum (" + minWithdraw + ")"));
                            }
                            return payoutAccountService.resolveForWithdrawal(pool, tenantId, merchantId, accountNo)
                                    .compose(resolvedAcc -> {
                                        String resolvedAccountNo = resolvedAcc == null
                                                ? null : resolvedAcc.account().accountNo();
                                        String bankName = resolvedAcc == null
                                                ? profile.getString("settlement_bank_name")
                                                : resolvedAcc.account().accountName();
                                        String bankHolder = resolvedAcc == null
                                                ? profile.getString("settlement_bank_account_holder")
                                                : resolvedAcc.account().accountHolder();
                                        String bankMasked = resolvedAcc == null
                                                ? profile.getString("settlement_bank_account_masked")
                                                : resolvedAcc.account().accountIdentifierMasked();
                                        String bankCipher = resolvedAcc == null
                                                ? profile.getString("settlement_bank_account_cipher")
                                                : bankAccountCipher.encrypt(resolvedAcc.plainIdentifier());
                                        return ensureSettlementAndClearingAccounts(scope, merchantId, DEFAULT_CURRENCY)
                                                .compose(resolvedAccounts -> executeApplyTx(
                                                        scope, actor, idemKey, settleNo, resolvedAccountNo,
                                                        requestedAmountCents, bankName, bankHolder,
                                                        bankMasked, bankCipher, resolvedAccounts));
                                    });
                        });
                    });
        });
    }

    private Future<WithdrawalDetail> executeApplyTx(MallScope scope, MerchantPrincipal actor,
                                                    String idemKey, String settleNo, String payoutAccountNo,
                                                    Long requestedAmountCents,
                                                    String bankName, String bankHolder,
                                                    String bankMasked, String bankCipher,
                                                    Map<String, String> resolvedAccounts) {
        String tenantId = scope.tenantId();
        long merchantId = actor.merchantId();
        String withdrawalNo = idGenerator.nextId("MWD");

        return pool.withTransaction(conn ->
                // Lock order 0: mall_merchant FOR UPDATE (global lock order)
                first(conn, "SELECT id FROM mall_merchant WHERE id = ? FOR UPDATE", merchantId)
                        .compose(ignoredLock -> ledgerPort.getAccountBalanceWithConnection(
                                conn, scope, new AccountSpec("MERCHANT_CLAWBACK_RECEIVABLE", merchantId, DEFAULT_CURRENCY)))
                        .compose(debtBal -> {
                            long outstandingDebt = Math.max(0L, debtBal.totalBalanceCents());
                            if (outstandingDebt > 0L) {
                                return Future.failedFuture(new B2b2cException(
                                        B2b2cErrorCode.MERCHANT_DEBT_OUTSTANDING, "merchantId",
                                        "Merchant " + merchantId + " has outstanding clawback debt of "
                                                + outstandingDebt + " cents; withdrawals are blocked until debt is cleared"));
                            }
                            Future<Long> amountFuture;
                            if (settleNo == null) {
                                amountFuture = Future.succeededFuture(requestedAmountCents);
                            } else {
                                amountFuture = first(conn,
                                        "SELECT * FROM mall_merchant_settlement WHERE tenant_id = ? AND settlement_no = ? FOR UPDATE",
                                        tenantId, settleNo).compose(sRow -> {
                                    if (sRow == null || sRow.getLong("merchant_id") != merchantId) {
                                        return Future.failedFuture(new B2b2cException(
                                                B2b2cErrorCode.SETTLEMENT_NOT_FOUND, "settlementNo",
                                                "Settlement not found: " + settleNo));
                                    }
                                    if (!"CONFIRMED".equals(sRow.getString("status"))) {
                                        return Future.failedFuture(new B2b2cException(
                                                B2b2cErrorCode.SETTLEMENT_STATE_CONFLICT, "status",
                                                "Settlement must be CONFIRMED before withdrawal: " + sRow.getString("status")));
                                    }
                                    long net = sRow.getLong("net_settlement_cents");
                                    if (net <= 0L) {
                                        return Future.failedFuture(new B2b2cException(
                                                B2b2cErrorCode.WITHDRAWAL_BELOW_MINIMUM, "settlementNo",
                                                "Settlement net amount must be positive"));
                                    }
                                    return query(conn, """
                                                    UPDATE mall_merchant_settlement
                                                    SET status = 'PAYOUT_PENDING', withdrawal_no = ?, version = version + 1
                                                    WHERE id = ?
                                                    """, withdrawalNo, sRow.getLong("id"))
                                            .map(net);
                                });
                            }

                            return amountFuture.compose(amountCents -> query(conn, """
                                            INSERT INTO mall_merchant_withdrawal (
                                                tenant_id, withdrawal_no, idempotency_key, merchant_id, settlement_no,
                                                payout_account_no, amount_cents, currency, bank_name, bank_account_holder,
                                                bank_account_masked, bank_account_cipher, status, applied_by
                                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING_APPROVAL', ?)
                                            """,
                                            tenantId, withdrawalNo, idemKey, merchantId, settleNo,
                                            payoutAccountNo, amountCents, DEFAULT_CURRENCY, bankName, bankHolder,
                                            bankMasked, bankCipher, actor.operatorId())
                                    .recover(cause -> {
                                        if (duplicateConstraint(cause, "uk_mall_m_wd_idem")) {
                                            return Future.failedFuture(new DuplicateWithdrawalIdemSignal());
                                        }
                                        return Future.failedFuture(cause);
                                    })
                                    .compose(res -> {
                                        long wdId = insertedId(res);
                                        Instant expiresAt = Instant.now().plus(HOLD_TTL_DAYS, ChronoUnit.DAYS);
                                        var holdReq = new LedgerHoldRequest(
                                                "MALL:WD_HOLD:" + withdrawalNo,
                                                new AccountSpec("MERCHANT_SETTLEMENT_PAYABLE", merchantId, DEFAULT_CURRENCY),
                                                amountCents,
                                                expiresAt,
                                                "MERCHANT_WITHDRAWAL",
                                                withdrawalNo,
                                                "Merchant withdrawal hold " + withdrawalNo);
                                        return ledgerPort.holdWithConnection(conn, scope, holdReq, resolvedAccounts)
                                                .recover(MerchantWithdrawalService::mapLedgerHoldFailure)
                                                .compose(holdId -> query(conn,
                                                                "UPDATE mall_merchant_withdrawal SET ledger_hold_id = ? WHERE id = ?",
                                                                holdId, wdId))
                                                .compose(ignored -> insertLog(conn, tenantId, wdId, withdrawalNo,
                                                        null, "PENDING_APPROVAL", "APPLY",
                                                        "MERCHANT_OPERATOR", actor.operatorId(),
                                                        settleNo == null ? "Free withdrawal" : "Settlement " + settleNo))
                                                .compose(ignored -> {
                                                    String payload = new JsonObject()
                                                            .put("tenantId", tenantId)
                                                            .put("withdrawalNo", withdrawalNo)
                                                            .put("merchantId", merchantId)
                                                            .put("amountCents", amountCents)
                                                            .encode();
                                                    return outboxPort.publish(conn, TOPIC_WITHDRAWAL_APPLIED,
                                                            "WITHDRAWAL_APPLIED:" + withdrawalNo, payload, Instant.now());
                                                })
                                                .compose(ignored -> loadDetailById(conn, tenantId, wdId, false));
                                    }));
                        }))
                .recover(cause -> {
            if (cause instanceof DuplicateWithdrawalIdemSignal) {
                return findDetailByIdemKey(pool, tenantId, merchantId, idemKey).compose(replayed -> {
                    if (replayed == null) {
                        return Future.failedFuture(new B2b2cException(
                                B2b2cErrorCode.CONFLICT, "idempotencyKey", "Concurrent withdrawal conflict"));
                    }
                    return Future.succeededFuture(new WithdrawalDetail(
                            replayed.withdrawal(), replayed.logs(), true));
                });
            }
            return Future.failedFuture(cause);
        });
    }

    public Future<WithdrawalDetail> cancelWithdrawal(MallScope scope, MerchantPrincipal actor,
                                                     String withdrawalNo, String remark) {
        return checked(() -> {
            require(scope != null && actor != null, "principal", "Merchant authentication is required");
            requireFinanceRole(actor);
            String wdNo = requireNonBlank(withdrawalNo, "withdrawalNo", 64);
            String normRemark = normalizeOptional(remark, "remark", 500);
            String tenantId = scope.tenantId();
            long merchantId = actor.merchantId();

            return pool.withTransaction(conn -> first(conn,
                            "SELECT * FROM mall_merchant_withdrawal WHERE tenant_id = ? AND withdrawal_no = ? FOR UPDATE",
                            tenantId, wdNo)
                    .compose(row -> {
                        if (row == null || row.getLong("merchant_id") != merchantId) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.WITHDRAWAL_NOT_FOUND, "withdrawalNo",
                                    "Withdrawal not found: " + wdNo));
                        }
                        String status = row.getString("status");
                        if (!"PENDING_APPROVAL".equals(status)) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.WITHDRAWAL_STATE_CONFLICT, "status",
                                    "Withdrawal cannot be cancelled in status: " + status));
                        }
                        long wdId = row.getLong("id");
                        String holdId = row.getString("ledger_hold_id");
                        String settleNo = row.getString("settlement_no");
                        return query(conn, """
                                        UPDATE mall_merchant_withdrawal
                                        SET status = 'CANCELLED', version = version + 1
                                        WHERE id = ?
                                        """, wdId)
                                .compose(ignored -> releaseBoundSettlement(conn, tenantId, settleNo))
                                .compose(ignored -> ledgerPort.releaseHoldWithConnection(
                                        conn, scope, holdId,
                                        "MALL:WD_RELEASE:" + wdNo + ":CANCEL",
                                        normRemark != null ? normRemark : "Cancelled by merchant"))
                                .compose(ignored -> insertLog(conn, tenantId, wdId, wdNo,
                                        status, "CANCELLED", "CANCEL",
                                        "MERCHANT_OPERATOR", actor.operatorId(), normRemark))
                                .compose(ignored -> loadDetailById(conn, tenantId, wdId, false));
                    }));
        });
    }

    public Future<WithdrawalDetail> approveAndPayout(MallScope scope, String withdrawalNo, String remark) {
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
                            return loadDetailById(conn, tenantId, row.getLong("id"), true)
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
                        .compose(gwResult -> ensureSettlementAndClearingAccounts(scope, wd.merchantId(), wd.currency())
                                .compose(ignored -> applyPayoutOutcomeTx(
                                        scope, wd.withdrawalNo(), wd.payoutRequestNo(), gwResult,
                                        "SYSTEM", scope.operatorId())));
            });
        });
    }

    /**
     * Queries the payout channel with the ORIGINAL {@code payoutRequestNo} for a withdrawal stuck in
     * {@code PAYING} (e.g. {@code UNKNOWN} timeout) or {@code WAIT_USER_CONFIRM} and converges Stage 3.
     */
    public Future<WithdrawalDetail> syncPayout(MallScope scope, String withdrawalNo) {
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
                    return loadDetailById(pool, tenantId, wd.id(), true);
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
                        .compose(gwResult -> ensureSettlementAndClearingAccounts(scope, wd.merchantId(), wd.currency())
                                .compose(ignored -> applyPayoutOutcomeTx(
                                        scope, wdNo, wd.payoutRequestNo(), gwResult,
                                        "PLATFORM_ADMIN", scope.operatorId())));
            });
        });
    }

    /**
     * Handles an authenticated WeChat Pay V3 transfer webhook notification and converges the withdrawal.
     */
    public Future<WithdrawalDetail> handleWechatTransferCallback(MallScope scope,
                                                                 VerifiedTransferCallback verified) {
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
                return ensureSettlementAndClearingAccounts(scope, wd.merchantId(), wd.currency())
                        .compose(ignored -> applyPayoutOutcomeTx(
                                scope, wd.withdrawalNo(), requestNo, gwResult, "WEBHOOK", null));
            });
        });
    }

    /**
     * Compensates pending/UNKNOWN withdrawals without holding DB locks across gateway RPCs.
     */
    public Future<io.ledgermall.core.spi.PayoutCompensatorHook.CompensateCounts> compensatePendingPayouts(
            MallScope scope) {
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
            return chain.map(converged -> new io.ledgermall.core.spi.PayoutCompensatorHook.CompensateCounts(
                    candidates.size(), converged));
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
                        return loadDetailById(conn, tenantId, wdId, true);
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
                                    .compose(v -> loadDetailById(conn, tenantId, wdId, false));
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
                                    .compose(v -> loadDetailById(conn, tenantId, wdId, false));
                        }

                        if (gwResult.status() == PayoutStatus.FAILED) {
                            // Stage 3B: mark PAYOUT_FAILED and INTENTIONALLY KEEP ledger hold locked!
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
                                    .compose(v -> loadDetailById(conn, tenantId, wdId, false));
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
                                            return outboxPort.publish(conn, TOPIC_WITHDRAWAL_PAID,
                                                    "WITHDRAWAL_PAID:" + wdNo, payload, Instant.now());
                                        })
                                        .compose(v -> loadDetailById(conn, tenantId, wdId, false)));
                    });
                }));
    }

    public Future<WithdrawalDetail> rejectOrFailWithdrawal(MallScope scope, String withdrawalNo, String remark) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            String wdNo = requireNonBlank(withdrawalNo, "withdrawalNo", 64);
            String normRemark = normalizeOptional(remark, "remark", 500);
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
                        String status = row.getString("status");
                        String targetStatus;
                        String action;
                        if ("PENDING_APPROVAL".equals(status)) {
                            targetStatus = "REJECTED";
                            action = "REJECT";
                        } else if ("PAYOUT_FAILED".equals(status)) {
                            targetStatus = "FAILED";
                            action = "CONFIRM_FAILED";
                        } else {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.WITHDRAWAL_STATE_CONFLICT, "status",
                                    "Withdrawal cannot be rejected/closed in status: " + status));
                        }
                        long wdId = row.getLong("id");
                        String holdId = row.getString("ledger_hold_id");
                        String settleNo = row.getString("settlement_no");
                        String reason = normRemark != null ? normRemark : "Closed by admin (" + targetStatus + ")";

                        return query(conn, """
                                        UPDATE mall_merchant_withdrawal
                                        SET status = ?, reviewed_by = COALESCE(reviewed_by, ?),
                                            reviewed_at = COALESCE(reviewed_at, ?),
                                            failed_reason = ?, version = version + 1
                                        WHERE id = ?
                                        """, targetStatus, scope.operatorId(), nowTime, reason, wdId)
                                .compose(ignored -> releaseBoundSettlement(conn, tenantId, settleNo))
                                .compose(ignored -> ledgerPort.releaseHoldWithConnection(
                                        conn, scope, holdId,
                                        "MALL:WD_RELEASE:" + wdNo + ":" + targetStatus,
                                        reason))
                                .compose(ignored -> insertLog(conn, tenantId, wdId, wdNo,
                                        status, targetStatus, action,
                                        "PLATFORM_ADMIN", scope.operatorId(), reason))
                                .compose(ignored -> loadDetailById(conn, tenantId, wdId, false));
                    }));
        });
    }

    public Future<PageResult<WithdrawalDetail>> listAdminWithdrawals(MallScope scope, Long merchantId,
                                                                     String status, int page, int pageSize) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            return listWithdrawals(scope.tenantId(), merchantId, status, page, pageSize);
        });
    }

    public Future<PageResult<WithdrawalDetail>> listMerchantWithdrawals(MallScope scope, MerchantPrincipal actor,
                                                                        String status, int page, int pageSize) {
        return checked(() -> {
            require(scope != null && actor != null, "principal", "Merchant authentication is required");
            requireFinanceRole(actor);
            return listWithdrawals(scope.tenantId(), actor.merchantId(), status, page, pageSize);
        });
    }

    private Future<PageResult<WithdrawalDetail>> listWithdrawals(String tenantId, Long merchantId,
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
        return first(pool, "SELECT COUNT(*) AS cnt FROM mall_merchant_withdrawal " + where, args.toArray())
                .compose(countRow -> {
                    long total = countRow == null ? 0L : countRow.getLong("cnt");
                    if (total == 0L) {
                        return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                    }
                    var listArgs = new ArrayList<>(args);
                    listArgs.add(pageSize);
                    listArgs.add((page - 1) * pageSize);
                    return query(pool, "SELECT * FROM mall_merchant_withdrawal " + where
                                    + " ORDER BY id DESC LIMIT ? OFFSET ?", listArgs.toArray())
                            .compose(rs -> {
                                List<MerchantWithdrawal> list = rows(rs, MerchantWithdrawalService::mapWithdrawal);
                                return attachLogs(pool, tenantId, list)
                                        .map(details -> new PageResult<>(details, total, page, pageSize));
                            });
                });
    }

    private Future<Map<String, String>> ensureSettlementAndClearingAccounts(MallScope scope, long merchantId,
                                                                            String currency) {
        return ledgerPort.ensureAccounts(scope, List.of(
                new AccountSpec("MERCHANT_SETTLEMENT_PAYABLE", merchantId, currency),
                new AccountSpec("MERCHANT_CLAWBACK_RECEIVABLE", merchantId, currency),
                new AccountSpec("PLATFORM_PAYOUT_CLEARING", 1L, currency)));
    }

    private static Future<Void> releaseBoundSettlement(SqlClient conn, String tenantId, String settleNo) {
        if (settleNo == null) {
            return Future.succeededFuture();
        }
        return first(conn,
                "SELECT id FROM mall_merchant_settlement WHERE tenant_id = ? AND settlement_no = ? FOR UPDATE",
                tenantId, settleNo)
                .compose(sRow -> sRow == null
                        ? Future.succeededFuture()
                        : query(conn, """
                                UPDATE mall_merchant_settlement
                                SET status = 'CONFIRMED', withdrawal_no = NULL, version = version + 1
                                WHERE id = ?
                                """, sRow.getLong("id")).mapEmpty());
    }

    private static Future<Void> insertLog(SqlClient conn, String tenantId, long withdrawalId, String withdrawalNo,
                                          String fromStatus, String toStatus, String action,
                                          String actorType, Long actorId, String remark) {
        return query(conn, """
                        INSERT INTO mall_merchant_withdrawal_log (
                            tenant_id, withdrawal_id, withdrawal_no, from_status, to_status,
                            action, actor_type, actor_id, remark
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, tenantId, withdrawalId, withdrawalNo, fromStatus, toStatus,
                        action, actorType, actorId, truncate(remark, 500))
                .mapEmpty();
    }

    private Future<WithdrawalDetail> findDetailByIdemKey(SqlClient client, String tenantId,
                                                         long merchantId, String idemKey) {
        return first(client, """
                        SELECT * FROM mall_merchant_withdrawal
                        WHERE tenant_id = ? AND merchant_id = ? AND idempotency_key = ?
                        """, tenantId, merchantId, idemKey)
                .compose(row -> row == null
                        ? Future.succeededFuture(null)
                        : loadDetailById(client, tenantId, row.getLong("id"), true));
    }

    private Future<WithdrawalDetail> loadDetailById(SqlClient client, String tenantId, long wdId, boolean replay) {
        return first(client, "SELECT * FROM mall_merchant_withdrawal WHERE tenant_id = ? AND id = ?",
                tenantId, wdId).compose(row -> {
            if (row == null) {
                return Future.failedFuture(new B2b2cException(
                        B2b2cErrorCode.WITHDRAWAL_NOT_FOUND, "Withdrawal not found"));
            }
            MerchantWithdrawal wd = mapWithdrawal(row);
            return query(client, """
                            SELECT * FROM mall_merchant_withdrawal_log
                            WHERE tenant_id = ? AND withdrawal_id = ?
                            ORDER BY id ASC
                            """, tenantId, wdId)
                    .map(rs -> new WithdrawalDetail(wd, rows(rs, MerchantWithdrawalService::mapLog), replay));
        });
    }

    private Future<List<WithdrawalDetail>> attachLogs(SqlClient client, String tenantId,
                                                      List<MerchantWithdrawal> list) {
        if (list.isEmpty()) {
            return Future.succeededFuture(List.of());
        }
        var placeholders = new StringBuilder();
        var args = new ArrayList<Object>(list.size() + 1);
        args.add(tenantId);
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                placeholders.append(',');
            }
            placeholders.append('?');
            args.add(list.get(i).id());
        }
        return query(client, "SELECT * FROM mall_merchant_withdrawal_log WHERE tenant_id = ? AND withdrawal_id IN ("
                        + placeholders + ") ORDER BY id ASC", args.toArray())
                .map(rs -> {
                    Map<Long, List<WithdrawalLog>> byId = new LinkedHashMap<>();
                    for (Row row : rs) {
                        WithdrawalLog log = mapLog(row);
                        byId.computeIfAbsent(log.withdrawalId(), k -> new ArrayList<>()).add(log);
                    }
                    var out = new ArrayList<WithdrawalDetail>(list.size());
                    for (MerchantWithdrawal wd : list) {
                        out.add(new WithdrawalDetail(wd, List.copyOf(byId.getOrDefault(wd.id(), List.of())), false));
                    }
                    return out;
                });
    }

    private static void requireFinanceRole(MerchantPrincipal actor) {
        if (actor.roleCode() != MerchantRole.OWNER && actor.roleCode() != MerchantRole.FINANCE) {
            throw new B2b2cException(B2b2cErrorCode.MERCHANT_ROLE_FORBIDDEN, "roleCode",
                    "Only OWNER or FINANCE can manage withdrawals");
        }
    }

    private static <T> Future<T> mapLedgerHoldFailure(Throwable failure) {
        if (failure instanceof MallException mall && mall.code() == MallErrorCode.INSUFFICIENT_BALANCE) {
            return Future.failedFuture(new B2b2cException(
                    B2b2cErrorCode.INSUFFICIENT_BALANCE, "amountCents", mall.getMessage()));
        }
        return Future.failedFuture(failure);
    }

    private static MerchantWithdrawal mapWithdrawal(Row row) {
        return new MerchantWithdrawal(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("withdrawal_no"),
                row.getString("idempotency_key"),
                row.getLong("merchant_id"),
                row.getString("settlement_no"),
                row.getString("payout_account_no"),
                row.getLong("amount_cents"),
                row.getString("currency"),
                row.getString("bank_name"),
                row.getString("bank_account_holder"),
                row.getString("bank_account_masked"),
                row.getString("status"),
                row.getString("ledger_hold_id"),
                row.getString("payout_channel"),
                row.getString("payout_request_no"),
                row.getString("gateway_payout_no"),
                row.getString("payout_outcome_status"),
                row.getString("payout_ledger_tx_id"),
                row.getString("failed_reason"),
                row.getLong("applied_by"),
                row.getLong("reviewed_by"),
                instant(row, "reviewed_at"),
                instant(row, "paid_at"),
                instant(row, "last_queried_at"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static WithdrawalLog mapLog(Row row) {
        return new WithdrawalLog(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("withdrawal_id"),
                row.getString("withdrawal_no"),
                row.getString("from_status"),
                row.getString("to_status"),
                row.getString("action"),
                row.getString("actor_type"),
                row.getLong("actor_id"),
                row.getString("remark"),
                instant(row, "created_at"));
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return null;
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }

    private record PayoutContext(MerchantWithdrawal withdrawal, String bankAccountCipher,
                                 String channel, String channelType, int attemptNo, String extraMetaJson) {}

    private record Stage1Outcome(boolean alreadyPaid, WithdrawalDetail existingDetail, PayoutContext payoutContext) {}

    private static final class DuplicateWithdrawalIdemSignal extends RuntimeException {
        DuplicateWithdrawalIdemSignal() {
            super(null, null, false, false);
        }
    }
}
