package io.ledgermall.core.service;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Reusable guard encapsulating {@link MerchantScopePolicy} read/write scope enforcement for SQL queries.
 */
public final class SqlMerchantGuard {
    private static final Pattern SAFE_COLUMN = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_.]*$");
    private final MerchantScopePolicy scopePolicy;

    public SqlMerchantGuard(MerchantScopePolicy scopePolicy) {
        this.scopePolicy = Objects.requireNonNull(scopePolicy, "scopePolicy");
    }

    public Future<MerchantScopePolicy.ResolvedMerchantScope> requireReadScope(MallScope scope) {
        Objects.requireNonNull(scope, "scope");
        return scopePolicy.resolveScope(scope);
    }

    public Future<SqlFilterClause> merchantFilter(MallScope scope, String columnName) {
        Objects.requireNonNull(scope, "scope");
        if (columnName == null || !SAFE_COLUMN.matcher(columnName).matches()) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "columnName", "Unsafe SQL column identifier");
        }
        return scopePolicy.resolveScope(scope).map(resolved -> {
            if (resolved.platformGlobalRead() && resolved.scopedMerchantId() == null) {
                return SqlFilterClause.empty();
            }
            return new SqlFilterClause(" AND " + columnName + " = ?", List.of(resolved.scopedMerchantId()));
        });
    }

    public Future<Void> assertWriteAllowed(MallScope scope, long targetMerchantId) {
        Objects.requireNonNull(scope, "scope");
        if (targetMerchantId <= 0) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "targetMerchantId",
                    "targetMerchantId must be positive"));
        }
        return scopePolicy.assertWriteAllowed(scope, targetMerchantId);
    }

    public Future<Long> resolveWriteMerchantId(MallScope scope, Long requestedMerchantId) {
        Objects.requireNonNull(scope, "scope");
        long candidate = requestedMerchantId != null
                ? requestedMerchantId
                : (scope.merchantId() != null ? scope.merchantId() : scopePolicy.defaultSelfOperatedMerchantId());
        return assertWriteAllowed(scope, candidate).map(candidate);
    }

    public record SqlFilterClause(String sqlFragment, List<Object> params) {
        public SqlFilterClause {
            Objects.requireNonNull(sqlFragment, "sqlFragment");
            params = List.copyOf(Objects.requireNonNull(params, "params"));
        }

        public static SqlFilterClause empty() {
            return new SqlFilterClause("", List.of());
        }
    }
}
