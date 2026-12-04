package io.ledgermall.b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import java.util.Objects;

/**
 * B2C merchant scope policy: normalizes all reads and writes to the single self-operated merchant (ID=1).
 */
public final class B2cMerchantScopePolicy implements MerchantScopePolicy {
    public static final long SELF_OPERATED_MERCHANT_ID = 1L;

    @Override
    public Future<ResolvedMerchantScope> resolveScope(MallScope scope) {
        if (scope == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope", "scope is required"));
        }
        if (scope.merchantId() != null && scope.merchantId() != SELF_OPERATED_MERCHANT_ID) {
            return Future.failedFuture(new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    "B2C mode only permits self-operated merchant " + SELF_OPERATED_MERCHANT_ID));
        }
        return Future.succeededFuture(new ResolvedMerchantScope(scope.tenantId(), SELF_OPERATED_MERCHANT_ID, false));
    }

    @Override
    public Future<Void> assertWriteAllowed(MallScope scope, long targetMerchantId) {
        if (scope == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope", "scope is required"));
        }
        if (scope.merchantId() != null && scope.merchantId() != SELF_OPERATED_MERCHANT_ID) {
            return Future.failedFuture(new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    "B2C mode only permits self-operated merchant " + SELF_OPERATED_MERCHANT_ID));
        }
        if (targetMerchantId != SELF_OPERATED_MERCHANT_ID) {
            return Future.failedFuture(new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    "Cannot write to non-self-operated merchant " + targetMerchantId + " in B2C mode"));
        }
        return Future.succeededFuture();
    }

    @Override
    public long defaultSelfOperatedMerchantId() {
        return SELF_OPERATED_MERCHANT_ID;
    }
}
