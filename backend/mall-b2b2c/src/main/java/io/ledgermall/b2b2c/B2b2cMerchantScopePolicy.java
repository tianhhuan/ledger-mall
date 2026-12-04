package io.ledgermall.b2b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;

/**
 * B2B2C merchant scope policy: locks merchant-portal actors to their own merchantId while allowing
 * ADMIN_PLATFORM global reads.
 */
public final class B2b2cMerchantScopePolicy implements MerchantScopePolicy {
    public static final long SELF_OPERATED_MERCHANT_ID = 1L;

    @Override
    public Future<ResolvedMerchantScope> resolveScope(MallScope scope) {
        if (scope == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope", "scope is required"));
        }
        if (scope.isAdminPlatform()) {
            if (scope.merchantId() == null) {
                return Future.succeededFuture(new ResolvedMerchantScope(scope.tenantId(), null, true));
            }
            return Future.succeededFuture(new ResolvedMerchantScope(scope.tenantId(), scope.merchantId(), false));
        }
        if (scope.channel() == MallChannel.MERCHANT_PORTAL) {
            if (scope.merchantId() == null) {
                return Future.failedFuture(new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED,
                        "Merchant portal scope requires explicit merchantId"));
            }
            return Future.succeededFuture(new ResolvedMerchantScope(scope.tenantId(), scope.merchantId(), false));
        }
        if (scope.merchantId() != null) {
            return Future.succeededFuture(new ResolvedMerchantScope(scope.tenantId(), scope.merchantId(), false));
        }
        return Future.succeededFuture(new ResolvedMerchantScope(scope.tenantId(), null, true));
    }

    @Override
    public Future<Void> assertWriteAllowed(MallScope scope, long targetMerchantId) {
        if (scope == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope", "scope is required"));
        }
        if (targetMerchantId <= 0) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "targetMerchantId",
                    "targetMerchantId must be positive"));
        }
        if (scope.isAdminPlatform()) {
            return Future.succeededFuture();
        }
        if (scope.channel() == MallChannel.MERCHANT_PORTAL) {
            if (scope.merchantId() == null || scope.merchantId() != targetMerchantId) {
                return Future.failedFuture(new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED,
                        "Merchant operator (" + scope.merchantId() + ") cannot mutate merchant " + targetMerchantId));
            }
            return Future.succeededFuture();
        }
        if (scope.merchantId() != null && scope.merchantId() != targetMerchantId) {
            return Future.failedFuture(new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    "Scope merchant (" + scope.merchantId() + ") cannot mutate merchant " + targetMerchantId));
        }
        return Future.succeededFuture();
    }

    @Override
    public long defaultSelfOperatedMerchantId() {
        return SELF_OPERATED_MERCHANT_ID;
    }
}
