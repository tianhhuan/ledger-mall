package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.ApplyAfterSaleCommand;
import io.ledgermall.core.command.ApplyAfterSaleItemInput;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.AfterSaleActorType;
import io.ledgermall.core.model.AfterSaleDetail;
import io.ledgermall.core.model.AfterSaleItem;
import io.ledgermall.core.model.AfterSaleStatus;
import io.ledgermall.core.model.AfterSaleType;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.service.AfterSaleRefundCalculator;
import io.ledgermall.core.service.AfterSaleRefundCalculator.LineRefundAmounts;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.GovernancePolicy.AfterSaleRouteContext;
import io.ledgermall.core.spi.MallOutboxPort;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;

import static io.ledgermall.core.internal.AfterSaleSupport.normalizeOptional;
import static io.ledgermall.core.internal.MallSql.checked;
import static io.ledgermall.core.internal.MallSql.duplicateConstraint;
import static io.ledgermall.core.internal.MallSql.require;
import static io.ledgermall.core.internal.MallSql.requireNonBlank;

/**
 * Package-private coordinator for after-sale application validation, line refundable allocation,
 * governance routing, and idempotency-safe persistence.
 */
final class AfterSaleApplyCoordinator {

    private final Pool pool;
    private final GovernancePolicy governancePolicy;
    private final MallOutboxPort outboxPort;
    private final BizIdGenerator idGenerator;
    private final long merchantTimeoutOverrideSeconds;
    private final OrderRepository orderRepository;
    private final AfterSaleRepository repository;
    private final AfterSaleSupport support;

    AfterSaleApplyCoordinator(Pool pool,
                              GovernancePolicy governancePolicy,
                              MallOutboxPort outboxPort,
                              BizIdGenerator idGenerator,
                              long merchantTimeoutOverrideSeconds,
                              OrderRepository orderRepository,
                              AfterSaleRepository repository,
                              AfterSaleSupport support) {
        this.pool = pool;
        this.governancePolicy = governancePolicy;
        this.outboxPort = outboxPort;
        this.idGenerator = idGenerator;
        this.merchantTimeoutOverrideSeconds = merchantTimeoutOverrideSeconds;
        this.orderRepository = orderRepository;
        this.repository = repository;
        this.support = support;
    }

    Future<AfterSaleDetail> apply(MallScope scope, long memberId, ApplyAfterSaleCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(command != null, "command", "command is required");
            String idempotencyKey = requireNonBlank(command.idempotencyKey(), "idempotencyKey", 128);
            String orderNo = requireNonBlank(command.orderNo(), "orderNo", 64);
            require(command.afterSaleType() != null, "afterSaleType", "afterSaleType is required");
            String reasonCode = requireNonBlank(command.reasonCode(), "reasonCode", 64);
            String description = normalizeOptional(command.description(), "description", 500);
            List<String> evidenceUrls = validateEvidenceUrls(command.evidenceUrls());
            require(command.refundShippingCents() >= 0, "refundShippingCents",
                    "refundShippingCents must be >= 0");
            boolean restockOnRefund = command.restockOnRefund() == null || command.restockOnRefund();
            List<ApplyAfterSaleItemInput> sortedInputs = validateAndSortApplyItems(command.items());

            return repository.findByIdempotencyKey(pool, scope.tenantId(), memberId, idempotencyKey)
                    .compose(existing -> {
                        if (existing != null) {
                            return support.loadDetail(pool, scope.tenantId(), existing, true);
                        }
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
                                        && order.status() != OrderStatus.PICKUP_PENDING_VERIFY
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
                                                                    evidenceUrls, command.refundShippingCents(), restockOnRefund,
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
        });
    }

    Future<AfterSaleDetail> applySystemRefund(MallScope scope, long memberId, String rawOrderNo,
                                              String rawReasonCode, String rawDescription,
                                              String rawIdempotencyKey, boolean restockOnRefund) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String orderNo = requireNonBlank(rawOrderNo, "orderNo", 64);
            String reasonCode = requireNonBlank(rawReasonCode, "reasonCode", 64);
            String description = normalizeOptional(rawDescription, "description", 500);
            String idempotencyKey = requireNonBlank(rawIdempotencyKey, "idempotencyKey", 128);
            return repository.findByIdempotencyKey(pool, scope.tenantId(), memberId, idempotencyKey)
                    .compose(existing -> {
                        if (existing != null) {
                            return support.loadDetail(pool, scope.tenantId(), existing, false);
                        }
                        String afterSaleNo = idGenerator.nextId("AS");
                        String refundNo = "RF" + afterSaleNo;
                        return pool.withTransaction(conn ->
                                orderRepository.lockOrderByNo(conn, scope.tenantId(), orderNo).compose(order -> {
                                    if (order == null || order.memberId() != memberId) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.ORDER_NOT_FOUND, "orderNo",
                                                "Order not found: " + orderNo));
                                    }
                                    if (order.status() != OrderStatus.PAID
                                            && order.status() != OrderStatus.PARTIALLY_SHIPPED
                                            && order.status() != OrderStatus.SHIPPED
                                            && order.status() != OrderStatus.PICKUP_PENDING_VERIFY
                                            && order.status() != OrderStatus.COMPLETED) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.ORDER_STATE_CONFLICT, "status",
                                                "System refund cannot be applied in order status " + order.status()));
                                    }
                                    return orderRepository.lockItemsByOrderId(conn, scope.tenantId(), order.id())
                                            .compose(orderItems -> repository.findNonRejectedByOrderId(
                                                            conn, scope.tenantId(), order.id())
                                                    .compose(existingAsList -> {
                                                        List<Long> existingAsIds = existingAsList.stream()
                                                                .map(AfterSale::id).toList();
                                                        return repository.findItemsByAfterSaleIds(
                                                                        conn, scope.tenantId(), existingAsIds)
                                                                .compose(existingAsItems -> executeSystemRefundInsideTx(
                                                                        conn, scope, memberId, order, orderItems,
                                                                        afterSaleNo, refundNo, idempotencyKey,
                                                                        reasonCode, description, restockOnRefund,
                                                                        existingAsList, existingAsItems));
                                                    }));
                                }))
                                .recover(cause -> {
                                    if (cause instanceof DuplicateAfterSaleIdemSignal) {
                                        return repository.findByIdempotencyKey(
                                                        pool, scope.tenantId(), memberId, idempotencyKey)
                                                .compose(replayed -> replayed == null
                                                        ? Future.failedFuture(new MallException(
                                                                MallErrorCode.CONFLICT, "idempotencyKey",
                                                                "Idempotent replay conflict for key: "
                                                                        + idempotencyKey))
                                                        : support.loadDetail(
                                                                pool, scope.tenantId(), replayed, false));
                                    }
                                    return Future.failedFuture(cause);
                                });
                    });
        });
    }

    private Future<AfterSaleDetail> executeSystemRefundInsideTx(
            SqlConnection conn, MallScope scope, long memberId, MallOrder order, List<OrderItem> orderItems,
            String afterSaleNo, String refundNo, String idempotencyKey, String reasonCode,
            String description, boolean restockOnRefund, List<AfterSale> existingAsList,
            List<AfterSaleItem> existingAsItems) {
        var asById = new LinkedHashMap<Long, AfterSale>();
        long inFlightShipping = 0L;
        for (AfterSale as : existingAsList) {
            asById.put(as.id(), as);
            if (as.status() != AfterSaleStatus.REFUNDED) {
                inFlightShipping = Math.addExact(inFlightShipping, as.refundShippingCents());
            }
        }
        long refundableShipping = Math.max(0L,
                Math.subtractExact(order.shippingAmountCents(),
                        Math.addExact(order.shippingRefundedCents(), inFlightShipping)));

        var inFlightQtyByItem = new LinkedHashMap<Long, Integer>();
        var inFlightBuyerByItem = new LinkedHashMap<Long, Long>();
        var inFlightPlatPromoByItem = new LinkedHashMap<Long, Long>();
        var inFlightMchPromoByItem = new LinkedHashMap<Long, Long>();
        for (AfterSaleItem asi : existingAsItems) {
            AfterSale parent = asById.get(asi.afterSaleId());
            if (parent == null || parent.status() == AfterSaleStatus.REFUNDED) {
                continue;
            }
            inFlightQtyByItem.merge(asi.orderItemId(), asi.quantity(), Integer::sum);
            inFlightBuyerByItem.merge(asi.orderItemId(), asi.refundBuyerCents(), Math::addExact);
            inFlightPlatPromoByItem.merge(asi.orderItemId(), asi.refundPlatformPromoCents(), Math::addExact);
            inFlightMchPromoByItem.merge(asi.orderItemId(), asi.refundMerchantPromoCents(), Math::addExact);
        }

        var sortedItems = new java.util.ArrayList<OrderItem>(orderItems);
        sortedItems.sort(Comparator.comparingLong(OrderItem::id));
        var computedLines = new ArrayList<ComputedApplyLine>(sortedItems.size());
        long refundGoodsCents = 0L;
        long refundPlatformPromoCents = 0L;
        long refundMerchantPromoCents = 0L;
        for (OrderItem oi : sortedItems) {
            int priorQty = Math.addExact(oi.refundedQty(), inFlightQtyByItem.getOrDefault(oi.id(), 0));
            int reqQty = oi.quantity() - priorQty;
            if (reqQty <= 0) {
                continue;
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
            refundGoodsCents = Math.addExact(refundGoodsCents, amounts.refundBuyerCents());
            refundPlatformPromoCents = Math.addExact(refundPlatformPromoCents, amounts.refundPlatformPromoCents());
            refundMerchantPromoCents = Math.addExact(refundMerchantPromoCents, amounts.refundMerchantPromoCents());
            computedLines.add(new ComputedApplyLine(
                    oi, reqQty, amounts.refundBuyerCents(),
                    amounts.refundPlatformPromoCents(), amounts.refundMerchantPromoCents()));
        }
        long refundBuyerCents = Math.addExact(refundGoodsCents, refundableShipping);
        long finalRefundGoods = refundGoodsCents;
        long finalRefundPlatPromo = refundPlatformPromoCents;
        long finalRefundMchPromo = refundMerchantPromoCents;
        boolean settledSnapshot = order.status() == OrderStatus.COMPLETED;

        return repository.insertAfterSale(
                        conn, scope.tenantId(), afterSaleNo, idempotencyKey, order.id(),
                        order.orderNo(), order.payOrderNo(), memberId, order.merchantId(),
                        AfterSaleType.REFUND_ONLY, AfterSaleStatus.REFUNDING, reasonCode, description,
                        List.of(), settledSnapshot, finalRefundGoods, refundableShipping, refundBuyerCents,
                        finalRefundPlatPromo, finalRefundMchPromo, restockOnRefund, null)
                .compose(afterSale -> repository.updateRefundNo(conn, scope.tenantId(), afterSale.id(), refundNo)
                        .compose(ignored -> {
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
                                            null, AfterSaleStatus.REFUNDING, "SYSTEM_REFUND",
                                            AfterSaleActorType.SYSTEM, null, description))
                                    .compose(v -> repository.findById(conn, scope.tenantId(), afterSale.id()))
                                    .compose(updated -> support.loadDetail(
                                            conn, scope.tenantId(), updated, false));
                        }));
    }

    private static List<String> validateEvidenceUrls(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        require(raw.size() <= 9, "evidenceUrls", "evidenceUrls allows at most 9 items");
        var out = new ArrayList<String>(raw.size());
        for (String value : raw) {
            out.add(requireNonBlank(value, "evidenceUrls", 512));
        }
        return List.copyOf(out);
    }

    private Future<AfterSaleDetail> executeApplyInsideTx(
            SqlConnection conn, MallScope scope, long memberId,
            String afterSaleNo, String idempotencyKey, AfterSaleType afterSaleType,
            String reasonCode, String description, List<String> evidenceUrls,
            long reqShippingCents, boolean restockOnRefund,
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
                                    afterSaleType, initialStatus, reasonCode, description, evidenceUrls,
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
                                                    conn, DefaultAfterSaleService.TOPIC_MERCHANT_TIMEOUT,
                                                    "AS_MERCHANT_TIMEOUT:" + afterSaleNo,
                                                    payloadJson, merchantDeadlineAt).mapEmpty();
                                        })
                                        .compose(v -> support.loadDetail(conn, scope.tenantId(), afterSale, false));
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
            return support.loadDetail(pool, tenantId, existing, true);
        });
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

    private record ComputedApplyLine(OrderItem orderItem, int quantity, long refundBuyerCents,
                                     long refundPlatformPromoCents, long refundMerchantPromoCents) {}

    private static final class DuplicateAfterSaleIdemSignal extends RuntimeException {
        DuplicateAfterSaleIdemSignal() {
            super(null, null, false, false);
        }
    }
}
