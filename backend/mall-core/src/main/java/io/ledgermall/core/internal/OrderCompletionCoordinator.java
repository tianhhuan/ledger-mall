package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.FulfillmentType;
import io.ledgermall.core.model.GroupBuyGroupStatus;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.spi.DistributionHook;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantDebtHook;
import io.ledgermall.core.spi.OrderLifecycleHook;
import io.ledgermall.core.spi.OrderLifecycleHook.OrderCompletionEvent;
import io.ledgermall.core.spi.OrderLifecycleHook.OrderCompletionItem;
import io.ledgermall.core.spi.SettlementStrategy;
import io.ledgermall.core.spi.SettlementStrategy.SettlementEventType;
import io.ledgermall.core.spi.SettlementStrategy.SettlementLineItem;
import io.ledgermall.core.spi.SettlementStrategy.SettlementPlan;
import io.ledgermall.core.spi.SettlementStrategy.SettlementRequest;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.ledgermall.core.internal.MallSql.checked;
import static io.ledgermall.core.internal.MallSql.first;
import static io.ledgermall.core.internal.MallSql.query;
import static io.ledgermall.core.internal.MallSql.require;
import static io.ledgermall.core.internal.MallSql.requireNonBlank;
import static io.ledgermall.core.internal.OrderSupport.collectAccountSpecs;

/**
 * Package-private coordinator for buyer order completion, auto-confirmation,
 * completion settlement planning, and post-completion lifecycle/debt/distribution hooks.
 */
final class OrderCompletionCoordinator {

    private static final Logger LOG = LoggerFactory.getLogger(OrderCompletionCoordinator.class);

    private final Pool pool;
    private final SettlementStrategy settlementStrategy;
    private final MallLedgerPort ledgerPort;
    private final MallOutboxPort outboxPort;
    private final OrderLifecycleHook lifecycleHook;
    private final MerchantDebtHook merchantDebtHook;
    private final long autoReviewSeconds;
    private final DistributionHook distributionHook;
    private final OrderRepository repository;
    private final PickupRepository pickupRepository = new PickupRepository();
    private final AfterSaleRepository afterSaleRepository;
    private final OrderSupport support;
    private final GroupBuyRepository groupBuyRepository = new GroupBuyRepository();

    OrderCompletionCoordinator(Pool pool,
                               SettlementStrategy settlementStrategy,
                               MallLedgerPort ledgerPort,
                               MallOutboxPort outboxPort,
                               OrderLifecycleHook lifecycleHook,
                               MerchantDebtHook merchantDebtHook,
                               long autoReviewSeconds,
                               DistributionHook distributionHook,
                               OrderRepository repository,
                               AfterSaleRepository afterSaleRepository,
                               OrderSupport support) {
        this.pool = pool;
        this.settlementStrategy = settlementStrategy;
        this.ledgerPort = ledgerPort;
        this.outboxPort = outboxPort;
        this.lifecycleHook = lifecycleHook;
        this.merchantDebtHook = merchantDebtHook;
        this.autoReviewSeconds = autoReviewSeconds;
        this.distributionHook = distributionHook;
        this.repository = repository;
        this.afterSaleRepository = afterSaleRepository;
        this.support = support;
    }

    Future<OrderDetail> completeOrder(MallScope scope, long memberId, String orderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);

            // Phase A (outside transaction): validate ownership/state, compute settlement plan, ensure ledger accounts.
            return repository.findOrderByNo(pool, scope.tenantId(), normalizedOrderNo).compose(order -> {
                if (order == null || order.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + normalizedOrderNo));
                }
                if (order.status() == OrderStatus.COMPLETED) {
                    return support.loadOrderDetail(scope.tenantId(), order);
                }
                return prepareOrderCompletion(scope, order)
                        .compose(prep -> executeCompleteOrderTx(scope, memberId, normalizedOrderNo, prep, CompletionMode.BUYER, 0L, 0L, 0L, null, null));
            });
        });
    }

    Future<OrderDetail> completePickupOrder(MallScope scope, String orderNo, long credentialId,
                                            long storeId, long staffId, String channel, Long previewId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);
            require(credentialId > 0L, "credentialId", "credentialId must be positive");
            require(storeId > 0L, "storeId", "storeId must be positive");
            require(staffId > 0L, "staffId", "staffId must be positive");
            PickupRepository.requireVerifier(scope);
            require("QR".equals(channel) || "SHORT_CODE".equals(channel), "channel", "Invalid pickup channel");
            return repository.findOrderByNo(pool, scope.tenantId(), normalizedOrderNo).compose(order -> {
                if (order == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + normalizedOrderNo));
                }
                if (!PickupRepository.ownsOrder(scope, order)
                        || order.fulfillmentType() != FulfillmentType.PICKUP
                        || order.status() != OrderStatus.PICKUP_PENDING_VERIFY
                        || order.pickupStoreId() == null || order.pickupStoreId() != storeId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PICKUP_ORDER_NOT_VERIFIABLE, "orderNo",
                            "Pickup order is not verifiable at store " + storeId));
                }
                return afterSaleRepository.countInFlightByOrderId(pool, scope.tenantId(), order.id())
                        .compose(inFlight -> {
                            if (inFlight > 0L) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.PICKUP_ORDER_HAS_OPEN_AFTER_SALE, "orderNo",
                                        "Pickup order has an in-flight after-sale"));
                            }
                            return prepareOrderCompletion(scope, order, true)
                                    .compose(prep -> executeCompleteOrderTx(scope, order.memberId(),
                                            normalizedOrderNo, prep, CompletionMode.PICKUP_VERIFY,
                                            credentialId, storeId, staffId, channel, previewId));
                        });
            });
        });
    }

    Future<Void> autoConfirmOrder(MallScope scope, String orderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);
            return repository.findOrderByNo(pool, scope.tenantId(), normalizedOrderNo).compose(order -> {
                if (order == null || order.status() != OrderStatus.SHIPPED) {
                    return Future.succeededFuture();
                }
                return afterSaleRepository.countInFlightByOrderId(pool, scope.tenantId(), order.id())
                        .compose(inFlightCount -> {
                            if (inFlightCount > 0L) {
                                LOG.info("Skipping auto-confirm for order {} due to {} in-flight after-sale(s)",
                                        normalizedOrderNo, inFlightCount);
                                return Future.succeededFuture();
                            }
                            long remainingPay = order.payableAmountCents() - order.refundedAmountCents();
                            if (remainingPay <= 0L) {
                                return Future.succeededFuture();
                            }
                            return prepareOrderCompletion(scope, order)
                                    .compose(prep -> executeCompleteOrderTx(
                                            scope, order.memberId(), normalizedOrderNo, prep, CompletionMode.AUTO_CONFIRM,
                                            0L, 0L, 0L, null, null))
                                    .mapEmpty();
                        });
            });
        });
    }

    private Future<PreparedSettlement> prepareOrderCompletion(MallScope scope, MallOrder order) {
        return prepareOrderCompletion(scope, order, false);
    }

    private Future<PreparedSettlement> prepareOrderCompletion(MallScope scope, MallOrder order,
                                                              boolean pickupVerifyMode) {
        long remainingPay = order.payableAmountCents() - order.refundedAmountCents();
        if (remainingPay <= 0L) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.ORDER_STATE_CONFLICT, "status",
                    pickupVerifyMode ? "Fully refunded pickup order cannot be verified"
                            : "Fully refunded order cannot be completed"));
        }
        if (pickupVerifyMode) {
            if (order.fulfillmentType() != FulfillmentType.PICKUP
                    || order.status() != OrderStatus.PICKUP_PENDING_VERIFY) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PICKUP_ORDER_NOT_VERIFIABLE, "status",
                        "Pickup order is not pending verification"));
            }
        } else {
            if (order.fulfillmentType() == FulfillmentType.PICKUP) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.ORDER_STATE_CONFLICT, "status",
                        "Pickup order requires store verification before completion"));
            }
            if (order.status() != OrderStatus.PAID && order.status() != OrderStatus.SHIPPED) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.ORDER_STATE_CONFLICT, "status",
                        "Order cannot be completed in status " + order.status()));
            }
        }
        return groupBuyRepository.findGroupByPayOrderNo(pool, scope.tenantId(), order.payOrderNo())
                .compose(group -> {
            if (group != null && group.status() != GroupBuyGroupStatus.SUCCESS) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.GROUP_BUY_NOT_READY, "orderNo",
                        "Group-buy order cannot be settled before group success"));
            }
            return repository.findItemsByOrderId(pool, scope.tenantId(), order.id()).compose(items -> {
            if (order.status() == OrderStatus.PAID
                    && items.stream().anyMatch(i -> i.itemType() == ItemType.PHYSICAL)) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.ORDER_STATE_CONFLICT, "status",
                        "Physical order must be shipped before completion"));
            }
            long remainingPlatformPromo = Math.max(0L,
                    order.platformDiscountCents() - order.refundedPlatformPromoCents());
            long remainingMerchantPromo = Math.max(0L,
                    order.merchantDiscountCents() - sumRefundedMerchantDiscount(items));
            List<Long> spuIds = items.stream().map(OrderItem::spuId).distinct().toList();
            return Future.all(
                            repository.findSpuCategoryIds(pool, scope.tenantId(), spuIds),
                            repository.findPayOrderByNo(pool, scope.tenantId(), order.payOrderNo()))
                    .compose(all -> {
                        Map<Long, Long> categoriesBySpu = all.resultAt(0);
                        PayOrder payOrder = all.resultAt(1);
                        String currency = payOrder != null ? payOrder.currency() : DefaultOrderService.DEFAULT_CURRENCY;
                        var lineItems = new ArrayList<SettlementLineItem>(items.size());
                        for (OrderItem item : items) {
                            Long categoryId = categoriesBySpu.get(item.spuId());
                            if (categoryId == null || categoryId <= 0L) {
                                continue;
                            }
                            long lineRemainingPay = Math.max(0L,
                                    item.payableAmountCents() - item.refundedAmountCents());
                            long lineRemainingPromo = Math.max(0L,
                                    item.platformDiscountCents() - item.refundedPlatformDiscountCents());
                            long lineGrossBase = Math.addExact(lineRemainingPay, lineRemainingPromo);
                            lineItems.add(new SettlementLineItem(
                                    item.id(), item.spuId(), categoryId, lineGrossBase));
                        }
                        return settlementStrategy.planSettlement(scope, new SettlementRequest(
                                        SettlementEventType.ORDER_COMPLETED,
                                        order.orderNo(),
                                        order.merchantId(),
                                        remainingPay,
                                        remainingPlatformPromo,
                                        remainingMerchantPromo,
                                        null,
                                        true,
                                        null,
                                        null,
                                        null,
                                        null,
                                        lineItems))
                                .compose(plan -> {
                                    List<AccountSpec> specs = collectOrderCompletionAccountSpecs(
                                            plan, currency, order.merchantId());
                                    return Future.all(
                                                    ledgerPort.ensureAccounts(scope, specs),
                                                    distributionHook.prepareOrderCompletionAccounts(
                                                            scope, order, payOrder, items))
                                            .compose(accAll -> {
                                                Map<String, String> baseAccounts = accAll.resultAt(0);
                                                List<AccountSpec> distSpecs = accAll.resultAt(1);
                                                if (distSpecs == null || distSpecs.isEmpty()) {
                                                    return Future.succeededFuture(new PreparedSettlement(
                                                            order.merchantId(), currency, payOrder, plan,
                                                            baseAccounts, remainingPay, remainingPlatformPromo));
                                                }
                                                return ledgerPort.ensureAccounts(scope, distSpecs)
                                                        .map(distAccounts -> {
                                                            var merged = new LinkedHashMap<String, String>(baseAccounts);
                                                            merged.putAll(distAccounts);
                                                            return new PreparedSettlement(
                                                                    order.merchantId(), currency, payOrder, plan,
                                                                    Map.copyOf(merged), remainingPay,
                                                                    remainingPlatformPromo);
                                                        });
                                            });
                                });
                    });
        });
                });
    }

    private enum CompletionMode { BUYER, AUTO_CONFIRM, PICKUP_VERIFY }

    private Future<OrderDetail> executeCompleteOrderTx(MallScope scope, long memberId, String orderNo,
                                                       PreparedSettlement prep, CompletionMode mode,
                                                       long credentialId, long storeId,
                                                       long staffId, String channel, Long previewId) {
        return pool.withTransaction(conn -> {
            Future<Void> merchantLock = prep.merchantId() == 1L
                    ? Future.succeededFuture()
                    : first(conn, "SELECT id FROM mall_merchant WHERE id = ? FOR UPDATE", prep.merchantId()).mapEmpty();
            return merchantLock.compose(ignoredLock -> repository.lockOrderByNo(conn, scope.tenantId(), orderNo)
                    .compose(order -> {
                        if (mode == CompletionMode.AUTO_CONFIRM) {
                            if (order == null || order.status() != OrderStatus.SHIPPED) {
                                return Future.succeededFuture(null);
                            }
                        } else if (mode == CompletionMode.BUYER) {
                            if (order == null || order.memberId() != memberId) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + orderNo));
                            }
                            if (order.status() == OrderStatus.COMPLETED) {
                                return support.loadOrderDetail(conn, scope.tenantId(), order);
                            }
                        } else {
                            if (order == null || order.fulfillmentType() != FulfillmentType.PICKUP
                                    || order.status() != OrderStatus.PICKUP_PENDING_VERIFY
                                    || order.pickupStoreId() == null || order.pickupStoreId() != storeId) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.PICKUP_ORDER_NOT_VERIFIABLE, "orderNo",
                                        "Pickup order is not pending verification"));
                            }
                        }
                        long remainingPay = order.payableAmountCents() - order.refundedAmountCents();
                        if (remainingPay <= 0L) {
                            if (mode == CompletionMode.AUTO_CONFIRM) {
                                return Future.succeededFuture(null);
                            }
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_STATE_CONFLICT, "status",
                                    mode == CompletionMode.PICKUP_VERIFY
                                            ? "Fully refunded pickup order cannot be verified"
                                            : "Fully refunded order cannot be completed"));
                        }
                        if (mode != CompletionMode.PICKUP_VERIFY
                                && order.status() != OrderStatus.PAID
                                && order.status() != OrderStatus.SHIPPED) {
                            if (mode == CompletionMode.AUTO_CONFIRM) {
                                return Future.succeededFuture(null);
                            }
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_STATE_CONFLICT, "status",
                                    "Order cannot be completed in status " + order.status()));
                        }
                        long remainingPlatformPromo = Math.max(0L,
                                order.platformDiscountCents() - order.refundedPlatformPromoCents());
                        if (remainingPay != prep.expectedRemainingPay()
                                || remainingPlatformPromo != prep.expectedRemainingPlatformPromo()) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_STATE_CONFLICT, "status",
                                    "Order refundable amounts changed concurrently; please retry"));
                        }
                        Future<Long> inFlightFuture = (mode == CompletionMode.AUTO_CONFIRM
                                || mode == CompletionMode.PICKUP_VERIFY)
                                ? afterSaleRepository.countInFlightByOrderId(conn, scope.tenantId(), order.id())
                                : Future.succeededFuture(0L);
                        return inFlightFuture.compose(inFlight -> {
                            if (mode == CompletionMode.AUTO_CONFIRM && inFlight > 0L) {
                                LOG.info("Skipping auto-confirm in transaction for order {} due to in-flight after-sale",
                                        orderNo);
                                return Future.succeededFuture(null);
                            }
                            if (mode == CompletionMode.PICKUP_VERIFY && inFlight > 0L) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.PICKUP_ORDER_HAS_OPEN_AFTER_SALE, "orderNo",
                                        "Pickup order has an in-flight after-sale"));
                            }
                            Future<Void> credentialFuture = mode == CompletionMode.PICKUP_VERIFY
                                    ? pickupRepository.lockVerifier(conn, scope, order, staffId, credentialId, previewId)
                                        .compose(v -> query(conn, """
                                            UPDATE mall_pickup_credential
                                            SET status = 'USED', used_at = UTC_TIMESTAMP(3),
                                                used_by_staff_id = ?, used_by_operator_id = ?,
                                                updated_at = UTC_TIMESTAMP(3)
                                            WHERE tenant_id = ? AND id = ? AND order_no = ? AND store_id = ?
                                              AND status = 'ACTIVE' AND attempts < max_attempts
                                              AND expires_at > UTC_TIMESTAMP(3)
                                            """, staffId, scope.operatorId(), scope.tenantId(), credentialId,
                                            orderNo, storeId)).compose(rows -> rows.rowCount() == 1L
                                                    ? pickupRepository.insertVerifyLog(conn, scope, storeId, staffId,
                                                            orderNo, credentialId, "CONFIRM", "SUCCESS", null, channel)
                                                    : Future.failedFuture(new MallException(
                                                            MallErrorCode.PICKUP_CREDENTIAL_INVALID, "code",
                                                            "Pickup credential is no longer active or has expired")))
                                    : Future.succeededFuture();
                            return credentialFuture.compose(ignoredCredential ->
                                    repository.lockItemsByOrderId(conn, scope.tenantId(), order.id())
                                            .compose(items -> {
                                if (order.status() == OrderStatus.PAID
                                        && items.stream().anyMatch(i -> i.itemType() == ItemType.PHYSICAL)) {
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.ORDER_STATE_CONFLICT, "status",
                                            "Physical order must be shipped before completion"));
                                }
                                Future<Long> ledgerFuture = prep.plan() == null
                                        ? Future.succeededFuture(null)
                                        : ledgerPort.postSettlementWithConnection(
                                                conn, scope, prep.plan(), prep.resolvedAccounts(), null);
                                long settledCommission = prep.plan() == null
                                        ? 0L : prep.plan().platformCommissionCents();
                                var completionItems = items.stream()
                                        .map(i -> new OrderCompletionItem(
                                                i.id(), i.spuId(), i.skuId(), i.quantity(), i.refundedQty(),
                                                i.payableAmountCents(), i.refundedAmountCents()))
                                        .toList();
                                var completionEvent = new OrderCompletionEvent(
                                        scope.tenantId(), order.id(), order.orderNo(), order.memberId(),
                                        order.merchantId(), remainingPay, settledCommission, completionItems);
                                return ledgerFuture.compose(txId -> repository.markOrderCompleted(
                                                conn, scope.tenantId(), order.id(), txId,
                                                remainingPlatformPromo, settledCommission))
                                        .compose(ignored -> {
                                            String payloadJson = new JsonObject()
                                                    .put("tenantId", scope.tenantId())
                                                    .put("orderNo", order.orderNo())
                                                    .put("merchantId", order.merchantId())
                                                    .encode();
                                            return outboxPort.publish(conn, DefaultOrderService.TOPIC_ORDER_COMPLETED,
                                                            "ORDER_COMPLETED:" + order.orderNo(), payloadJson,
                                                            Instant.now())
                                                    .compose(ignored2 -> outboxPort.publish(
                                                            conn,
                                                            DefaultOrderService.TOPIC_ORDER_AUTO_REVIEW,
                                                            "ORDER_AUTO_REVIEW:" + order.orderNo(),
                                                            payloadJson,
                                                            Instant.now().plusSeconds(autoReviewSeconds)));
                                        })
                                        .compose(ignored -> {
                                            long merchantNetPayableCents = prep.plan() == null
                                                    ? 0L : prep.plan().merchantNetCents();
                                            if (order.merchantId() == 1L || merchantNetPayableCents <= 0L) {
                                                return Future.succeededFuture(0L);
                                            }
                                            return merchantDebtHook.offsetDebtOnOrderSettled(conn,
                                                    new MerchantDebtHook.OrderSettledDebtEvent(
                                                            scope, scope.tenantId(), order.merchantId(),
                                                            order.id(), order.orderNo(), merchantNetPayableCents,
                                                            prep.currency(), prep.resolvedAccounts()));
                                        })
                                        .compose(ignored -> lifecycleHook.onOrderCompleted(conn, completionEvent))
                                        .compose(ignored -> distributionHook.onOrderCompleted(
                                                conn, scope, order, prep.payOrder(), items, prep.resolvedAccounts()))
                                        .compose(ignored -> repository.findOrderById(conn, scope.tenantId(), order.id()))
                                        .compose(updated -> support.loadOrderDetail(conn, scope.tenantId(), updated));
                                    }));
                        });
                    }));
        });
    }

    private static List<AccountSpec> collectOrderCompletionAccountSpecs(SettlementPlan plan, String currency,
                                                                        long merchantId) {
        var unique = new LinkedHashMap<String, AccountSpec>();
        for (AccountSpec spec : collectAccountSpecs(List.of(plan), currency, null)) {
            unique.putIfAbsent(spec.key(), spec);
        }
        if (merchantId != 1L) {
            var payable = new AccountSpec("MERCHANT_SETTLEMENT_PAYABLE", merchantId, currency);
            var receivable = new AccountSpec("MERCHANT_CLAWBACK_RECEIVABLE", merchantId, currency);
            unique.putIfAbsent(payable.key(), payable);
            unique.putIfAbsent(receivable.key(), receivable);
        }
        return List.copyOf(unique.values());
    }

    private static long sumRefundedMerchantDiscount(List<OrderItem> items) {
        long total = 0L;
        for (OrderItem item : items) {
            total = Math.addExact(total, item.refundedMerchantDiscountCents());
        }
        return total;
    }

    private record PreparedSettlement(long merchantId, String currency, PayOrder payOrder, SettlementPlan plan,
                                      Map<String, String> resolvedAccounts,
                                      long expectedRemainingPay, long expectedRemainingPlatformPromo) {}
}
