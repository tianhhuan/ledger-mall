package io.ledgermall.core.spi;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AfterSaleType;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import java.util.Objects;

/**
 * SPI governing product publishing governance, merchant operation controls, and after-sale workflow.
 */
public interface GovernancePolicy {
    Future<ProductPublishEvaluation> evaluateProductPublish(MallScope scope, ProductPublishContext context);

    Future<MerchantOperationDecision> evaluateMerchantOperation(MallScope scope, long targetMerchantId,
                                                                MerchantOperationType operationType);

    Future<AfterSaleWorkflow> resolveAfterSaleWorkflow(MallScope scope, long merchantId, String reasonCode);

    default Future<AfterSaleWorkflow> resolveAfterSaleWorkflow(MallScope scope, AfterSaleRouteContext context) {
        if (context == null) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "context", "context is required"));
        }
        return resolveAfterSaleWorkflow(scope, context.merchantId(), context.afterSaleType().name());
    }

    enum PublishDecision {
        AUTO_APPROVED,
        REQUIRE_AUDIT,
        REJECTED
    }

    enum MerchantOperationType {
        CREATE_PRODUCT,
        UPDATE_PRODUCT,
        PUBLISH_PRODUCT,
        SUBMIT_SETTLEMENT,
        WITHDRAW_SETTLEMENT,
        HANDLE_AFTER_SALE,
        MANAGE_PROMO,
        ACCEPT_ORDER
    }

    record ProductPublishContext(long merchantId, String categoryCode, String itemType, long priceCents) {
        public ProductPublishContext {
            if (merchantId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
            }
            if (categoryCode == null || categoryCode.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "categoryCode", "categoryCode is required");
            }
            if (itemType == null || itemType.isBlank()) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "itemType", "itemType is required");
            }
            if (priceCents < 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "priceCents", "priceCents must be >= 0");
            }
        }
    }

    record ProductPublishEvaluation(PublishDecision decision, String reason) {
        public ProductPublishEvaluation {
            Objects.requireNonNull(decision, "decision");
            Objects.requireNonNull(reason, "reason");
        }
    }

    record MerchantOperationDecision(boolean allowed, boolean requiresPlatformReview, String reason) {
        public MerchantOperationDecision {
            Objects.requireNonNull(reason, "reason");
        }
    }

    record AfterSaleRouteContext(long merchantId, AfterSaleType afterSaleType,
                                 long refundAmountCents, boolean disputed) {
        public AfterSaleRouteContext {
            if (merchantId <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
            }
            Objects.requireNonNull(afterSaleType, "afterSaleType");
            if (refundAmountCents < 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "refundAmountCents",
                        "refundAmountCents must be >= 0");
            }
        }
    }

    record AfterSaleWorkflow(boolean merchantFirstReview, int merchantSlaHours,
                                    boolean platformArbitrationAllowed, boolean autoRefundOnTimeout) {
        public AfterSaleWorkflow {
            if (merchantSlaHours < 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantSlaHours",
                        "merchantSlaHours must be >= 0");
            }
        }
    }
}
