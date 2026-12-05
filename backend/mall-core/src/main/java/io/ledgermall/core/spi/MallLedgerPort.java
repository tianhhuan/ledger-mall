package io.ledgermall.core.spi;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * SPI port isolating mall-core from ledger-core account provisioning, balance holds, and double-entry posting.
 *
 * <p>{@link #ensureAccounts(MallScope, List)} MUST always be invoked OUTSIDE any business database transaction;
 * {@code *WithConnection} methods MUST execute inside the caller-owned {@link SqlConnection} transaction.
 */
public interface MallLedgerPort {
    Future<Map<String, String>> ensureAccounts(MallScope scope, List<AccountSpec> accounts);

    Future<LedgerAccountBalance> getAccountBalance(MallScope scope, AccountSpec spec);

    Future<LedgerAccountBalance> getAccountBalanceWithConnection(SqlConnection conn, MallScope scope, AccountSpec spec);

    Future<String> holdWithConnection(SqlConnection conn, MallScope scope, LedgerHoldRequest request,
                                      Map<String, String> resolvedAccounts);

    Future<Void> releaseHoldWithConnection(SqlConnection conn, MallScope scope, String holdId,
                                           String idempotencyKey, String reason);

    Future<Boolean> hasOpenHoldForBizRefWithConnection(SqlConnection conn, MallScope scope, AccountSpec account,
                                                       String bizType, String bizRefId);

    Future<Void> releaseHoldByBizRefIfPresentWithConnection(SqlConnection conn, MallScope scope, AccountSpec account,
                                                            String bizType, String bizRefId,
                                                            String idempotencyKey, String reason);

    Future<String> settleHoldDirectWithConnection(SqlConnection conn, MallScope scope, String holdId,
                                                  AccountSpec targetAccount, long amountCents,
                                                  String idempotencyKey, String memo);

    Future<Long> postSettlementWithConnection(SqlConnection conn, MallScope scope,
                                              SettlementStrategy.SettlementPlan plan,
                                              Map<String, String> resolvedAccounts,
                                              String captureHoldId);

    Future<Long> postTransferWithConnection(SqlConnection conn, MallScope scope,
                                            String idempotencyKey, String bizType, String bizRefId, String memo,
                                            List<SettlementStrategy.SettlementLeg> legs,
                                            Map<String, String> resolvedAccounts);

    Future<LedgerReconcileSummary> reconcile(String ledgerCode);

    static String accountKey(String accountRole, long ownerId) {
        return accountRole + ":" + ownerId;
    }

    record TrialBalanceSummary(String assetCode, String debit, String credit, boolean balanced) {}

    record AccountMismatchSummary(long accountId, String assetCode, long actual, String expected) {}

    record LedgerReconcileSummary(
            String ledgerCode,
            boolean balanced,
            int accountCount,
            int discrepancyCount,
            List<TrialBalanceSummary> trialBalances,
            List<AccountMismatchSummary> balanceMismatches,
            List<AccountMismatchSummary> frozenMismatches) {
        public LedgerReconcileSummary {
            Objects.requireNonNull(ledgerCode, "ledgerCode");
            trialBalances = trialBalances == null ? List.of() : List.copyOf(trialBalances);
            balanceMismatches = balanceMismatches == null ? List.of() : List.copyOf(balanceMismatches);
            frozenMismatches = frozenMismatches == null ? List.of() : List.copyOf(frozenMismatches);
        }
    }

    record LedgerAccountBalance(long totalBalanceCents, long frozenBalanceCents, long availableBalanceCents) {}

    record AccountSpec(String accountRole, long ownerId, String currency) {
        public AccountSpec {
            if (accountRole == null || accountRole.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "accountRole", "accountRole is required");
            }
            if (ownerId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "ownerId", "ownerId must be positive");
            }
            if (currency == null || currency.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "currency", "currency is required");
            }
        }

        public String key() {
            return accountKey(accountRole, ownerId);
        }
    }

    record LedgerHoldRequest(String idempotencyKey, AccountSpec account, long amountCents,
                             Instant expiresAt, String bizType, String bizRefId, String memo) {
        public LedgerHoldRequest {
            if (idempotencyKey == null || idempotencyKey.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "idempotencyKey",
                        "idempotencyKey is required");
            }
            Objects.requireNonNull(account, "account");
            if (amountCents <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "amountCents", "amountCents must be positive");
            }
            Objects.requireNonNull(expiresAt, "expiresAt");
            if (bizType == null || bizType.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "bizType", "bizType is required");
            }
            if (bizRefId == null || bizRefId.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "bizRefId", "bizRefId is required");
            }
        }

        public LedgerHoldRequest(String idempotencyKey, long memberId, String currency, long amountCents,
                                 Instant expiresAt, String bizType, String bizRefId, String memo) {
            this(idempotencyKey, new AccountSpec("BUYER_BALANCE", memberId, currency), amountCents,
                    expiresAt, bizType, bizRefId, memo);
        }

        public String currency() {
            return account.currency();
        }

        public long memberId() {
            return account.ownerId();
        }
    }
}
