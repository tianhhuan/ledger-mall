package io.ledgermall.core.internal;

import io.ledgermall.core.command.ArbitrateAfterSaleCommand;
import io.ledgermall.core.command.ConfirmReturnReceiptCommand;
import io.ledgermall.core.command.EscalateAfterSaleCommand;
import io.ledgermall.core.command.ReviewAfterSaleCommand;
import io.ledgermall.core.command.SubmitReturnShipmentCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.internal.AfterSaleSupport.ClawbackHoldContext;
import io.ledgermall.core.internal.AfterSaleSupport.Stage1Result;
import io.ledgermall.core.model.AfterSaleActorType;
import io.ledgermall.core.model.AfterSaleDecision;
import io.ledgermall.core.model.AfterSaleDetail;
import io.ledgermall.core.model.AfterSaleStatus;
import io.ledgermall.core.model.AfterSaleType;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.GovernancePolicy.AfterSaleRouteContext;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static io.ledgermall.core.internal.AfterSaleSupport.DEFAULT_CURRENCY;
import static io.ledgermall.core.internal.AfterSaleSupport.normalizeOptional;
import static io.ledgermall.core.internal.MallSql.checked;
import static io.ledgermall.core.internal.MallSql.require;
import static io.ledgermall.core.internal.MallSql.requireNonBlank;

/**
 * Package-private state machine transition coordinator for after-sale buyer actions,
 * merchant review, return receipt confirmation, platform arbitration, and merchant SLA timeout.
 */
final class AfterSaleStateTransitions {

    private static final Set<AfterSaleStatus> CANCELLABLE_STATUSES = EnumSet.of(
            AfterSaleStatus.MERCHANT_REVIEWING,
            AfterSaleStatus.PLATFORM_REVIEWING,
            AfterSaleStatus.MERCHANT_REJECTED,
            AfterSaleStatus.PLATFORM_ARBITRATING,
            AfterSaleStatus.WAIT_BUYER_RETURN);

    private final Pool pool;
    private final MerchantScopePolicy scopePolicy;
    private final SqlMerchantGuard merchantGuard;
    private final GovernancePolicy governancePolicy;
    private final AfterSaleRepository repository;
    private final AfterSaleSupport support;
    private final AfterSaleClawbackHelper clawbackHelper;
    private final AfterSaleRefundExecutor refundExecutor;

    AfterSaleStateTransitions(Pool pool,
                              MerchantScopePolicy scopePolicy,
                              SqlMerchantGuard merchantGuard,
                              GovernancePolicy governancePolicy,
                              AfterSaleRepository repository,
                              AfterSaleSupport support,
                              AfterSaleClawbackHelper clawbackHelper,
                              AfterSaleRefundExecutor refundExecutor) {
        this.pool = pool;
        this.scopePolicy = scopePolicy;
        this.merchantGuard = merchantGuard;
        this.governancePolicy = governancePolicy;
        this.repository = repository;
        this.support = support;
        this.clawbackHelper = clawbackHelper;
        this.refundExecutor = refundExecutor;
    }

    Future<AfterSaleDetail> cancel(MallScope scope, long memberId, String afterSaleNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            return pool.withTransaction(conn -> repository.lockByNo(conn, scope.tenantId(), normalizedNo).compose(as -> {
                if (as == null || as.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                            "After-sale not found: " + normalizedNo));
                }
                if (!CANCELLABLE_STATUSES.contains(as.status())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                            "After-sale cannot be cancelled in status " + as.status()));
                }
                return repository.updateStatus(conn, scope.tenantId(), as.id(), AfterSaleStatus.CANCELLED)
                        .compose(v -> repository.insertLog(
                                conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                as.status(), AfterSaleStatus.CANCELLED, "BUYER_CANCEL",
                                AfterSaleActorType.BUYER, memberId, null))
                        .compose(v -> support.renewAutoConfirmIfNeeded(conn, scope, as))
                        .compose(v -> repository.findById(conn, scope.tenantId(), as.id()))
                        .compose(updated -> support.loadDetail(conn, scope.tenantId(), updated, false));
            }));
        });
    }

    Future<AfterSaleDetail> submitReturnShipment(MallScope scope, long memberId, String afterSaleNo,
                                                 SubmitReturnShipmentCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            require(command != null, "command", "command is required");
            String carrierCode = requireNonBlank(command.returnCarrierCode(), "returnCarrierCode", 32);
            String trackingNo = requireNonBlank(command.returnTrackingNo(), "returnTrackingNo", 64);

            return pool.withTransaction(conn -> repository.lockByNo(conn, scope.tenantId(), normalizedNo).compose(as -> {
                if (as == null || as.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                            "After-sale not found: " + normalizedNo));
                }
                if (as.status() != AfterSaleStatus.WAIT_BUYER_RETURN) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                            "Return shipment cannot be submitted in status " + as.status()));
                }
                return repository.updateReturnShipment(conn, scope.tenantId(), as.id(), carrierCode, trackingNo)
                        .compose(v -> repository.insertLog(
                                conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                as.status(), AfterSaleStatus.BUYER_RETURNED, "BUYER_RETURN_SHIPMENT",
                                AfterSaleActorType.BUYER, memberId, carrierCode + ":" + trackingNo))
                        .compose(v -> repository.findById(conn, scope.tenantId(), as.id()))
                        .compose(updated -> support.loadDetail(conn, scope.tenantId(), updated, false));
            }));
        });
    }

    Future<AfterSaleDetail> escalate(MallScope scope, long memberId, String afterSaleNo,
                                     EscalateAfterSaleCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            String reason = command == null ? null : normalizeOptional(command.reason(), "reason", 500);

            return pool.withTransaction(conn -> repository.lockByNo(conn, scope.tenantId(), normalizedNo).compose(as -> {
                if (as == null || as.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                            "After-sale not found: " + normalizedNo));
                }
                if (as.status() != AfterSaleStatus.MERCHANT_REJECTED) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                            "Only MERCHANT_REJECTED after-sale can be escalated; current status=" + as.status()));
                }
                return governancePolicy.resolveAfterSaleWorkflow(
                                scope, new AfterSaleRouteContext(
                                        as.merchantId(), as.afterSaleType(), as.refundBuyerCents(), true))
                        .compose(wf -> {
                            if (!wf.platformArbitrationAllowed()) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.AFTER_SALE_ARBITRATION_NOT_ALLOWED, "status",
                                        "Platform arbitration is not allowed by governance policy"));
                            }
                            return repository.updateStatus(
                                            conn, scope.tenantId(), as.id(), AfterSaleStatus.PLATFORM_ARBITRATING)
                                    .compose(v -> repository.insertLog(
                                            conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                            as.status(), AfterSaleStatus.PLATFORM_ARBITRATING, "BUYER_ESCALATE",
                                            AfterSaleActorType.BUYER, memberId, reason))
                                    .compose(v -> repository.findById(conn, scope.tenantId(), as.id()))
                                    .compose(updated -> support.loadDetail(conn, scope.tenantId(), updated, false));
                        });
            }));
        });
    }

    Future<AfterSaleDetail> merchantReview(MallScope scope, String afterSaleNo, ReviewAfterSaleCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            require(command != null && command.decision() != null, "decision", "decision is required");
            String remark = normalizeOptional(command.remark(), "remark", 500);
            AfterSaleActorType actorType = scope.isAdminPlatform()
                    ? AfterSaleActorType.PLATFORM : AfterSaleActorType.MERCHANT;

            Future<ClawbackHoldContext> holdCtxFuture = command.decision() == AfterSaleDecision.APPROVE
                    ? clawbackHelper.prepareClawbackHoldContext(scope, normalizedNo)
                    : Future.succeededFuture(new ClawbackHoldContext(null, DEFAULT_CURRENCY, Map.of()));

            // Stage 1 (TX 1): lock merchant (if non-self), validate state, pre-hold clawback if needed, advance to REFUNDING
            return holdCtxFuture.compose(holdCtx -> pool.withTransaction(conn ->
                                    support.lockMerchantIfNeeded(conn, holdCtx.merchantId())
                                            .compose(ignoredLock -> repository.lockByNo(conn, scope.tenantId(), normalizedNo))
                                            .compose(as -> {
                                                if (as == null) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                                                            "After-sale not found: " + normalizedNo));
                                                }
                                                return merchantGuard.assertWriteAllowed(scope, as.merchantId()).compose(ignored -> {
                                                    if (as.status() != AfterSaleStatus.MERCHANT_REVIEWING) {
                                                        return Future.failedFuture(new MallException(
                                                                MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                                                                "Merchant review requires MERCHANT_REVIEWING status; current="
                                                                        + as.status()));
                                                    }
                                                    if (command.decision() == AfterSaleDecision.REJECT) {
                                                        return repository.updateMerchantReview(
                                                                        conn, scope.tenantId(), as.id(),
                                                                        AfterSaleStatus.MERCHANT_REJECTED, null,
                                                                        scope.operatorId(), remark)
                                                                .compose(v -> repository.insertLog(
                                                                        conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                                                        as.status(), AfterSaleStatus.MERCHANT_REJECTED,
                                                                        "MERCHANT_REJECT", actorType, scope.operatorId(),
                                                                        remark))
                                                                .compose(v -> support.publishDecisionOutbox(
                                                                        conn, scope.tenantId(), as, "MERCHANT",
                                                                        "REJECT", AfterSaleStatus.MERCHANT_REJECTED,
                                                                        remark))
                                                                .compose(v -> repository.findById(
                                                                        conn, scope.tenantId(), as.id()))
                                                                .compose(updated -> support.loadDetail(
                                                                        conn, scope.tenantId(), updated, false))
                                                                .map(detail -> new Stage1Result(detail, false));
                                                    }
                                                    if (as.afterSaleType() == AfterSaleType.RETURN_REFUND) {
                                                        return repository.updateMerchantReview(
                                                                        conn, scope.tenantId(), as.id(),
                                                                        AfterSaleStatus.WAIT_BUYER_RETURN, null,
                                                                        scope.operatorId(), remark)
                                                                .compose(v -> repository.insertLog(
                                                                        conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                                                        as.status(), AfterSaleStatus.WAIT_BUYER_RETURN,
                                                                        "MERCHANT_APPROVE", actorType, scope.operatorId(),
                                                                        remark))
                                                                .compose(v -> support.publishDecisionOutbox(
                                                                        conn, scope.tenantId(), as, "MERCHANT",
                                                                        "APPROVE", AfterSaleStatus.WAIT_BUYER_RETURN,
                                                                        remark))
                                                                .compose(v -> repository.findById(
                                                                        conn, scope.tenantId(), as.id()))
                                                                .compose(updated -> support.loadDetail(
                                                                        conn, scope.tenantId(), updated, false))
                                                                .map(detail -> new Stage1Result(detail, false));
                                                    }
                                                    String refundNo = as.refundNo() != null
                                                            ? as.refundNo() : "RF" + as.afterSaleNo();
                                                    return clawbackHelper.reserveMerchantClawbackHoldIfNeeded(
                                                                    conn, scope, as, holdCtx, false)
                                                            .compose(clawback -> repository.updateMerchantReview(
                                                                    conn, scope.tenantId(), as.id(),
                                                                    AfterSaleStatus.REFUNDING, refundNo,
                                                                    scope.operatorId(), remark))
                                                            .compose(v -> repository.insertLog(
                                                                    conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                                                    as.status(), AfterSaleStatus.REFUNDING,
                                                                    "MERCHANT_APPROVE_REFUND", actorType,
                                                                    scope.operatorId(), remark))
                                                            .compose(v -> support.publishDecisionOutbox(
                                                                    conn, scope.tenantId(), as, "MERCHANT",
                                                                    "APPROVE", AfterSaleStatus.REFUNDING, remark))
                                                            .compose(v -> repository.findById(
                                                                    conn, scope.tenantId(), as.id()))
                                                            .compose(updated -> support.loadDetail(
                                                                    conn, scope.tenantId(), updated, false))
                                                            .map(detail -> new Stage1Result(detail, true));
                                                });
                                            }))
                            .recover(cause -> clawbackHelper.enrichInsufficientBalanceAfterRollback(scope, cause)))
                    .compose(stage1 -> stage1.triggerRefund()
                            ? refundExecutor.executeRefundStages2And3(scope, stage1.detail().afterSale().afterSaleNo())
                            : Future.succeededFuture(stage1.detail()));
        });
    }

    Future<AfterSaleDetail> confirmReturnReceipt(MallScope scope, String afterSaleNo,
                                                 ConfirmReturnReceiptCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            Boolean restockOverride = command == null ? null : command.restockOnRefund();
            String remark = command == null ? null : normalizeOptional(command.remark(), "remark", 500);
            AfterSaleActorType actorType = scope.isAdminPlatform()
                    ? AfterSaleActorType.PLATFORM : AfterSaleActorType.MERCHANT;

            // Stage 1 (TX 1): ensureAccounts outside TX, then lock merchant -> after_sale -> hold clawback -> REFUNDING
            return clawbackHelper.prepareClawbackHoldContext(scope, normalizedNo).compose(holdCtx ->
                    pool.withTransaction(conn -> support.lockMerchantIfNeeded(conn, holdCtx.merchantId())
                                    .compose(ignoredLock -> repository.lockByNo(conn, scope.tenantId(), normalizedNo))
                                    .compose(as -> {
                                        if (as == null) {
                                            return Future.failedFuture(new MallException(
                                                    MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                                                    "After-sale not found: " + normalizedNo));
                                        }
                                        return merchantGuard.assertWriteAllowed(scope, as.merchantId()).compose(ignored -> {
                                            if (as.status() == AfterSaleStatus.REFUNDED) {
                                                return support.loadDetail(conn, scope.tenantId(), as, false)
                                                        .map(detail -> new Stage1Result(detail, false));
                                            }
                                            if (as.status() != AfterSaleStatus.BUYER_RETURNED) {
                                                return Future.failedFuture(new MallException(
                                                        MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                                                        "Confirm return receipt requires BUYER_RETURNED status; current="
                                                                + as.status()));
                                            }
                                            boolean effectiveRestock = restockOverride != null
                                                    ? restockOverride : as.restockOnRefund();
                                            String refundNo = as.refundNo() != null
                                                    ? as.refundNo() : "RF" + as.afterSaleNo();
                                            return clawbackHelper.reserveMerchantClawbackHoldIfNeeded(
                                                            conn, scope, as, holdCtx, false)
                                                    .compose(clawback -> repository.markRefundingOnReceipt(
                                                            conn, scope.tenantId(), as.id(), refundNo, effectiveRestock))
                                                    .compose(v -> repository.insertLog(
                                                            conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                                            as.status(), AfterSaleStatus.REFUNDING,
                                                            "CONFIRM_RETURN_RECEIPT", actorType,
                                                            scope.operatorId(), remark))
                                                    .compose(v -> repository.findById(conn, scope.tenantId(), as.id()))
                                                    .compose(updated -> support.loadDetail(
                                                            conn, scope.tenantId(), updated, false))
                                                    .map(detail -> new Stage1Result(detail, true));
                                        });
                                    }))
                            .recover(cause -> clawbackHelper.enrichInsufficientBalanceAfterRollback(scope, cause)))
                    .compose(stage1 -> stage1.triggerRefund()
                            ? refundExecutor.executeRefundStages2And3(scope, stage1.detail().afterSale().afterSaleNo())
                            : Future.succeededFuture(stage1.detail()));
        });
    }

    Future<AfterSaleDetail> arbitrate(MallScope scope, String afterSaleNo, ArbitrateAfterSaleCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            require(command != null && command.decision() != null, "decision", "decision is required");
            String remark = normalizeOptional(command.remark(), "remark", 500);
            if (!scope.isAdminPlatform()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.MERCHANT_SCOPE_DENIED, "scope",
                        "Only platform admin can arbitrate after-sales"));
            }

            Future<ClawbackHoldContext> holdCtxFuture = command.decision() == AfterSaleDecision.APPROVE
                    ? clawbackHelper.prepareClawbackHoldContext(scope, normalizedNo)
                    : Future.succeededFuture(new ClawbackHoldContext(null, DEFAULT_CURRENCY, Map.of()));

            return scopePolicy.resolveScope(scope).compose(resolved ->
                    holdCtxFuture.compose(holdCtx ->
                            pool.withTransaction(conn -> support.lockMerchantIfNeeded(conn, holdCtx.merchantId())
                                            .compose(ignoredLock -> repository.lockByNo(conn, scope.tenantId(), normalizedNo))
                                            .compose(as -> {
                                                if (as == null) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                                                            "After-sale not found: " + normalizedNo));
                                                }
                                                if (!resolved.platformGlobalRead()
                                                        && !Objects.equals(resolved.scopedMerchantId(), as.merchantId())) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.MERCHANT_SCOPE_DENIED, "afterSaleNo",
                                                            "Platform scope cannot arbitrate merchant "
                                                                    + as.merchantId()));
                                                }
                                                if (as.status() != AfterSaleStatus.PLATFORM_REVIEWING
                                                        && as.status() != AfterSaleStatus.PLATFORM_ARBITRATING) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                                                            "Arbitration requires PLATFORM_REVIEWING or "
                                                                    + "PLATFORM_ARBITRATING; current=" + as.status()));
                                                }
                                                if (command.decision() == AfterSaleDecision.REJECT) {
                                                    return repository.updateArbitration(
                                                                    conn, scope.tenantId(), as.id(),
                                                                    AfterSaleStatus.CLOSED_REJECTED, null,
                                                                    scope.operatorId(), remark, 0L, 0L, false)
                                                            .compose(v -> repository.insertLog(
                                                                    conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                                                    as.status(), AfterSaleStatus.CLOSED_REJECTED,
                                                                    "PLATFORM_REJECT", AfterSaleActorType.PLATFORM,
                                                                    scope.operatorId(), remark))
                                                            .compose(v -> support.publishDecisionOutbox(
                                                                    conn, scope.tenantId(), as, "PLATFORM",
                                                                    "REJECT", AfterSaleStatus.CLOSED_REJECTED, remark))
                                                            .compose(v -> support.renewAutoConfirmIfNeeded(conn, scope, as))
                                                            .compose(v -> repository.findById(
                                                                    conn, scope.tenantId(), as.id()))
                                                            .compose(updated -> support.loadDetail(
                                                                    conn, scope.tenantId(), updated, false))
                                                            .map(detail -> new Stage1Result(detail, false));
                                                }
                                                if (as.afterSaleType() == AfterSaleType.RETURN_REFUND) {
                                                    return repository.updateArbitration(
                                                                    conn, scope.tenantId(), as.id(),
                                                                    AfterSaleStatus.WAIT_BUYER_RETURN, null,
                                                                    scope.operatorId(), remark, 0L, 0L, false)
                                                            .compose(v -> repository.insertLog(
                                                                    conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                                                    as.status(), AfterSaleStatus.WAIT_BUYER_RETURN,
                                                                    "PLATFORM_APPROVE", AfterSaleActorType.PLATFORM,
                                                                    scope.operatorId(), remark))
                                                            .compose(v -> support.publishDecisionOutbox(
                                                                    conn, scope.tenantId(), as, "PLATFORM",
                                                                    "APPROVE", AfterSaleStatus.WAIT_BUYER_RETURN,
                                                                    remark))
                                                            .compose(v -> repository.findById(
                                                                    conn, scope.tenantId(), as.id()))
                                                            .compose(updated -> support.loadDetail(
                                                                    conn, scope.tenantId(), updated, false))
                                                            .map(detail -> new Stage1Result(detail, false));
                                                }
                                                String refundNo = as.refundNo() != null
                                                        ? as.refundNo() : "RF" + as.afterSaleNo();
                                                return clawbackHelper.reserveMerchantClawbackHoldIfNeeded(
                                                                conn, scope, as, holdCtx, true)
                                                        .compose(split -> repository.updateArbitration(
                                                                conn, scope.tenantId(), as.id(),
                                                                AfterSaleStatus.REFUNDING, refundNo,
                                                                scope.operatorId(), remark,
                                                                split.payableDeductCents(),
                                                                split.receivableAdvanceCents(),
                                                                split.receivableAdvanceFlag()))
                                                        .compose(v -> repository.insertLog(
                                                                conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                                                as.status(), AfterSaleStatus.REFUNDING,
                                                                "PLATFORM_APPROVE_REFUND", AfterSaleActorType.PLATFORM,
                                                                scope.operatorId(), remark))
                                                        .compose(v -> support.publishDecisionOutbox(
                                                                conn, scope.tenantId(), as, "PLATFORM",
                                                                "APPROVE", AfterSaleStatus.REFUNDING, remark))
                                                        .compose(v -> repository.findById(
                                                                conn, scope.tenantId(), as.id()))
                                                        .compose(updated -> support.loadDetail(
                                                                conn, scope.tenantId(), updated, false))
                                                        .map(detail -> new Stage1Result(detail, true));
                                            }))
                                    .recover(cause -> clawbackHelper.enrichInsufficientBalanceAfterRollback(scope, cause))
                                    .compose(stage1 -> stage1.triggerRefund()
                                            ? refundExecutor.executeRefundStages2And3(
                                                    scope, stage1.detail().afterSale().afterSaleNo())
                                            : Future.succeededFuture(stage1.detail()))));
        });
    }

    Future<Void> handleMerchantTimeout(MallScope scope, String afterSaleNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            return pool.withTransaction(conn -> repository.lockByNo(conn, scope.tenantId(), normalizedNo).compose(as -> {
                if (as == null || as.status() != AfterSaleStatus.MERCHANT_REVIEWING) {
                    return Future.succeededFuture();
                }
                return repository.updateStatus(
                                conn, scope.tenantId(), as.id(), AfterSaleStatus.PLATFORM_ARBITRATING)
                        .compose(v -> repository.insertLog(
                                conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                AfterSaleStatus.MERCHANT_REVIEWING, AfterSaleStatus.PLATFORM_ARBITRATING,
                                "MERCHANT_TIMEOUT_ESCALATED", AfterSaleActorType.SYSTEM, null,
                                "Merchant review SLA elapsed"));
            }));
        });
    }
}
