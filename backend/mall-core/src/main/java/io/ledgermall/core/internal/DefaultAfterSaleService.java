package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.ApplyAfterSaleCommand;
import io.ledgermall.core.command.ApplyAfterSaleItemInput;
import io.ledgermall.core.command.ArbitrateAfterSaleCommand;
import io.ledgermall.core.command.ConfirmReturnReceiptCommand;
import io.ledgermall.core.command.EscalateAfterSaleCommand;
import io.ledgermall.core.command.ListAfterSalesQuery;
import io.ledgermall.core.command.RestockInventoryCommand;
import io.ledgermall.core.command.RestockInventoryLine;
import io.ledgermall.core.command.ReviewAfterSaleCommand;
import io.ledgermall.core.command.SubmitReturnShipmentCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.AfterSaleActorType;
import io.ledgermall.core.model.AfterSaleDecision;
import io.ledgermall.core.model.AfterSaleDetail;
import io.ledgermall.core.model.AfterSaleItem;
import io.ledgermall.core.model.AfterSaleStatus;
import io.ledgermall.core.model.AfterSaleType;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.service.AfterSaleRefundCalculator;
import io.ledgermall.core.service.AfterSaleRefundCalculator.LineRefundAmounts;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.GovernancePolicy.AfterSaleRouteContext;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.OrderLifecycleHook;
import io.ledgermall.core.spi.OrderLifecycleHook.AfterSaleRefundEvent;
import io.ledgermall.core.spi.PaymentGateway;
import io.ledgermall.core.spi.PaymentGateway.GatewayRefundRequest;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
import io.ledgermall.core.spi.SettlementStrategy;
import io.ledgermall.core.spi.SettlementStrategy.SettlementEventType;
import io.ledgermall.core.spi.SettlementStrategy.SettlementLeg;
import io.ledgermall.core.spi.SettlementStrategy.SettlementPlan;
import io.ledgermall.core.spi.SettlementStrategy.SettlementRequest;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultAfterSaleService implements AfterSaleService {
    private static final Set<AfterSaleStatus> CANCELLABLE_STATUSES = EnumSet.of(
            AfterSaleStatus.MERCHANT_REVIEWING,
            AfterSaleStatus.PLATFORM_REVIEWING,
            AfterSaleStatus.MERCHANT_REJECTED,
            AfterSaleStatus.PLATFORM_ARBITRATING,
            AfterSaleStatus.WAIT_BUYER_RETURN);

    private final Pool pool;
    private final InventoryService inventoryService;
    private final MerchantScopePolicy scopePolicy;
    private final SqlMerchantGuard merchantGuard;
    private final GovernancePolicy governancePolicy;
    private final SettlementStrategy settlementStrategy;
    private final PaymentGatewayRegistry paymentGatewayRegistry;
    private final MallLedgerPort ledgerPort;
    private final MallOutboxPort outboxPort;
    private final BizIdGenerator idGenerator;
    private final long merchantTimeoutOverrideSeconds;
    private final OrderLifecycleHook lifecycleHook;
    private final long autoConfirmSeconds;
    private final OrderRepository orderRepository = new OrderRepository();
    private final AfterSaleRepository repository = new AfterSaleRepository();

    public DefaultAfterSaleService(Pool pool,
                                   InventoryService inventoryService,
                                   MerchantScopePolicy scopePolicy,
                                   GovernancePolicy governancePolicy,
                                   SettlementStrategy settlementStrategy,
                                   PaymentGatewayRegistry paymentGatewayRegistry,
                                   MallLedgerPort ledgerPort,
                                   MallOutboxPort outboxPort,
                                   BizIdGenerator idGenerator,
                                   long merchantTimeoutOverrideSeconds) {
        this(pool, inventoryService, scopePolicy, governancePolicy, settlementStrategy,
                paymentGatewayRegistry, ledgerPort, outboxPort, idGenerator,
                merchantTimeoutOverrideSeconds, OrderLifecycleHook.NOOP,
                DefaultShipmentService.DEFAULT_AUTO_CONFIRM_SECONDS);
    }

    public DefaultAfterSaleService(Pool pool,
                                   InventoryService inventoryService,
                                   MerchantScopePolicy scopePolicy,
                                   GovernancePolicy governancePolicy,
                                   SettlementStrategy settlementStrategy,
                                   PaymentGatewayRegistry paymentGatewayRegistry,
                                   MallLedgerPort ledgerPort,
                                   MallOutboxPort outboxPort,
                                   BizIdGenerator idGenerator,
                                   long merchantTimeoutOverrideSeconds,
                                   OrderLifecycleHook lifecycleHook,
                                   long autoConfirmSeconds) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.inventoryService = Objects.requireNonNull(inventoryService, "inventoryService");
        this.scopePolicy = Objects.requireNonNull(scopePolicy, "scopePolicy");
        this.merchantGuard = new SqlMerchantGuard(scopePolicy);
        this.governancePolicy = Objects.requireNonNull(governancePolicy, "governancePolicy");
        this.settlementStrategy = Objects.requireNonNull(settlementStrategy, "settlementStrategy");
        this.paymentGatewayRegistry = Objects.requireNonNull(paymentGatewayRegistry, "paymentGatewayRegistry");
        this.ledgerPort = Objects.requireNonNull(ledgerPort, "ledgerPort");
        this.outboxPort = Objects.requireNonNull(outboxPort, "outboxPort");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
        this.merchantTimeoutOverrideSeconds = Math.max(0L, merchantTimeoutOverrideSeconds);
        this.lifecycleHook = lifecycleHook == null ? OrderLifecycleHook.NOOP : lifecycleHook;
        this.autoConfirmSeconds = autoConfirmSeconds > 0L
                ? autoConfirmSeconds : DefaultShipmentService.DEFAULT_AUTO_CONFIRM_SECONDS;
    }

    @Override
    public Future<AfterSaleDetail> apply(MallScope scope, long memberId, ApplyAfterSaleCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(command != null, "command", "command is required");
            String idempotencyKey = requireNonBlank(command.idempotencyKey(), "idempotencyKey", 128);
            String orderNo = requireNonBlank(command.orderNo(), "orderNo", 64);
            require(command.afterSaleType() != null, "afterSaleType", "afterSaleType is required");
            String reasonCode = requireNonBlank(command.reasonCode(), "reasonCode", 64);
            String description = normalizeOptional(command.description(), "description", 500);
            require(command.refundShippingCents() >= 0, "refundShippingCents",
                    "refundShippingCents must be >= 0");
            boolean restockOnRefund = command.restockOnRefund() == null || command.restockOnRefund();
            List<ApplyAfterSaleItemInput> sortedInputs = validateAndSortApplyItems(command.items());

            String afterSaleNo = idGenerator.nextId("AS");
            return pool.withTransaction(conn ->
                    // Lock order 1: mall_order FOR UPDATE
                    orderRepository.lockOrderByNo(conn, scope.tenantId(), orderNo).compose(order -> {
                        if (order == null || order.memberId() != memberId) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + orderNo));
                        }
                        if (order.status() != OrderStatus.PAID
                                && order.status() != OrderStatus.PARTIALLY_SHIPPED
                                && order.status() != OrderStatus.SHIPPED
                                && order.status() != OrderStatus.COMPLETED) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_STATE_CONFLICT, "status",
                                    "After-sale cannot be applied in order status " + order.status()));
                        }
                        // Lock order 2: mall_order_item ORDER BY id ASC FOR UPDATE
                        return orderRepository.lockItemsByOrderId(conn, scope.tenantId(), order.id())
                                .compose(orderItems -> repository.findNonRejectedByOrderId(
                                                conn, scope.tenantId(), order.id())
                                        .compose(existingAsList -> {
                                            List<Long> existingAsIds = existingAsList.stream()
                                                    .map(AfterSale::id).toList();
                                            return repository.findItemsByAfterSaleIds(
                                                            conn, scope.tenantId(), existingAsIds)
                                                    .compose(existingAsItems -> executeApplyInsideTx(
                                                            conn, scope, memberId, afterSaleNo, idempotencyKey,
                                                            command.afterSaleType(), reasonCode, description,
                                                            command.refundShippingCents(), restockOnRefund,
                                                            sortedInputs, order, orderItems,
                                                            existingAsList, existingAsItems));
                                        }));
                    }))
                    .recover(cause -> {
                        if (cause instanceof DuplicateAfterSaleIdemSignal) {
                            // Constraint 3: ROLLBACK first, then fresh read-only query
                            return replayAfterRollback(scope.tenantId(), memberId, idempotencyKey);
                        }
                        return Future.failedFuture(cause);
                    });
        });
    }

    private Future<AfterSaleDetail> executeApplyInsideTx(
            io.vertx.sqlclient.SqlConnection conn, MallScope scope, long memberId,
            String afterSaleNo, String idempotencyKey, AfterSaleType afterSaleType,
            String reasonCode, String description, long reqShippingCents, boolean restockOnRefund,
            List<ApplyAfterSaleItemInput> sortedInputs, MallOrder order, List<OrderItem> orderItems,
            List<AfterSale> existingAsList, List<AfterSaleItem> existingAsItems) {
        var orderItemsById = new LinkedHashMap<Long, OrderItem>(orderItems.size());
        for (OrderItem item : orderItems) {
            orderItemsById.put(item.id(), item);
        }

        var asById = new LinkedHashMap<Long, AfterSale>(existingAsList.size());
        long inFlightShipping = 0L;
        for (AfterSale as : existingAsList) {
            asById.put(as.id(), as);
            if (as.status() != AfterSaleStatus.REFUNDED) {
                inFlightShipping = Math.addExact(inFlightShipping, as.refundShippingCents());
            }
        }
        long priorShipping = Math.addExact(order.shippingRefundedCents(), inFlightShipping);
        if (Math.addExact(priorShipping, reqShippingCents) > order.shippingAmountCents()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.AFTER_SALE_EXCEEDS_REFUNDABLE, "refundShippingCents",
                    "Requested shipping refund exceeds refundable shipping amount"));
        }

        var inFlightQtyByItem = new LinkedHashMap<Long, Integer>();
        var inFlightBuyerByItem = new LinkedHashMap<Long, Long>();
        var inFlightPlatPromoByItem = new LinkedHashMap<Long, Long>();
        var inFlightMchPromoByItem = new LinkedHashMap<Long, Long>();
        var totalReturnQtyByItem = new LinkedHashMap<Long, Integer>();

        for (AfterSaleItem asi : existingAsItems) {
            AfterSale parent = asById.get(asi.afterSaleId());
            if (parent == null) {
                continue;
            }
            if (parent.afterSaleType() == AfterSaleType.RETURN_REFUND) {
                totalReturnQtyByItem.merge(asi.orderItemId(), asi.quantity(), Integer::sum);
            }
            if (parent.status() != AfterSaleStatus.REFUNDED) {
                inFlightQtyByItem.merge(asi.orderItemId(), asi.quantity(), Integer::sum);
                inFlightBuyerByItem.merge(asi.orderItemId(), asi.refundBuyerCents(), Math::addExact);
                inFlightPlatPromoByItem.merge(asi.orderItemId(), asi.refundPlatformPromoCents(), Math::addExact);
                inFlightMchPromoByItem.merge(asi.orderItemId(), asi.refundMerchantPromoCents(), Math::addExact);
            }
        }

        var computedLines = new ArrayList<ComputedApplyLine>(sortedInputs.size());
        long refundGoodsCents = 0L;
        long refundPlatformPromoCents = 0L;
        long refundMerchantPromoCents = 0L;

        for (ApplyAfterSaleItemInput input : sortedInputs) {
            OrderItem oi = orderItemsById.get(input.orderItemId());
            if (oi == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "orderItemId",
                        "Order item does not belong to order: " + input.orderItemId()));
            }
            int reqQty = input.quantity();
            int priorQty = oi.refundedQty() + inFlightQtyByItem.getOrDefault(oi.id(), 0);
            if (priorQty + reqQty > oi.quantity()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.AFTER_SALE_EXCEEDS_REFUNDABLE, "quantity",
                        "Requested quantity exceeds refundable quantity for orderItem " + oi.id()));
            }
            if (afterSaleType == AfterSaleType.RETURN_REFUND) {
                if (oi.itemType() != ItemType.PHYSICAL) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_STATE_CONFLICT, "afterSaleType",
                            "RETURN_REFUND is only supported for physical items"));
                }
                int alreadyReturnedOrInFlight = totalReturnQtyByItem.getOrDefault(oi.id(), 0);
                if (alreadyReturnedOrInFlight + reqQty > oi.shippedQty()) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_EXCEEDS_REFUNDABLE, "quantity",
                            "RETURN_REFUND quantity exceeds shipped quantity for orderItem " + oi.id()));
                }
            }

            long priorBuyer = Math.addExact(oi.refundedAmountCents(),
                    inFlightBuyerByItem.getOrDefault(oi.id(), 0L));
            long priorPlatPromo = Math.addExact(oi.refundedPlatformDiscountCents(),
                    inFlightPlatPromoByItem.getOrDefault(oi.id(), 0L));
            long priorMchPromo = Math.addExact(oi.refundedMerchantDiscountCents(),
                    inFlightMchPromoByItem.getOrDefault(oi.id(), 0L));

            LineRefundAmounts amounts = AfterSaleRefundCalculator.allocateLine(
                    oi.payableAmountCents(), oi.platformDiscountCents(), oi.merchantDiscountCents(),
                    oi.quantity(), priorQty, reqQty, priorBuyer, priorPlatPromo, priorMchPromo);
            long lineRefundBuyer = amounts.refundBuyerCents();
            long lineRefundPlatPromo = amounts.refundPlatformPromoCents();
            long lineRefundMchPromo = amounts.refundMerchantPromoCents();

            refundGoodsCents = Math.addExact(refundGoodsCents, lineRefundBuyer);
            refundPlatformPromoCents = Math.addExact(refundPlatformPromoCents, lineRefundPlatPromo);
            refundMerchantPromoCents = Math.addExact(refundMerchantPromoCents, lineRefundMchPromo);
            computedLines.add(new ComputedApplyLine(
                    oi, reqQty, lineRefundBuyer, lineRefundPlatPromo, lineRefundMchPromo));
        }

        long refundBuyerCents = Math.addExact(refundGoodsCents, reqShippingCents);
        long finalRefundGoods = refundGoodsCents;
        long finalRefundPlatPromo = refundPlatformPromoCents;
        long finalRefundMchPromo = refundMerchantPromoCents;
        boolean settledSnapshot = order.status() == OrderStatus.COMPLETED;

        return governancePolicy.resolveAfterSaleWorkflow(
                        scope, new AfterSaleRouteContext(order.merchantId(), afterSaleType, refundBuyerCents, false))
                .compose(workflow -> {
                    AfterSaleStatus initialStatus = workflow.merchantFirstReview()
                            ? AfterSaleStatus.MERCHANT_REVIEWING
                            : AfterSaleStatus.PLATFORM_REVIEWING;
                    Instant deadline = null;
                    if (workflow.merchantFirstReview()) {
                        long timeoutSec = merchantTimeoutOverrideSeconds > 0L
                                ? merchantTimeoutOverrideSeconds
                                : workflow.merchantSlaHours() * 3600L;
                        deadline = Instant.now().plusSeconds(Math.max(1L, timeoutSec));
                    }
                    final Instant merchantDeadlineAt = deadline;

                    return repository.insertAfterSale(
                                    conn, scope.tenantId(), afterSaleNo, idempotencyKey, order.id(),
                                    order.orderNo(), order.payOrderNo(), memberId, order.merchantId(),
                                    afterSaleType, initialStatus, reasonCode, description,
                                    settledSnapshot, finalRefundGoods, reqShippingCents, refundBuyerCents,
                                    finalRefundPlatPromo, finalRefundMchPromo, restockOnRefund,
                                    merchantDeadlineAt)
                            .recover(cause -> {
                                if (duplicateConstraint(cause, "uk_mall_after_sale_idem")) {
                                    return Future.failedFuture(new DuplicateAfterSaleIdemSignal());
                                }
                                return Future.failedFuture(cause);
                            })
                            .compose(afterSale -> {
                                Future<Void> itemChain = Future.succeededFuture();
                                for (ComputedApplyLine line : computedLines) {
                                    itemChain = itemChain.compose(v -> repository.insertAfterSaleItem(
                                            conn, scope.tenantId(), afterSale.id(), afterSaleNo,
                                            order.id(), line.orderItem().id(), line.orderItem().skuId(),
                                            line.quantity(), line.refundBuyerCents(),
                                            line.refundPlatformPromoCents(),
                                            line.refundMerchantPromoCents()).mapEmpty());
                                }
                                return itemChain
                                        .compose(v -> repository.insertLog(
                                                conn, scope.tenantId(), afterSale.id(), afterSaleNo,
                                                null, initialStatus, "APPLY",
                                                AfterSaleActorType.BUYER, memberId, description))
                                        .compose(v -> {
                                            if (initialStatus != AfterSaleStatus.MERCHANT_REVIEWING) {
                                                return Future.succeededFuture();
                                            }
                                            String payloadJson = new JsonObject()
                                                    .put("tenantId", scope.tenantId())
                                                    .put("afterSaleNo", afterSaleNo)
                                                    .encode();
                                            return outboxPort.publish(
                                                    conn, TOPIC_MERCHANT_TIMEOUT,
                                                    "AS_MERCHANT_TIMEOUT:" + afterSaleNo,
                                                    payloadJson, merchantDeadlineAt).mapEmpty();
                                        })
                                        .compose(v -> loadDetail(conn, scope.tenantId(), afterSale, false));
                            });
                });
    }

    @Override
    public Future<PageResult<AfterSale>> listMemberAfterSales(MallScope scope, long memberId,
                                                              ListAfterSalesQuery query) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            validateQuery(query);
            return repository.listMemberAfterSales(pool, scope.tenantId(), memberId, query);
        });
    }

    @Override
    public Future<AfterSaleDetail> getMemberAfterSale(MallScope scope, long memberId, String afterSaleNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            return repository.findByNo(pool, scope.tenantId(), normalizedNo).compose(as -> {
                if (as == null || as.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                            "After-sale not found: " + normalizedNo));
                }
                return loadDetail(pool, scope.tenantId(), as, false);
            });
        });
    }

    @Override
    public Future<AfterSaleDetail> cancel(MallScope scope, long memberId, String afterSaleNo) {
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
                        .compose(v -> renewAutoConfirmIfNeeded(conn, scope, as))
                        .compose(v -> repository.findById(conn, scope.tenantId(), as.id()))
                        .compose(updated -> loadDetail(conn, scope.tenantId(), updated, false));
            }));
        });
    }

    @Override
    public Future<AfterSaleDetail> submitReturnShipment(MallScope scope, long memberId, String afterSaleNo,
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
                        .compose(updated -> loadDetail(conn, scope.tenantId(), updated, false));
            }));
        });
    }

    @Override
    public Future<AfterSaleDetail> escalate(MallScope scope, long memberId, String afterSaleNo,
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
                                    .compose(updated -> loadDetail(conn, scope.tenantId(), updated, false));
                        });
            }));
        });
    }

    @Override
    public Future<PageResult<AfterSale>> listAdminAfterSales(MallScope scope, ListAfterSalesQuery query) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            validateQuery(query);
            return merchantGuard.requireReadScope(scope).compose(resolved -> {
                if (query.merchantId() != null && !resolved.platformGlobalRead()
                        && !Objects.equals(resolved.scopedMerchantId(), query.merchantId())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                            "Cannot query after-sales of another merchant"));
                }
                return merchantGuard.merchantFilter(scope, "merchant_id")
                        .compose(filter -> repository.listAdminAfterSales(pool, scope.tenantId(), filter, query));
            });
        });
    }

    @Override
    public Future<AfterSaleDetail> getAdminAfterSale(MallScope scope, String afterSaleNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            return merchantGuard.requireReadScope(scope).compose(resolved ->
                    repository.findByNo(pool, scope.tenantId(), normalizedNo).compose(as -> {
                        if (as == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                                    "After-sale not found: " + normalizedNo));
                        }
                        if (!resolved.platformGlobalRead()
                                && !Objects.equals(resolved.scopedMerchantId(), as.merchantId())) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MERCHANT_SCOPE_DENIED, "afterSaleNo",
                                    "Access denied for merchant " + as.merchantId()));
                        }
                        return loadDetail(pool, scope.tenantId(), as, false);
                    }));
        });
    }

    @Override
    public Future<AfterSaleDetail> merchantReview(MallScope scope, String afterSaleNo,
                                                  ReviewAfterSaleCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            require(command != null && command.decision() != null, "decision", "decision is required");
            String remark = normalizeOptional(command.remark(), "remark", 500);
            AfterSaleActorType actorType = scope.isAdminPlatform()
                    ? AfterSaleActorType.PLATFORM : AfterSaleActorType.MERCHANT;

            // Stage 1 (TX 1): validate state & advance to next state (or REFUNDING for immediate REFUND_ONLY)
            return pool.withTransaction(conn -> repository.lockByNo(conn, scope.tenantId(), normalizedNo).compose(as -> {
                if (as == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                            "After-sale not found: " + normalizedNo));
                }
                return merchantGuard.assertWriteAllowed(scope, as.merchantId()).compose(ignored -> {
                    if (as.status() != AfterSaleStatus.MERCHANT_REVIEWING) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                                "Merchant review requires MERCHANT_REVIEWING status; current=" + as.status()));
                    }
                    if (command.decision() == AfterSaleDecision.REJECT) {
                        return repository.updateMerchantReview(
                                        conn, scope.tenantId(), as.id(),
                                        AfterSaleStatus.MERCHANT_REJECTED, null, scope.operatorId(), remark)
                                .compose(v -> repository.insertLog(
                                        conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                        as.status(), AfterSaleStatus.MERCHANT_REJECTED, "MERCHANT_REJECT",
                                        actorType, scope.operatorId(), remark))
                                .compose(v -> repository.findById(conn, scope.tenantId(), as.id()))
                                .compose(updated -> loadDetail(conn, scope.tenantId(), updated, false))
                                .map(detail -> new Stage1Result(detail, false));
                    }
                    if (as.afterSaleType() == AfterSaleType.RETURN_REFUND) {
                        return repository.updateMerchantReview(
                                        conn, scope.tenantId(), as.id(),
                                        AfterSaleStatus.WAIT_BUYER_RETURN, null, scope.operatorId(), remark)
                                .compose(v -> repository.insertLog(
                                        conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                        as.status(), AfterSaleStatus.WAIT_BUYER_RETURN, "MERCHANT_APPROVE",
                                        actorType, scope.operatorId(), remark))
                                .compose(v -> repository.findById(conn, scope.tenantId(), as.id()))
                                .compose(updated -> loadDetail(conn, scope.tenantId(), updated, false))
                                .map(detail -> new Stage1Result(detail, false));
                    }
                    String refundNo = as.refundNo() != null ? as.refundNo() : "RF" + as.afterSaleNo();
                    return repository.updateMerchantReview(
                                    conn, scope.tenantId(), as.id(),
                                    AfterSaleStatus.REFUNDING, refundNo, scope.operatorId(), remark)
                            .compose(v -> repository.insertLog(
                                    conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                    as.status(), AfterSaleStatus.REFUNDING, "MERCHANT_APPROVE_REFUND",
                                    actorType, scope.operatorId(), remark))
                            .compose(v -> repository.findById(conn, scope.tenantId(), as.id()))
                            .compose(updated -> loadDetail(conn, scope.tenantId(), updated, false))
                            .map(detail -> new Stage1Result(detail, true));
                });
            })).compose(stage1 -> stage1.triggerRefund()
                    ? executeRefundStages2And3(scope, stage1.detail().afterSale().afterSaleNo())
                    : Future.succeededFuture(stage1.detail()));
        });
    }

    @Override
    public Future<AfterSaleDetail> confirmReturnReceipt(MallScope scope, String afterSaleNo,
                                                        ConfirmReturnReceiptCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedNo = requireNonBlank(afterSaleNo, "afterSaleNo", 64);
            Boolean restockOverride = command == null ? null : command.restockOnRefund();
            String remark = command == null ? null : normalizeOptional(command.remark(), "remark", 500);
            AfterSaleActorType actorType = scope.isAdminPlatform()
                    ? AfterSaleActorType.PLATFORM : AfterSaleActorType.MERCHANT;

            // Stage 1 (TX 1): lock after_sale -> transition BUYER_RETURNED -> REFUNDING
            return pool.withTransaction(conn -> repository.lockByNo(conn, scope.tenantId(), normalizedNo).compose(as -> {
                if (as == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                            "After-sale not found: " + normalizedNo));
                }
                return merchantGuard.assertWriteAllowed(scope, as.merchantId()).compose(ignored -> {
                    if (as.status() == AfterSaleStatus.REFUNDED) {
                        return loadDetail(conn, scope.tenantId(), as, false)
                                .map(detail -> new Stage1Result(detail, false));
                    }
                    if (as.status() != AfterSaleStatus.BUYER_RETURNED) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                                "Confirm return receipt requires BUYER_RETURNED status; current=" + as.status()));
                    }
                    boolean effectiveRestock = restockOverride != null ? restockOverride : as.restockOnRefund();
                    String refundNo = as.refundNo() != null ? as.refundNo() : "RF" + as.afterSaleNo();
                    return repository.markRefundingOnReceipt(
                                    conn, scope.tenantId(), as.id(), refundNo, effectiveRestock)
                            .compose(v -> repository.insertLog(
                                    conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                    as.status(), AfterSaleStatus.REFUNDING, "CONFIRM_RETURN_RECEIPT",
                                    actorType, scope.operatorId(), remark))
                            .compose(v -> repository.findById(conn, scope.tenantId(), as.id()))
                            .compose(updated -> loadDetail(conn, scope.tenantId(), updated, false))
                            .map(detail -> new Stage1Result(detail, true));
                });
            })).compose(stage1 -> stage1.triggerRefund()
                    ? executeRefundStages2And3(scope, stage1.detail().afterSale().afterSaleNo())
                    : Future.succeededFuture(stage1.detail()));
        });
    }

    @Override
    public Future<AfterSaleDetail> arbitrate(MallScope scope, String afterSaleNo, ArbitrateAfterSaleCommand command) {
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

            return scopePolicy.resolveScope(scope).compose(resolved ->
                    pool.withTransaction(conn -> repository.lockByNo(conn, scope.tenantId(), normalizedNo).compose(as -> {
                        if (as == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                                    "After-sale not found: " + normalizedNo));
                        }
                        if (!resolved.platformGlobalRead()
                                && !Objects.equals(resolved.scopedMerchantId(), as.merchantId())) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MERCHANT_SCOPE_DENIED, "afterSaleNo",
                                    "Platform scope cannot arbitrate merchant " + as.merchantId()));
                        }
                        if (as.status() != AfterSaleStatus.PLATFORM_REVIEWING
                                && as.status() != AfterSaleStatus.PLATFORM_ARBITRATING) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                                    "Arbitration requires PLATFORM_REVIEWING or PLATFORM_ARBITRATING; current="
                                            + as.status()));
                        }
                        if (command.decision() == AfterSaleDecision.REJECT) {
                            return repository.updateArbitration(
                                            conn, scope.tenantId(), as.id(),
                                            AfterSaleStatus.CLOSED_REJECTED, null, scope.operatorId(), remark)
                                    .compose(v -> repository.insertLog(
                                            conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                            as.status(), AfterSaleStatus.CLOSED_REJECTED, "PLATFORM_REJECT",
                                            AfterSaleActorType.PLATFORM, scope.operatorId(), remark))
                                    .compose(v -> renewAutoConfirmIfNeeded(conn, scope, as))
                                    .compose(v -> repository.findById(conn, scope.tenantId(), as.id()))
                                    .compose(updated -> loadDetail(conn, scope.tenantId(), updated, false))
                                    .map(detail -> new Stage1Result(detail, false));
                        }
                        if (as.afterSaleType() == AfterSaleType.RETURN_REFUND) {
                            return repository.updateArbitration(
                                            conn, scope.tenantId(), as.id(),
                                            AfterSaleStatus.WAIT_BUYER_RETURN, null, scope.operatorId(), remark)
                                    .compose(v -> repository.insertLog(
                                            conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                            as.status(), AfterSaleStatus.WAIT_BUYER_RETURN, "PLATFORM_APPROVE",
                                            AfterSaleActorType.PLATFORM, scope.operatorId(), remark))
                                    .compose(v -> repository.findById(conn, scope.tenantId(), as.id()))
                                    .compose(updated -> loadDetail(conn, scope.tenantId(), updated, false))
                                    .map(detail -> new Stage1Result(detail, false));
                        }
                        String refundNo = as.refundNo() != null ? as.refundNo() : "RF" + as.afterSaleNo();
                        return repository.updateArbitration(
                                        conn, scope.tenantId(), as.id(),
                                        AfterSaleStatus.REFUNDING, refundNo, scope.operatorId(), remark)
                                .compose(v -> repository.insertLog(
                                        conn, scope.tenantId(), as.id(), as.afterSaleNo(),
                                        as.status(), AfterSaleStatus.REFUNDING, "PLATFORM_APPROVE_REFUND",
                                        AfterSaleActorType.PLATFORM, scope.operatorId(), remark))
                                .compose(v -> repository.findById(conn, scope.tenantId(), as.id()))
                                .compose(updated -> loadDetail(conn, scope.tenantId(), updated, false))
                                .map(detail -> new Stage1Result(detail, true));
                    })).compose(stage1 -> stage1.triggerRefund()
                            ? executeRefundStages2And3(scope, stage1.detail().afterSale().afterSaleNo())
                            : Future.succeededFuture(stage1.detail())));
        });
    }

    @Override
    public Future<Void> handleMerchantTimeout(MallScope scope, String afterSaleNo) {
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

    // ---- Two-phase refund Stages 2 (outside TX) & 3 (atomic TX 2) ----

    private Future<AfterSaleDetail> executeRefundStages2And3(MallScope scope, String afterSaleNo) {
        String tenantId = scope.tenantId();
        // Stage 2 (ZERO DB locks): read order/payOrder, call gateway refund, plan settlement, ensureAccounts
        return repository.findByNo(pool, tenantId, afterSaleNo).compose(as -> {
            if (as == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo", "After-sale not found: " + afterSaleNo));
            }
            if (as.status() == AfterSaleStatus.REFUNDED) {
                return loadDetail(pool, tenantId, as, false);
            }
            if (as.status() != AfterSaleStatus.REFUNDING) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                        "After-sale must be REFUNDING to execute refund; current=" + as.status()));
            }
            return Future.all(
                            orderRepository.findOrderByNo(pool, tenantId, as.orderNo()),
                            orderRepository.findPayOrderByNo(pool, tenantId, as.payOrderNo()))
                    .compose(all -> {
                        MallOrder order = all.resultAt(0);
                        PayOrder payOrder = all.resultAt(1);
                        if (order == null || payOrder == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + as.orderNo()));
                        }
                        boolean orderSettled = order.status() == OrderStatus.COMPLETED;
                        Future<Long> overrideCommFuture = computeOverrideCommission(
                                tenantId, as, order, orderSettled);
                        Future<String> gatewayRefundFuture = callGatewayRefundIfNeeded(scope, as, payOrder);
                        return Future.all(overrideCommFuture, gatewayRefundFuture).compose(stage2All -> {
                            Long overrideComm = stage2All.resultAt(0);
                            String gatewayRefundNo = stage2All.resultAt(1);
                            return prepareRefundSettlement(scope, as, order, payOrder, orderSettled, overrideComm)
                                    .compose(prep -> executeRefundStage3Tx(
                                            scope, afterSaleNo, orderSettled, gatewayRefundNo, prep));
                        });
                    });
        });
    }

    private Future<Long> computeOverrideCommission(String tenantId, AfterSale as, MallOrder order,
                                                   boolean orderSettled) {
        if (!orderSettled) {
            return Future.succeededFuture(null);
        }
        long remainingCommission = Math.max(0L, order.settledCommissionCents() - order.refundedCommissionCents());
        if (Math.addExact(order.refundedAmountCents(), as.refundBuyerCents()) == order.payableAmountCents()) {
            return Future.succeededFuture(remainingCommission);
        }
        return repository.sumPreSettlementRefundBuyer(pool, tenantId, order.id()).map(preSettledBuyer -> {
            long settledGrossBase = (order.payableAmountCents() - preSettledBuyer)
                    + order.settledPlatformPromoCents();
            long refundGross = Math.addExact(as.refundBuyerCents(), as.refundPlatformPromoCents());
            if (settledGrossBase <= 0L || refundGross <= 0L) {
                return 0L;
            }
            long prop = BigInteger.valueOf(order.settledCommissionCents())
                    .multiply(BigInteger.valueOf(refundGross))
                    .divide(BigInteger.valueOf(settledGrossBase))
                    .longValueExact();
            return Math.min(prop, remainingCommission);
        });
    }

    private Future<String> callGatewayRefundIfNeeded(MallScope scope, AfterSale as, PayOrder payOrder) {
        if (as.refundBuyerCents() <= 0L
                || DefaultOrderService.LEDGER_BALANCE_CHANNEL.equals(payOrder.payChannel())) {
            return Future.succeededFuture(null);
        }
        PaymentGateway gateway = paymentGatewayRegistry.require(payOrder.payChannel());
        String refundNo = as.refundNo() != null ? as.refundNo() : "RF" + as.afterSaleNo();
        return gateway.refund(scope, new GatewayRefundRequest(
                        payOrder.payOrderNo(), payOrder.gatewayTradeNo(), refundNo,
                        as.refundBuyerCents(), as.reasonCode()))
                .recover(cause -> Future.failedFuture(new MallException(
                        MallErrorCode.PAYMENT_REFUND_FAILED, "refundNo",
                        "Gateway refund failed for " + refundNo + ": " + cause.getMessage())))
                .compose(res -> {
                    if (res == null || !res.succeeded()) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.PAYMENT_REFUND_FAILED, "refundNo",
                                "Gateway refund unsuccessful for " + refundNo));
                    }
                    return Future.succeededFuture(res.gatewayRefundNo());
                });
    }

    private Future<PreparedRefundSettlement> prepareRefundSettlement(MallScope scope, AfterSale as, MallOrder order,
                                                                     PayOrder payOrder, boolean orderSettled,
                                                                     Long overrideCommissionCents) {
        long platformPromoBear = orderSettled ? as.refundPlatformPromoCents() : 0L;
        long merchantPromoBear = orderSettled ? as.refundMerchantPromoCents() : 0L;
        if (as.refundBuyerCents() == 0L && platformPromoBear == 0L) {
            return Future.succeededFuture(new PreparedRefundSettlement(null, Map.of()));
        }
        boolean isBalancePay = DefaultOrderService.LEDGER_BALANCE_CHANNEL.equals(payOrder.payChannel());
        String targetRole = isBalancePay ? "BUYER_BALANCE" : "PLATFORM_REFUND_PAYABLE";
        Long refundMemberId = isBalancePay ? order.memberId() : null;
        String txIdemKey = "MALL:AFTER_SALE_REFUNDED:" + as.afterSaleNo();

        return settlementStrategy.planSettlement(scope, new SettlementRequest(
                        SettlementEventType.AFTER_SALE_REFUNDED,
                        order.orderNo(),
                        order.merchantId(),
                        as.refundBuyerCents(),
                        platformPromoBear,
                        merchantPromoBear,
                        null,
                        orderSettled,
                        targetRole,
                        refundMemberId,
                        overrideCommissionCents,
                        txIdemKey))
                .compose(plan -> {
                    var unique = new LinkedHashMap<String, AccountSpec>();
                    for (SettlementLeg leg : plan.legs()) {
                        var spec = new AccountSpec(leg.accountRole(), leg.ledgerOwnerId(), payOrder.currency());
                        unique.putIfAbsent(spec.key(), spec);
                    }
                    return ledgerPort.ensureAccounts(scope, List.copyOf(unique.values()))
                            .map(accounts -> new PreparedRefundSettlement(plan, accounts));
                });
    }

    private Future<AfterSaleDetail> executeRefundStage3Tx(MallScope scope, String afterSaleNo,
                                                          boolean expectedOrderSettled, String gatewayRefundNo,
                                                          PreparedRefundSettlement prep) {
        String tenantId = scope.tenantId();
        return pool.withTransaction(conn ->
                // Lock order 1: mall_after_sale FOR UPDATE
                repository.lockByNo(conn, tenantId, afterSaleNo).compose(as -> {
                    if (as == null) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.AFTER_SALE_NOT_FOUND, "afterSaleNo",
                                "After-sale not found: " + afterSaleNo));
                    }
                    if (as.status() == AfterSaleStatus.REFUNDED) {
                        return loadDetail(conn, tenantId, as, false);
                    }
                    if (as.status() != AfterSaleStatus.REFUNDING) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.AFTER_SALE_STATE_CONFLICT, "status",
                                "After-sale is not REFUNDING: " + as.status()));
                    }
                    // Lock order 2: mall_order FOR UPDATE
                    return orderRepository.lockOrderByNo(conn, tenantId, as.orderNo()).compose(order -> {
                        if (order == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + as.orderNo()));
                        }
                        boolean currentOrderSettled = order.status() == OrderStatus.COMPLETED;
                        if (currentOrderSettled != expectedOrderSettled) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_STATE_CONFLICT, "status",
                                    "Order settlement state changed concurrently during refund; retry safely"));
                        }
                        // Lock order 3: mall_order_item ORDER BY id ASC FOR UPDATE
                        return orderRepository.lockItemsByOrderId(conn, tenantId, order.id())
                                .compose(ignoredLockedItems -> repository.findItemsByAfterSaleId(
                                                conn, tenantId, as.id())
                                        .compose(asItems -> {
                                            long refundCommission = prep.plan() == null
                                                    ? 0L : prep.plan().platformCommissionCents();
                                            Future<Void> updateChain = orderRepository.applyOrderRefundTotals(
                                                    conn, tenantId, order.id(), as.refundBuyerCents(),
                                                    as.refundShippingCents(), as.refundPlatformPromoCents(),
                                                    refundCommission);
                                            for (AfterSaleItem item : asItems) {
                                                updateChain = updateChain.compose(v ->
                                                        orderRepository.applyOrderItemRefundTotals(
                                                                conn, tenantId, item.orderItemId(),
                                                                item.quantity(), item.refundBuyerCents(),
                                                                item.refundPlatformPromoCents(),
                                                                item.refundMerchantPromoCents()));
                                            }
                                            // Lock order 4: InventoryService.restockWithConnection (sku_id ASC)
                                            if (as.restockOnRefund() && !asItems.isEmpty()) {
                                                List<RestockInventoryLine> restockLines = asItems.stream()
                                                        .map(i -> new RestockInventoryLine(i.skuId(), i.quantity()))
                                                        .toList();
                                                updateChain = updateChain.compose(v ->
                                                        inventoryService.restockWithConnection(conn, scope,
                                                                new RestockInventoryCommand(
                                                                        as.afterSaleNo(), as.orderNo(),
                                                                        restockLines,
                                                                        "Refund restock for " + as.afterSaleNo())));
                                            }
                                            // Lock order 5: MallLedgerPort.postSettlementWithConnection
                                            Future<Long> ledgerFuture = updateChain.compose(v -> prep.plan() == null
                                                    ? Future.succeededFuture(null)
                                                    : ledgerPort.postSettlementWithConnection(
                                                            conn, scope, prep.plan(), prep.resolvedAccounts(), null));

                                            return ledgerFuture.compose(ledgerTxId -> repository.markRefunded(
                                                            conn, tenantId, as.id(), expectedOrderSettled,
                                                            refundCommission, gatewayRefundNo, ledgerTxId)
                                                    .compose(v -> repository.insertLog(
                                                            conn, tenantId, as.id(), as.afterSaleNo(),
                                                            AfterSaleStatus.REFUNDING, AfterSaleStatus.REFUNDED,
                                                            "REFUND_COMPLETED", AfterSaleActorType.SYSTEM,
                                                            scope.operatorId(), null))
                                                     // Lock order 6: MallOutboxPort + OrderLifecycleHook
                                                     .compose(v -> {
                                                         String payloadJson = new JsonObject()
                                                                 .put("tenantId", tenantId)
                                                                 .put("afterSaleNo", as.afterSaleNo())
                                                                 .put("orderNo", as.orderNo())
                                                                 .put("refundBuyerCents", as.refundBuyerCents())
                                                                 .put("refundCommissionCents", refundCommission)
                                                                 .encode();
                                                         return outboxPort.publish(
                                                                 conn, TOPIC_AFTER_SALE_REFUNDED,
                                                                 "AFTER_SALE_REFUNDED:" + as.afterSaleNo(),
                                                                 payloadJson, Instant.now());
                                                     })
                                                     .compose(v -> expectedOrderSettled
                                                             ? repository.sumPreSettlementRefundBuyer(
                                                                             conn, tenantId, order.id())
                                                                     .map(pre -> Math.max(0L,
                                                                             order.payableAmountCents() - pre))
                                                             : Future.succeededFuture(order.payableAmountCents()))
                                                     .compose(orderPaidAmountCents -> lifecycleHook.onAfterSaleRefunded(
                                                             conn, new AfterSaleRefundEvent(
                                                                     tenantId, as.id(), as.afterSaleNo(),
                                                                     order.id(), order.orderNo(),
                                                                     as.memberId(), as.merchantId(),
                                                                     as.refundBuyerCents(), orderPaidAmountCents,
                                                                     expectedOrderSettled)))
                                                     .compose(v -> repository.findById(conn, tenantId, as.id()))
                                                     .compose(updated -> loadDetail(conn, tenantId, updated, false)));
                                        }));
                    });
                }));
    }

    private Future<Void> renewAutoConfirmIfNeeded(SqlConnection conn, MallScope scope, AfterSale as) {
        return orderRepository.findOrderById(conn, scope.tenantId(), as.orderId()).compose(order -> {
            if (order == null || order.status() != OrderStatus.SHIPPED) {
                return Future.succeededFuture();
            }
            return repository.countInFlightByOrderId(conn, scope.tenantId(), as.orderId()).compose(inFlight -> {
                if (inFlight > 0L) {
                    return Future.succeededFuture();
                }
                String payloadJson = new JsonObject()
                        .put("tenantId", scope.tenantId())
                        .put("orderNo", order.orderNo())
                        .put("memberId", order.memberId())
                        .encode();
                return outboxPort.publish(
                        conn,
                        DefaultOrderService.TOPIC_ORDER_AUTO_CONFIRM,
                        "ORDER_AUTO_CONFIRM:AS:" + as.afterSaleNo(),
                        payloadJson,
                        Instant.now().plusSeconds(autoConfirmSeconds)).mapEmpty();
            });
        });
    }

    private Future<AfterSaleDetail> replayAfterRollback(String tenantId, long memberId, String idempotencyKey) {
        return repository.findByIdempotencyKey(pool, tenantId, memberId, idempotencyKey).compose(existing -> {
            if (existing == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.CONFLICT, "idempotencyKey",
                        "Idempotent replay conflict for key: " + idempotencyKey));
            }
            return loadDetail(pool, tenantId, existing, true);
        });
    }

    private Future<AfterSaleDetail> loadDetail(SqlClient client, String tenantId, AfterSale as,
                                               boolean idempotentReplay) {
        return Future.all(
                        repository.findItemsByAfterSaleId(client, tenantId, as.id()),
                        repository.findLogsByAfterSaleId(client, tenantId, as.id()))
                .map(all -> new AfterSaleDetail(as, all.resultAt(0), all.resultAt(1), idempotentReplay));
    }

    private static List<ApplyAfterSaleItemInput> validateAndSortApplyItems(List<ApplyAfterSaleItemInput> rawItems) {
        require(rawItems != null && !rawItems.isEmpty(), "items", "After-sale items must not be empty");
        var seen = new HashSet<Long>();
        var list = new ArrayList<ApplyAfterSaleItemInput>(rawItems.size());
        for (ApplyAfterSaleItemInput item : rawItems) {
            require(item != null, "items", "After-sale item must not be null");
            require(item.orderItemId() > 0, "orderItemId", "orderItemId must be positive");
            require(item.quantity() > 0, "quantity", "quantity must be positive");
            require(seen.add(item.orderItemId()), "orderItemId",
                    "Duplicate orderItemId in after-sale items: " + item.orderItemId());
            list.add(item);
        }
        list.sort(Comparator.comparingLong(ApplyAfterSaleItemInput::orderItemId));
        return list;
    }

    private static void validateQuery(ListAfterSalesQuery query) {
        require(query != null, "query", "query is required");
        require(query.page() >= 1, "page", "page must be >= 1");
        require(query.pageSize() >= 1 && query.pageSize() <= 100, "pageSize",
                "pageSize must be between 1 and 100");
    }

    private static String normalizeOptional(String value, String field, int maxLength) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        require(trimmed.codePointCount(0, trimmed.length()) <= maxLength,
                field, field + " exceeds " + maxLength + " characters");
        return trimmed;
    }

    private record ComputedApplyLine(OrderItem orderItem, int quantity, long refundBuyerCents,
                                     long refundPlatformPromoCents, long refundMerchantPromoCents) {}

    private record Stage1Result(AfterSaleDetail detail, boolean triggerRefund) {}

    private record PreparedRefundSettlement(SettlementPlan plan, Map<String, String> resolvedAccounts) {}

    private static final class DuplicateAfterSaleIdemSignal extends RuntimeException {
        DuplicateAfterSaleIdemSignal() {
            super(null, null, false, false);
        }
    }
}
