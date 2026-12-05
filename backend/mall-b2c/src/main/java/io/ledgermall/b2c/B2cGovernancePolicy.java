package io.ledgermall.b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.GovernancePolicy;
import io.vertx.core.Future;

/**
 * B2C governance policy: auto-approves self-operated product publishing and routes after-sales directly to platform.
 */
public final class B2cGovernancePolicy implements GovernancePolicy {
    @Override
    public Future<ProductPublishEvaluation> evaluateProductPublish(MallScope scope, ProductPublishContext context) {
        if (scope == null || context == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope/context is required"));
        }
        return Future.succeededFuture(new ProductPublishEvaluation(
                PublishDecision.AUTO_APPROVED,
                "Self-operated B2C items are auto-approved"));
    }

    @Override
    public Future<MerchantOperationDecision> evaluateMerchantOperation(MallScope scope, long targetMerchantId,
                                                                       MerchantOperationType operationType) {
        if (scope == null || operationType == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope and operationType are required"));
        }
        if (targetMerchantId != B2cMerchantScopePolicy.SELF_OPERATED_MERCHANT_ID) {
            return Future.failedFuture(new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    "B2C mode rejects operations on third-party merchant " + targetMerchantId));
        }
        return Future.succeededFuture(new MerchantOperationDecision(
                true, false, "Self-operated merchant operation allowed"));
    }

    @Override
    public Future<AfterSaleWorkflow> resolveAfterSaleWorkflow(MallScope scope, long merchantId, String reasonCode) {
        if (scope == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope", "scope is required"));
        }
        return Future.succeededFuture(new AfterSaleWorkflow(false, 0, true, false));
    }

    @Override
    public Future<AfterSaleWorkflow> resolveAfterSaleWorkflow(MallScope scope, AfterSaleRouteContext context) {
        if (scope == null || context == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope/context is required"));
        }
        return Future.succeededFuture(new AfterSaleWorkflow(false, 0, true, false));
    }
}
