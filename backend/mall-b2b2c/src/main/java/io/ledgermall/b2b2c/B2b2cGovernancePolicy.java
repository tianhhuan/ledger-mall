package io.ledgermall.b2b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.GovernancePolicy;
import io.vertx.core.Future;

/**
 * B2B2C governance policy: requires platform audit for third-party product publishing, enforces merchant
 * ownership on merchant operations, and routes after-sales through merchant review with platform arbitration.
 */
public final class B2b2cGovernancePolicy implements GovernancePolicy {
    private static final int DEFAULT_MERCHANT_SLA_HOURS = 48;

    @Override
    public Future<ProductPublishEvaluation> evaluateProductPublish(MallScope scope, ProductPublishContext context) {
        if (scope == null || context == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope and context are required"));
        }
        return Future.succeededFuture(new ProductPublishEvaluation(
                PublishDecision.REQUIRE_AUDIT,
                "B2B2C third-party marketplace listings require platform audit"));
    }

    @Override
    public Future<MerchantOperationDecision> evaluateMerchantOperation(MallScope scope, long targetMerchantId,
                                                                       MerchantOperationType operationType) {
        if (scope == null || operationType == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope and operationType are required"));
        }
        if (targetMerchantId <= 0) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "targetMerchantId",
                    "targetMerchantId must be positive"));
        }
        if (!scope.isAdminPlatform() && scope.channel() == MallChannel.MERCHANT_PORTAL
                && (scope.merchantId() == null || scope.merchantId() != targetMerchantId)) {
            return Future.failedFuture(new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED,
                    "Cross-merchant operation rejected for merchant " + scope.merchantId()));
        }
        boolean requiresReview = !scope.isAdminPlatform() && (operationType == MerchantOperationType.CREATE_PRODUCT
                || operationType == MerchantOperationType.UPDATE_PRODUCT
                || operationType == MerchantOperationType.PUBLISH_PRODUCT
                || operationType == MerchantOperationType.SUBMIT_SETTLEMENT);
        return Future.succeededFuture(new MerchantOperationDecision(
                true,
                requiresReview,
                requiresReview ? "Merchant operation requires platform review" : "Merchant operation permitted"));
    }

    @Override
    public Future<AfterSaleWorkflow> resolveAfterSaleWorkflow(MallScope scope, long merchantId, String reasonCode) {
        if (scope == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope", "scope is required"));
        }
        if (merchantId <= 0) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId",
                    "merchantId must be positive"));
        }
        return Future.succeededFuture(new AfterSaleWorkflow(true, DEFAULT_MERCHANT_SLA_HOURS, true, true));
    }
}
