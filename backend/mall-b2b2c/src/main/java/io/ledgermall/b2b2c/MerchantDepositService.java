package io.ledgermall.b2b2c;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallLedgerPort.LedgerAccountBalance;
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
 * Service managing B2B2C merchant security deposits ({@code MERCHANT_DEPOSIT}):
 * pay, refund, forfeit double-entry ledger postings and audit logs.
 */
public final class MerchantDepositService {
    static final String ROLE_DEPOSIT = "MERCHANT_DEPOSIT";
    static final String ROLE_CASH_CLEARING = "PLATFORM_CASH_CLEARING";
    static final String ROLE_PENALTY_REVENUE = "PLATFORM_PENALTY_REVENUE";
    private static final String DEFAULT_CURRENCY = "CNY";

    private final Pool pool;
    private final MallLedgerPort ledgerPort;
    private final BizIdGenerator idGenerator;

    public MerchantDepositService(Pool pool, MallLedgerPort ledgerPort, BizIdGenerator idGenerator) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.ledgerPort = Objects.requireNonNull(ledgerPort, "ledgerPort");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
    }

    public Future<DepositSummary> getDepositSummaryAndLogs(MallScope scope, long merchantId, int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(merchantId > 0L, "merchantId", "merchantId must be positive");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            String tenantId = scope.tenantId();
            return first(pool, "SELECT id FROM mall_merchant WHERE tenant_id = ? AND id = ?", tenantId, merchantId)
                    .compose(mRow -> {
                        if (mRow == null) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.MERCHANT_NOT_FOUND, "merchantId",
                                    "Merchant not found: " + merchantId));
                        }
                        Future<LedgerAccountBalance> balFut = ledgerPort.getAccountBalance(
                                scope, new AccountSpec(ROLE_DEPOSIT, merchantId, DEFAULT_CURRENCY));
                        Future<PageResult<DepositLog>> logsFut = queryLogsPage(pool, tenantId, merchantId, page, pageSize);
                        return Future.all(balFut, logsFut).map(all -> {
                            LedgerAccountBalance bal = all.resultAt(0);
                            PageResult<DepositLog> logs = all.resultAt(1);
                            return new DepositSummary(merchantId, Math.max(0L, bal.totalBalanceCents()), logs);
                        });
                    });
        });
    }

    public Future<DepositOperateResult> operateDeposit(MallScope scope, long merchantId, String idempotencyKey,
                                                       String action, long amountCents, String remark) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(merchantId > 0L, "merchantId", "merchantId must be positive");
            String idemKey = requireNonBlank(idempotencyKey, "idempotencyKey", 128);
            String act = requireNonBlank(action, "action", 24);
            require("PAY".equals(act) || "REFUND".equals(act) || "FORFEIT".equals(act),
                    "action", "action must be PAY, REFUND, or FORFEIT");
            require(amountCents > 0L, "amountCents", "amountCents must be positive");
            String normRemark = normalizeOptional(remark, "remark", 500);
            String tenantId = scope.tenantId();

            // Phase A (outside TX): verify merchant exists, fast-path idempotency check, ensureAccounts
            return first(pool, "SELECT id FROM mall_merchant WHERE tenant_id = ? AND id = ?", tenantId, merchantId)
                    .compose(mRow -> {
                        if (mRow == null) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.MERCHANT_NOT_FOUND, "merchantId",
                                    "Merchant not found: " + merchantId));
                        }
                        return first(pool, """
                                SELECT * FROM mall_merchant_deposit_log
                                WHERE tenant_id = ? AND idempotency_key = ?
                                """, tenantId, idemKey);
                    })
                    .compose(existingRow -> {
                        if (existingRow != null) {
                            return Future.succeededFuture(buildReplayResult(merchantId, act, amountCents, existingRow));
                        }
                        return ledgerPort.ensureAccounts(scope, List.of(
                                        new AccountSpec(ROLE_CASH_CLEARING, 1L, DEFAULT_CURRENCY),
                                        new AccountSpec(ROLE_PENALTY_REVENUE, 1L, DEFAULT_CURRENCY),
                                        new AccountSpec(ROLE_DEPOSIT, merchantId, DEFAULT_CURRENCY)))
                                .compose(resolvedAccounts -> executeOperateTx(
                                        scope, tenantId, merchantId, idemKey, act, amountCents,
                                        normRemark, resolvedAccounts));
                    });
        });
    }

    private Future<DepositOperateResult> executeOperateTx(MallScope scope, String tenantId, long merchantId,
                                                          String idemKey, String action, long amountCents,
                                                          String remark, Map<String, String> resolvedAccounts) {
        String bizRefNo = idGenerator.nextId("DEP");
        AccountSpec depositSpec = new AccountSpec(ROLE_DEPOSIT, merchantId, DEFAULT_CURRENCY);

        return pool.withTransaction(conn ->
                // Lock order 0: mall_merchant FOR UPDATE
                first(conn, "SELECT id FROM mall_merchant WHERE tenant_id = ? AND id = ? FOR UPDATE",
                        tenantId, merchantId)
                        .compose(ignored -> first(conn, """
                                SELECT * FROM mall_merchant_deposit_log
                                WHERE tenant_id = ? AND idempotency_key = ?
                                """, tenantId, idemKey))
                        .compose(existingRow -> {
                            if (existingRow != null) {
                                return Future.succeededFuture(
                                        buildReplayResult(merchantId, action, amountCents, existingRow));
                            }
                            return ledgerPort.getAccountBalanceWithConnection(conn, scope, depositSpec)
                                    .compose(bal -> {
                                        long available = Math.max(0L, bal.availableBalanceCents());
                                        if (!"PAY".equals(action) && amountCents > available) {
                                            return Future.failedFuture(new B2b2cException(
                                                    B2b2cErrorCode.DEPOSIT_INSUFFICIENT_BALANCE, "amountCents",
                                                    "Deposit operation amount (" + amountCents
                                                            + " cents) exceeds deposit balance ("
                                                            + available + " cents)"));
                                        }
                                        List<SettlementLeg> legs = buildLegs(action, merchantId, amountCents, bizRefNo);
                                        String txIdemKey = "MALL_DEPOSIT:" + idemKey;
                                        return ledgerPort.postTransferWithConnection(
                                                        conn, scope, txIdemKey,
                                                        "MALL_MERCHANT_DEPOSIT_" + action, bizRefNo,
                                                        "Merchant deposit " + action + " #" + merchantId,
                                                        legs, resolvedAccounts)
                                                .compose(txId -> ledgerPort.getAccountBalanceWithConnection(
                                                                conn, scope, depositSpec)
                                                        .compose(updatedBal -> insertLogAndResult(
                                                                conn, tenantId, merchantId, action, amountCents,
                                                                Math.max(0L, updatedBal.totalBalanceCents()),
                                                                txId, idemKey, scope.operatorId(), remark)));
                                    });
                        }));
    }

    private Future<DepositOperateResult> insertLogAndResult(SqlConnection conn, String tenantId, long merchantId,
                                                            String action, long amountCents, long balanceAfter,
                                                            Long txId, String idemKey, Long operatorId,
                                                            String remark) {
        long delta = "PAY".equals(action) ? amountCents : -amountCents;
        return query(conn, """
                        INSERT INTO mall_merchant_deposit_log (
                            tenant_id, merchant_id, change_type, delta_cents,
                            balance_after_cents, ledger_tx_id, idempotency_key,
                            operator_id, remark, created_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                tenantId, merchantId, action, delta, balanceAfter, txId, idemKey, operatorId, remark, now())
                .map(ignored -> new DepositOperateResult(
                        merchantId, action, amountCents, balanceAfter, txId, false));
    }

    private static List<SettlementLeg> buildLegs(String action, long merchantId, long amountCents, String bizRefNo) {
        return switch (action) {
            case "PAY" -> List.of(
                    new SettlementLeg(ROLE_CASH_CLEARING, 1L, SettlementSide.DEBIT, amountCents,
                            "Merchant deposit pay clearing " + bizRefNo),
                    new SettlementLeg(ROLE_DEPOSIT, merchantId, SettlementSide.CREDIT, amountCents,
                            "Merchant deposit pay credit " + bizRefNo));
            case "REFUND" -> List.of(
                    new SettlementLeg(ROLE_DEPOSIT, merchantId, SettlementSide.DEBIT, amountCents,
                            "Merchant deposit refund debit " + bizRefNo),
                    new SettlementLeg(ROLE_CASH_CLEARING, 1L, SettlementSide.CREDIT, amountCents,
                            "Merchant deposit refund clearing " + bizRefNo));
            case "FORFEIT" -> List.of(
                    new SettlementLeg(ROLE_DEPOSIT, merchantId, SettlementSide.DEBIT, amountCents,
                            "Merchant deposit forfeit debit " + bizRefNo),
                    new SettlementLeg(ROLE_PENALTY_REVENUE, 1L, SettlementSide.CREDIT, amountCents,
                            "Merchant deposit forfeit revenue " + bizRefNo));
            default -> throw new B2b2cException(B2b2cErrorCode.INVALID_ARGUMENT, "action",
                    "Unsupported deposit action: " + action);
        };
    }

    private static DepositOperateResult buildReplayResult(long merchantId, String action,
                                                          long amountCents, Row existingRow) {
        long loggedMerchantId = existingRow.getLong("merchant_id");
        String loggedType = existingRow.getString("change_type");
        long loggedAmount = Math.abs(existingRow.getLong("delta_cents"));
        if (loggedMerchantId != merchantId || !action.equals(loggedType) || loggedAmount != amountCents) {
            throw new B2b2cException(B2b2cErrorCode.CONFLICT, "idempotencyKey",
                    "Idempotency key already used with different deposit parameters");
        }
        return new DepositOperateResult(
                merchantId,
                loggedType,
                loggedAmount,
                existingRow.getLong("balance_after_cents"),
                existingRow.getLong("ledger_tx_id"),
                true);
    }

    private static Future<PageResult<DepositLog>> queryLogsPage(SqlClient client, String tenantId,
                                                                long merchantId, int page, int pageSize) {
        int offset = (page - 1) * pageSize;
        return first(client, """
                        SELECT COUNT(*) AS cnt
                        FROM mall_merchant_deposit_log
                        WHERE tenant_id = ? AND merchant_id = ?
                        """, tenantId, merchantId)
                .compose(cntRow -> {
                    long total = cntRow == null ? 0L : cntRow.getLong("cnt");
                    if (total == 0L) {
                        return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                    }
                    return query(client, """
                                    SELECT id, merchant_id, change_type, delta_cents, balance_after_cents,
                                           ledger_tx_id, idempotency_key, operator_id, remark, created_at
                                    FROM mall_merchant_deposit_log
                                    WHERE tenant_id = ? AND merchant_id = ?
                                    ORDER BY created_at DESC, id DESC
                                    LIMIT ? OFFSET ?
                                    """, tenantId, merchantId, pageSize, offset)
                            .map(rs -> new PageResult<>(rows(rs, MerchantDepositService::mapLog),
                                    total, page, pageSize));
                });
    }

    private static DepositLog mapLog(Row row) {
        return new DepositLog(
                row.getLong("id"),
                row.getLong("merchant_id"),
                row.getString("change_type"),
                row.getLong("delta_cents"),
                row.getLong("balance_after_cents"),
                row.getLong("ledger_tx_id"),
                row.getString("idempotency_key"),
                row.getLong("operator_id"),
                row.getString("remark"),
                instant(row, "created_at"));
    }

    public record DepositLog(
            long id,
            long merchantId,
            String changeType,
            long deltaCents,
            long balanceAfterCents,
            Long ledgerTxId,
            String idempotencyKey,
            Long operatorId,
            String remark,
            Instant createdAt) {}

    public record DepositSummary(
            long merchantId,
            long depositBalanceCents,
            PageResult<DepositLog> logs) {}

    public record DepositOperateResult(
            long merchantId,
            String changeType,
            long amountCents,
            long depositBalanceAfterCents,
            Long ledgerTxId,
            boolean idempotentReplay) {}
}
