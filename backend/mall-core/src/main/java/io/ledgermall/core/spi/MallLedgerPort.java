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

    Future<String> holdWithConnection(SqlConnection conn, MallScope scope, LedgerHoldRequest request,
                                      Map<String, String> resolvedAccounts);

    Future<Void> releaseHoldWithConnection(SqlConnection conn, MallScope scope, String holdId,
                                           String idempotencyKey, String reason);

    Future<Long> postSettlementWithConnection(SqlConnection conn, MallScope scope,
                                              SettlementStrategy.SettlementPlan plan,
                                              Map<String, String> resolvedAccounts,
                                              String captureHoldId);

    static String accountKey(String accountRole, long ownerId) {
        return accountRole + ":" + ownerId;
    }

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

    record LedgerHoldRequest(String idempotencyKey, long memberId, String currency, long amountCents,
                             Instant expiresAt, String bizType, String bizRefId, String memo) {
        public LedgerHoldRequest {
            if (idempotencyKey == null || idempotencyKey.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "idempotencyKey",
                        "idempotencyKey is required");
            }
            if (memberId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "memberId", "memberId must be positive");
            }
            if (currency == null || currency.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "currency", "currency is required");
            }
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
    }
}
