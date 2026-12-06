package io.ledgermall.b2b2c;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.GovernancePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.Objects;

/**
 * B2B2C governance policy: requires platform audit for third-party product publishing, enforces merchant
 * ownership and live merchant active status on merchant operations, and routes after-sales through
 * merchant review with platform arbitration.
 */
public final class B2b2cGovernancePolicy implements GovernancePolicy {
    private static final int DEFAULT_MERCHANT_SLA_HOURS = 48;

    private final Pool pool;

    public B2b2cGovernancePolicy() {
        this.pool = null;
    }

    public B2b2cGovernancePolicy(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    @Override
    public Future<ProductPublishEvaluation> evaluateProductPublish(MallScope scope, ProductPublishContext context) {
        if (scope == null || context == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope and context are required"));
        }
        if (pool == null) {
            return Future.succeededFuture(new ProductPublishEvaluation(
                    PublishDecision.REQUIRE_AUDIT,
                    "B2B2C third-party marketplace listings require platform audit"));
        }
        return B2b2cSql.first(pool, """
                        SELECT product_audit_exempt
                        FROM mall_merchant_profile
                        WHERE tenant_id = ? AND merchant_id = ?
                        """, scope.tenantId(), context.merchantId())
                .map(row -> {
                    boolean exempt = row != null && row.getInteger("product_audit_exempt") != null
                            && row.getInteger("product_audit_exempt") != 0;
                    if (exempt) {
                        return new ProductPublishEvaluation(
                                PublishDecision.AUTO_APPROVED,
                                "Merchant has product_audit_exempt enabled");
                    }
                    return new ProductPublishEvaluation(
                            PublishDecision.REQUIRE_AUDIT,
                            "B2B2C third-party marketplace listings require platform audit");
                });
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
        boolean checkLiveStatus = pool != null && (operationType == MerchantOperationType.PUBLISH_PRODUCT
                || operationType == MerchantOperationType.ACCEPT_ORDER
                || operationType == MerchantOperationType.WITHDRAW_SETTLEMENT);
        if (!checkLiveStatus) {
            return Future.succeededFuture(new MerchantOperationDecision(
                    true,
                    requiresReview,
                    requiresReview ? "Merchant operation requires platform review" : "Merchant operation permitted"));
        }
        return B2b2cSql.first(pool, """
                        SELECT m.status AS merchant_status, p.operate_status AS profile_status
                        FROM mall_merchant m
                        LEFT JOIN mall_merchant_profile p ON p.tenant_id = m.tenant_id AND p.merchant_id = m.id
                        WHERE m.tenant_id = ? AND m.id = ?
                        """, scope.tenantId(), targetMerchantId)
                .map(row -> {
                    if (row == null) {
                        return new MerchantOperationDecision(false, false, "MERCHANT_FROZEN");
                    }
                    String merchantStatus = row.getString("merchant_status");
                    String profileStatus = row.getString("profile_status");
                    boolean merchantInactive = !"ACTIVE".equals(merchantStatus);
                    boolean profileInactive = profileStatus != null && !"ACTIVE".equals(profileStatus);
                    if (merchantInactive || profileInactive) {
                        return new MerchantOperationDecision(false, false, "MERCHANT_FROZEN");
                    }
                    return new MerchantOperationDecision(
                            true,
                            requiresReview,
                            requiresReview ? "Merchant operation requires platform review"
                                    : "Merchant operation permitted");
                });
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

    @Override
    public Future<AfterSaleWorkflow> resolveAfterSaleWorkflow(MallScope scope, AfterSaleRouteContext context) {
        if (scope == null || context == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope/context is required"));
        }
        return Future.succeededFuture(new AfterSaleWorkflow(true, DEFAULT_MERCHANT_SLA_HOURS, true, true));
    }
}
