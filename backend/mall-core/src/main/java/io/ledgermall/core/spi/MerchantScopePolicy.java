package io.ledgermall.core.spi;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import java.util.Objects;

/**
 * SPI governing merchant data isolation (single self-operated vs. multi-merchant B2B2C).
 */
public interface MerchantScopePolicy {
    Future<ResolvedMerchantScope> resolveScope(MallScope scope);

    Future<Void> assertWriteAllowed(MallScope scope, long targetMerchantId);

    long defaultSelfOperatedMerchantId();

    record ResolvedMerchantScope(String tenantId, Long scopedMerchantId, boolean platformGlobalRead) {
        public ResolvedMerchantScope {
            Objects.requireNonNull(tenantId, "tenantId");
            if (!platformGlobalRead && (scopedMerchantId == null || scopedMerchantId <= 0)) {
                throw new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED,
                        "scopedMerchantId must be positive when platformGlobalRead is false");
            }
            if (scopedMerchantId != null && scopedMerchantId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "scopedMerchantId",
                        "scopedMerchantId must be positive");
            }
        }
    }
}
