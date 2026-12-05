package io.ledgermall.b2b2c;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallLedgerPort.LedgerAccountBalance;
import io.ledgermall.core.spi.MerchantDebtHook;
import io.ledgermall.core.spi.SettlementStrategy.SettlementLeg;
import io.ledgermall.core.spi.SettlementStrategy.SettlementSide;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.ledgermall.b2b2c.B2b2cSql.*;

/**
 * B2B2C service managing platform arbitration clawback advances, automatic order-settlement debt offsets,
 * offline cash repayments, and merchant debt log queries.
 */
public final class B2b2cMerchantDebtService implements MerchantDebtHook {
    static final String ROLE_PAYABLE = "MERCHANT_SETTLEMENT_PAYABLE";
    static final String ROLE_RECEIVABLE = "MERCHANT_CLAWBACK_RECEIVABLE";
    static final String ROLE_CASH_CLEARING = "PLATFORM_CASH_CLEARING";
    private static final String DEFAULT_CURRENCY = "CNY";

    private final Pool pool;
    private final BizIdGenerator idGenerator;
    private volatile MallLedgerPort ledgerPort;

    public B2b2cMerchantDebtService(Pool pool, BizIdGenerator idGenerator) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
    }

    public void bindLedgerPort(MallLedgerPort ledgerPort) {
        this.ledgerPort = Objects.requireNonNull(ledgerPort, "ledgerPort");
    }

    private MallLedgerPort requireLedgerPort() {
        MallLedgerPort port = this.ledgerPort;
        if (port == null) {
            throw new IllegalStateException("MallLedgerPort has not been bound to B2b2cMerchantDebtService yet");
        }
        return port;
    }

    @Override
    public Future<Void> onClawbackAdvanced(SqlConnection conn, ClawbackAdvanceEvent event) {
        if (event == null || event.advanceCents() <= 0L || event.merchantId() == 1L) {
            return Future.succeededFuture();
        }
        String idemKey = "DEBT_ADVANCE:" + event.afterSaleNo();
        return first(conn, "SELECT id FROM mall_merchant_debt_log WHERE idempotency_key = ?", idemKey)
                .compose(existing -> {
                    if (existing != null) {
                        return Future.succeededFuture();
                    }
                    AccountSpec receivableSpec = new AccountSpec(
                            ROLE_RECEIVABLE, event.merchantId(), event.currency());
                    return requireLedgerPort().getAccountBalanceWithConnection(conn, event.scope(), receivableSpec)
                            .compose(bal -> {
                                long balanceAfter = Math.max(0L, bal.totalBalanceCents());
                                return query(conn, """
                                        INSERT INTO mall_merchant_debt_log (
                                            tenant_id, merchant_id, change_type, delta_cents,
                                            balance_after_cents, ref_type, ref_no, idempotency_key,
                                            operator_id, remark, created_at
                                        ) VALUES (?, ?, 'ARBITRATION_ADVANCE', ?, ?, 'AFTER_SALE', ?, ?, ?, ?, ?)
                                        """,
                                        event.tenantId(), event.merchantId(), event.advanceCents(),
                                        balanceAfter, event.afterSaleNo(), idemKey,
                                        event.operatorId(),
                                        truncate("Platform arbitration clawback advance for " + event.orderNo(), 255),
                                        now())
                                        .recover(cause -> duplicateConstraint(cause, "uk_mall_m_debt_idem")
                                                ? Future.succeededFuture()
                                                : Future.failedFuture(cause))
                                        .mapEmpty();
                            });
                });
    }

    @Override
    public Future<Long> offsetDebtOnOrderSettled(SqlConnection conn, OrderSettledDebtEvent event) {
        if (event == null || event.merchantId() == 1L || event.merchantNetPayableCents() <= 0L) {
            return Future.succeededFuture(0L);
        }
        String idemKey = "DEBT_OFFSET:" + event.orderNo();
        return first(conn, "SELECT delta_cents FROM mall_merchant_debt_log WHERE idempotency_key = ?", idemKey)
                .compose(existing -> {
                    if (existing != null) {
                        return Future.succeededFuture(Math.abs(existing.getLong("delta_cents")));
                    }
                    MallLedgerPort port = requireLedgerPort();
                    AccountSpec receivableSpec = new AccountSpec(
                            ROLE_RECEIVABLE, event.merchantId(), event.currency());
                    return port.getAccountBalanceWithConnection(conn, event.scope(), receivableSpec)
                            .compose(debtBal -> {
                                long debt = Math.max(0L, debtBal.totalBalanceCents());
                                if (debt <= 0L) {
                                    return Future.succeededFuture(0L);
                                }
                                long offset = Math.min(debt, event.merchantNetPayableCents());
                                List<SettlementLeg> legs = List.of(
                                        new SettlementLeg(ROLE_PAYABLE, event.merchantId(),
                                                SettlementSide.DEBIT, offset,
                                                "Auto offset payable for merchant debt " + event.orderNo()),
                                        new SettlementLeg(ROLE_RECEIVABLE, event.merchantId(),
                                                SettlementSide.CREDIT, offset,
                                                "Auto offset receivable on order settled " + event.orderNo()));
                                return port.postTransferWithConnection(
                                                conn, event.scope(), idemKey,
                                                "MALL_MERCHANT_DEBT_OFFSET", event.orderNo(),
                                                "Auto offset merchant debt on order settled " + event.orderNo(),
                                                legs, event.resolvedAccounts())
                                        .compose(txId -> port.getAccountBalanceWithConnection(
                                                conn, event.scope(), receivableSpec))
                                        .compose(updatedDebtBal -> {
                                            long balanceAfter = Math.max(0L, updatedDebtBal.totalBalanceCents());
                                            return query(conn, """
                                                    INSERT INTO mall_merchant_debt_log (
                                                        tenant_id, merchant_id, change_type, delta_cents,
                                                        balance_after_cents, ref_type, ref_no, idempotency_key,
                                                        operator_id, remark, created_at
                                                    ) VALUES (?, ?, 'SETTLEMENT_AUTO_OFFSET', ?, ?, 'ORDER', ?, ?, NULL, ?, ?)
                                                    """,
                                                    event.tenantId(), event.merchantId(), -offset,
                                                    balanceAfter, event.orderNo(), idemKey,
                                                    truncate("Order settled auto offset " + event.orderNo(), 255),
                                                    now())
                                                    .map(offset);
                                        });
                            });
                });
    }

    public Future<MerchantDebtSummary> getMerchantDebtSummaryAndLogs(MallScope scope, long merchantId,
                                                                     int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(merchantId > 0L, "merchantId", "merchantId must be positive");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            String tenantId = scope.tenantId();
            MallLedgerPort port = requireLedgerPort();

            return first(pool, "SELECT id FROM mall_merchant WHERE tenant_id = ? AND id = ?", tenantId, merchantId)
                    .compose(mRow -> {
                        if (mRow == null) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.MERCHANT_NOT_FOUND, "merchantId",
                                    "Merchant not found: " + merchantId));
                        }
                        Future<LedgerAccountBalance> debtFut = port.getAccountBalance(
                                scope, new AccountSpec(ROLE_RECEIVABLE, merchantId, DEFAULT_CURRENCY));
                        Future<LedgerAccountBalance> payableFut = port.getAccountBalance(
                                scope, new AccountSpec(ROLE_PAYABLE, merchantId, DEFAULT_CURRENCY));
                        Future<PageResult<MerchantDebtLog>> logsFut = queryLogsPage(
                                pool, tenantId, merchantId, page, pageSize);
                        return Future.all(debtFut, payableFut, logsFut).map(all -> {
                            LedgerAccountBalance debtBal = all.resultAt(0);
                            LedgerAccountBalance payBal = all.resultAt(1);
                            PageResult<MerchantDebtLog> logs = all.resultAt(2);
                            return new MerchantDebtSummary(
                                    merchantId,
                                    Math.max(0L, debtBal.totalBalanceCents()),
                                    Math.max(0L, payBal.availableBalanceCents()),
                                    logs);
                        });
                    });
        });
    }

    public Future<RepayDebtResult> repayDebtOffline(MallScope scope, long merchantId, String idempotencyKey,
                                                    long amountCents, String remark) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(merchantId > 0L, "merchantId", "merchantId must be positive");
            String idemKey = requireNonBlank(idempotencyKey, "idempotencyKey", 128);
            require(amountCents > 0L, "amountCents", "amountCents must be positive");
            String normRemark = normalizeOptional(remark, "remark", 255);
            String tenantId = scope.tenantId();
            MallLedgerPort port = requireLedgerPort();

            // Phase A (outside TX): validate merchant, fast-path idempotency check, ensureAccounts
            return first(pool, "SELECT id FROM mall_merchant WHERE tenant_id = ? AND id = ?", tenantId, merchantId)
                    .compose(mRow -> {
                        if (mRow == null) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.MERCHANT_NOT_FOUND, "merchantId",
                                    "Merchant not found: " + merchantId));
                        }
                        return first(pool, "SELECT * FROM mall_merchant_debt_log WHERE idempotency_key = ?", idemKey);
                    })
                    .compose(existingRow -> {
                        if (existingRow != null) {
                            return buildReplayResult(scope, merchantId, amountCents, existingRow);
                        }
                        return port.ensureAccounts(scope, List.of(
                                        new AccountSpec(ROLE_CASH_CLEARING, 1L, DEFAULT_CURRENCY),
                                        new AccountSpec(ROLE_RECEIVABLE, merchantId, DEFAULT_CURRENCY),
                                        new AccountSpec(ROLE_PAYABLE, merchantId, DEFAULT_CURRENCY)))
                                .compose(resolvedAccounts -> executeRepayTx(
                                        scope, tenantId, merchantId, idemKey, amountCents, normRemark,
                                        resolvedAccounts));
                    });
        });
    }

    private Future<RepayDebtResult> executeRepayTx(MallScope scope, String tenantId, long merchantId,
                                                   String idemKey, long amountCents, String normRemark,
                                                   Map<String, String> resolvedAccounts) {
        MallLedgerPort port = requireLedgerPort();
        String repayNo = idGenerator.nextId("DRP");
        AccountSpec receivableSpec = new AccountSpec(ROLE_RECEIVABLE, merchantId, DEFAULT_CURRENCY);
        AccountSpec payableSpec = new AccountSpec(ROLE_PAYABLE, merchantId, DEFAULT_CURRENCY);

        return pool.withTransaction(conn ->
                        // Lock order 0: mall_merchant FOR UPDATE
                        first(conn, "SELECT id FROM mall_merchant WHERE id = ? FOR UPDATE", merchantId)
                                .compose(ignored -> first(conn,
                                        "SELECT * FROM mall_merchant_debt_log WHERE idempotency_key = ?", idemKey))
                                .compose(existingRow -> {
                                    if (existingRow != null) {
                                        return buildReplayResultWithConn(conn, scope, merchantId, amountCents, existingRow);
                                    }
                                    return port.getAccountBalanceWithConnection(conn, scope, receivableSpec)
                                            .compose(debtBal -> {
                                                long currentDebt = Math.max(0L, debtBal.totalBalanceCents());
                                                if (amountCents > currentDebt) {
                                                    return Future.failedFuture(new B2b2cException(
                                                            B2b2cErrorCode.MERCHANT_DEBT_REPAY_EXCEEDS_BALANCE,
                                                            "amountCents",
                                                            "Offline repay amount (" + amountCents
                                                                    + " cents) exceeds current debt balance ("
                                                                    + currentDebt + " cents)"));
                                                }
                                                List<SettlementLeg> legs = List.of(
                                                        new SettlementLeg(ROLE_CASH_CLEARING, 1L,
                                                                SettlementSide.DEBIT, amountCents,
                                                                "Offline debt repayment cash clearing " + repayNo),
                                                        new SettlementLeg(ROLE_RECEIVABLE, merchantId,
                                                                SettlementSide.CREDIT, amountCents,
                                                                "Offline debt repayment " + repayNo));
                                                return port.postTransferWithConnection(
                                                                conn, scope, "DEBT_REPAY:" + idemKey,
                                                                "MALL_MERCHANT_DEBT_REPAY", repayNo,
                                                                "Offline debt repayment " + repayNo,
                                                                legs, resolvedAccounts)
                                                        .compose(txId -> Future.all(
                                                                port.getAccountBalanceWithConnection(
                                                                        conn, scope, receivableSpec),
                                                                port.getAccountBalanceWithConnection(
                                                                        conn, scope, payableSpec)))
                                                        .compose(balAll -> {
                                                            long debtAfter = Math.max(0L,
                                                                    ((LedgerAccountBalance) balAll.resultAt(0))
                                                                            .totalBalanceCents());
                                                            long payableAvail = Math.max(0L,
                                                                    ((LedgerAccountBalance) balAll.resultAt(1))
                                                                            .availableBalanceCents());
                                                            return query(conn, """
                                                                    INSERT INTO mall_merchant_debt_log (
                                                                        tenant_id, merchant_id, change_type, delta_cents,
                                                                        balance_after_cents, ref_type, ref_no,
                                                                        idempotency_key, operator_id, remark, created_at
                                                                    ) VALUES (?, ?, 'OFFLINE_REPAY', ?, ?, 'OFFLINE_REPAY', ?, ?, ?, ?, ?)
                                                                    """,
                                                                    tenantId, merchantId, -amountCents, debtAfter,
                                                                    repayNo, idemKey, scope.operatorId(),
                                                                    normRemark, now())
                                                                    .recover(cause -> {
                                                                        if (duplicateConstraint(cause, "uk_mall_m_debt_idem")) {
                                                                            return Future.failedFuture(new DuplicateDebtIdemSignal());
                                                                        }
                                                                        return Future.failedFuture(cause);
                                                                    })
                                                                    .compose(res -> first(conn,
                                                                            "SELECT * FROM mall_merchant_debt_log WHERE id = ?",
                                                                            insertedId(res)))
                                                                    .map(row -> new RepayDebtResult(
                                                                            merchantId, debtAfter, payableAvail,
                                                                            mapLog(row), false));
                                                        });
                                            });
                                }))
                .recover(cause -> {
                    if (cause instanceof DuplicateDebtIdemSignal) {
                        // ROLLBACK already completed; fresh read-only query for idempotent replay
                        return first(pool, "SELECT * FROM mall_merchant_debt_log WHERE idempotency_key = ?", idemKey)
                                .compose(row -> {
                                    if (row == null) {
                                        return Future.failedFuture(new B2b2cException(
                                                B2b2cErrorCode.CONFLICT, "idempotencyKey",
                                                "Idempotent replay conflict for key: " + idemKey));
                                    }
                                    return buildReplayResult(scope, merchantId, amountCents, row);
                                });
                    }
                    return Future.failedFuture(cause);
                });
    }

    private Future<RepayDebtResult> buildReplayResult(MallScope scope, long merchantId, long amountCents, Row row) {
        validateReplayMatch(merchantId, amountCents, row);
        MallLedgerPort port = requireLedgerPort();
        return Future.all(
                        port.getAccountBalance(scope, new AccountSpec(ROLE_RECEIVABLE, merchantId, DEFAULT_CURRENCY)),
                        port.getAccountBalance(scope, new AccountSpec(ROLE_PAYABLE, merchantId, DEFAULT_CURRENCY)))
                .map(all -> {
                    LedgerAccountBalance debtBal = all.resultAt(0);
                    LedgerAccountBalance payBal = all.resultAt(1);
                    return new RepayDebtResult(
                            merchantId,
                            Math.max(0L, debtBal.totalBalanceCents()),
                            Math.max(0L, payBal.availableBalanceCents()),
                            mapLog(row),
                            true);
                });
    }

    private Future<RepayDebtResult> buildReplayResultWithConn(SqlConnection conn, MallScope scope, long merchantId,
                                                              long amountCents, Row row) {
        validateReplayMatch(merchantId, amountCents, row);
        MallLedgerPort port = requireLedgerPort();
        return Future.all(
                        port.getAccountBalanceWithConnection(
                                conn, scope, new AccountSpec(ROLE_RECEIVABLE, merchantId, DEFAULT_CURRENCY)),
                        port.getAccountBalanceWithConnection(
                                conn, scope, new AccountSpec(ROLE_PAYABLE, merchantId, DEFAULT_CURRENCY)))
                .map(all -> {
                    LedgerAccountBalance debtBal = all.resultAt(0);
                    LedgerAccountBalance payBal = all.resultAt(1);
                    return new RepayDebtResult(
                            merchantId,
                            Math.max(0L, debtBal.totalBalanceCents()),
                            Math.max(0L, payBal.availableBalanceCents()),
                            mapLog(row),
                            true);
                });
    }

    private static void validateReplayMatch(long merchantId, long amountCents, Row row) {
        if (row.getLong("merchant_id") != merchantId
                || !"OFFLINE_REPAY".equals(row.getString("change_type"))
                || -row.getLong("delta_cents") != amountCents) {
            throw new B2b2cException(
                    B2b2cErrorCode.CONFLICT, "idempotencyKey",
                    "Idempotency key already used with different merchant or amount");
        }
    }

    private static Future<PageResult<MerchantDebtLog>> queryLogsPage(SqlClient client, String tenantId,
                                                                     long merchantId, int page, int pageSize) {
        return first(client,
                "SELECT COUNT(*) AS cnt FROM mall_merchant_debt_log WHERE tenant_id = ? AND merchant_id = ?",
                tenantId, merchantId)
                .compose(countRow -> {
                    long total = countRow == null ? 0L : countRow.getLong("cnt");
                    if (total == 0L) {
                        return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                    }
                    return query(client, """
                                    SELECT * FROM mall_merchant_debt_log
                                    WHERE tenant_id = ? AND merchant_id = ?
                                    ORDER BY created_at DESC, id DESC
                                    LIMIT ? OFFSET ?
                                    """, tenantId, merchantId, pageSize, (page - 1) * pageSize)
                            .map(rs -> new PageResult<>(
                                    rows(rs, B2b2cMerchantDebtService::mapLog), total, page, pageSize));
                });
    }

    private static MerchantDebtLog mapLog(Row row) {
        return new MerchantDebtLog(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getString("change_type"),
                row.getLong("delta_cents"),
                row.getLong("balance_after_cents"),
                row.getString("ref_type"),
                row.getString("ref_no"),
                row.getString("idempotency_key"),
                row.getLong("operator_id"),
                row.getString("remark"),
                instant(row, "created_at"));
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return null;
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }

    public record MerchantDebtLog(
            long id,
            String tenantId,
            long merchantId,
            String changeType,
            long deltaCents,
            long balanceAfterCents,
            String refType,
            String refNo,
            String idempotencyKey,
            Long operatorId,
            String remark,
            Instant createdAt) {}

    public record MerchantDebtSummary(
            long merchantId,
            long debtBalanceCents,
            long payableAvailableCents,
            PageResult<MerchantDebtLog> logs) {}

    public record RepayDebtResult(
            long merchantId,
            long debtBalanceCents,
            long payableAvailableCents,
            MerchantDebtLog log,
            boolean idempotentReplay) {}

    private static final class DuplicateDebtIdemSignal extends RuntimeException {
        DuplicateDebtIdemSignal() {
            super(null, null, false, false);
        }
    }
}
