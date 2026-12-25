package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.CreateShipmentCommand;
import io.ledgermall.core.command.CreateShipmentItemInput;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.FulfillmentType;
import io.ledgermall.core.model.GroupBuyGroupStatus;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.ShipmentDetail;
import io.ledgermall.core.model.ShipmentItem;
import io.ledgermall.core.service.ShipmentService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultShipmentService implements ShipmentService {
    public static final String TOPIC_ORDER_SHIPPED = "mall.order.shipped";
    public static final String TOPIC_WECHAT_SHIPPING_UPLOAD = "mall.wechat.shipping.upload";
    public static final long DEFAULT_AUTO_CONFIRM_SECONDS = 1_209_600L;

    private final Pool pool;
    private final SqlMerchantGuard merchantGuard;
    private final MallOutboxPort outboxPort;
    private final BizIdGenerator idGenerator;
    private final long autoConfirmSeconds;
    private final OrderRepository orderRepository = new OrderRepository();
    private final ShipmentRepository shipmentRepository = new ShipmentRepository();
    private final AfterSaleRepository afterSaleRepository = new AfterSaleRepository();
    private final GroupBuyRepository groupBuyRepository = new GroupBuyRepository();

    public DefaultShipmentService(Pool pool,
                                  MerchantScopePolicy scopePolicy,
                                  MallOutboxPort outboxPort,
                                  BizIdGenerator idGenerator) {
        this(pool, scopePolicy, outboxPort, idGenerator, DEFAULT_AUTO_CONFIRM_SECONDS);
    }

    public DefaultShipmentService(Pool pool,
                                  MerchantScopePolicy scopePolicy,
                                  MallOutboxPort outboxPort,
                                  BizIdGenerator idGenerator,
                                  long autoConfirmSeconds) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.merchantGuard = new SqlMerchantGuard(Objects.requireNonNull(scopePolicy, "scopePolicy"));
        this.outboxPort = Objects.requireNonNull(outboxPort, "outboxPort");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
        this.autoConfirmSeconds = autoConfirmSeconds > 0L ? autoConfirmSeconds : DEFAULT_AUTO_CONFIRM_SECONDS;
    }

    @Override
    public Future<ShipmentDetail> createShipment(MallScope scope, String orderNo, CreateShipmentCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);
            require(command != null, "command", "command is required");
            String carrierCode = requireNonBlank(command.carrierCode(), "carrierCode", 32);
            String carrierName = requireNonBlank(command.carrierName(), "carrierName", 64);
            String trackingNo = requireNonBlank(command.trackingNo(), "trackingNo", 64);
            String remark = normalizeOptional(command.remark(), "remark", 255);
            List<CreateShipmentItemInput> sortedItems = validateAndSortItems(command.items());

            String shipmentNo = idGenerator.nextId("SHP");
            return pool.withTransaction(conn ->
                    // Lock order 1: mall_order FOR UPDATE
                    orderRepository.lockOrderByNo(conn, scope.tenantId(), normalizedOrderNo).compose(order -> {
                        if (order == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_NOT_FOUND, "orderNo",
                                    "Order not found: " + normalizedOrderNo));
                        }
                        if (order.fulfillmentType() == FulfillmentType.PICKUP) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.PICKUP_ORDER_NOT_SHIPPABLE, "orderNo",
                                    "Pickup order cannot be shipped or uploaded as express delivery"));
                        }
                        return groupBuyRepository.findGroupByPayOrderNo(
                                        conn, scope.tenantId(), order.payOrderNo())
                                .compose(group -> {
                            if (group != null && group.status() != GroupBuyGroupStatus.SUCCESS) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.GROUP_BUY_NOT_READY, "orderNo",
                                        "Group-buy order cannot be shipped before group success"));
                            }
                            return merchantGuard.assertWriteAllowed(scope, order.merchantId()).compose(ignored -> {
                            if (order.status() != OrderStatus.PAID
                                    && order.status() != OrderStatus.PARTIALLY_SHIPPED) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.ORDER_STATE_CONFLICT, "status",
                                        "Order cannot be shipped in status " + order.status()));
                            }
                            // Lock order 2: mall_order_item ORDER BY id ASC FOR UPDATE
                            return orderRepository.lockItemsByOrderId(conn, scope.tenantId(), order.id())
                                    .compose(orderItems -> afterSaleRepository
                                            .findInFlightRefundOnlyQtyByOrderItem(conn, scope.tenantId(), order.id())
                                            .compose(pendingUnshippedByItem -> {
                                                var itemsById = new LinkedHashMap<Long, OrderItem>(orderItems.size());
                                                for (OrderItem item : orderItems) {
                                                    itemsById.put(item.id(), item);
                                                }
                                                var reqByItemId = new LinkedHashMap<Long, Integer>();
                                                for (CreateShipmentItemInput input : sortedItems) {
                                                    OrderItem orderItem = itemsById.get(input.orderItemId());
                                                    if (orderItem == null) {
                                                        return Future.failedFuture(new MallException(
                                                                MallErrorCode.INVALID_ARGUMENT, "orderItemId",
                                                                "Order item does not belong to order: "
                                                                        + input.orderItemId()));
                                                    }
                                                    if (orderItem.itemType() != ItemType.PHYSICAL) {
                                                        return Future.failedFuture(new MallException(
                                                                MallErrorCode.INVALID_ARGUMENT, "orderItemId",
                                                                "Virtual item cannot be shipped: "
                                                                        + input.orderItemId()));
                                                    }
                                                    int pendingUnshipped = pendingUnshippedByItem.getOrDefault(
                                                            orderItem.id(), 0);
                                                    long maxAllowed = (long) orderItem.quantity()
                                                            - orderItem.refundedQty()
                                                            - pendingUnshipped;
                                                    if ((long) orderItem.shippedQty() + input.quantity() > maxAllowed) {
                                                        return Future.failedFuture(new MallException(
                                                                MallErrorCode.SHIPMENT_EXCEEDS_ORDER_QTY, "quantity",
                                                                "Shipment qty exceeds shippable qty for orderItem "
                                                                        + orderItem.id()));
                                                    }
                                                    reqByItemId.put(orderItem.id(), input.quantity());
                                                }

                                                boolean allPhysicalFulfilled = true;
                                                for (OrderItem item : orderItems) {
                                                    if (item.itemType() != ItemType.PHYSICAL) {
                                                        continue;
                                                    }
                                                    int addQty = reqByItemId.getOrDefault(item.id(), 0);
                                                    if (item.shippedQty() + addQty + item.refundedQty()
                                                            < item.quantity()) {
                                                        allPhysicalFulfilled = false;
                                                        break;
                                                    }
                                                }
                                                OrderStatus nextOrderStatus = allPhysicalFulfilled
                                                        ? OrderStatus.SHIPPED
                                                        : OrderStatus.PARTIALLY_SHIPPED;

                                                return shipmentRepository.insertShipment(
                                                                conn, scope.tenantId(), shipmentNo, order.id(),
                                                                order.orderNo(), order.merchantId(), carrierCode,
                                                                carrierName, trackingNo, remark, scope.operatorId())
                                                        .compose(shipment -> {
                                                            var createdItems = new ArrayList<ShipmentItem>(
                                                                    sortedItems.size());
                                                            Future<Void> itemChain = Future.succeededFuture();
                                                            for (CreateShipmentItemInput input : sortedItems) {
                                                                OrderItem oi = itemsById.get(input.orderItemId());
                                                                itemChain = itemChain.compose(v ->
                                                                        shipmentRepository.insertShipmentItem(
                                                                                conn, scope.tenantId(), shipment.id(),
                                                                                shipmentNo, order.id(), oi.id(),
                                                                                oi.skuId(), input.quantity())
                                                                        .compose(si -> {
                                                                            createdItems.add(si);
                                                                            return orderRepository
                                                                                    .incrementOrderItemShippedQty(
                                                                                            conn, scope.tenantId(),
                                                                                            oi.id(), input.quantity());
                                                                        }));
                                                            }
                                                            return itemChain
                                                                    .compose(v -> orderRepository
                                                                            .updateOrderShipmentStatus(
                                                                                    conn, scope.tenantId(), order.id(),
                                                                                    nextOrderStatus))
                                                                    .compose(v -> {
                                                                        String payloadJson = new JsonObject()
                                                                                .put("tenantId", scope.tenantId())
                                                                                .put("orderNo", order.orderNo())
                                                                                .put("shipmentNo", shipmentNo)
                                                                                .put("memberId", order.memberId())
                                                                                .put("merchantId", order.merchantId())
                                                                                .put("orderStatus",
                                                                                        nextOrderStatus.name())
                                                                                .encode();
                                                                        return outboxPort.publish(
                                                                                conn, TOPIC_ORDER_SHIPPED,
                                                                                "ORDER_SHIPPED:" + shipmentNo,
                                                                                payloadJson, Instant.now());
                                                                    })
                                                                    .compose(v -> {
                                                                        if (nextOrderStatus != OrderStatus.SHIPPED) {
                                                                            return Future.succeededFuture();
                                                                        }
                                                                        String autoConfirmPayload = new JsonObject()
                                                                                .put("tenantId", scope.tenantId())
                                                                                .put("orderNo", order.orderNo())
                                                                                .put("memberId", order.memberId())
                                                                                .encode();
                                                                        return outboxPort.publish(
                                                                                conn,
                                                                                DefaultOrderService.TOPIC_ORDER_AUTO_CONFIRM,
                                                                                "ORDER_AUTO_CONFIRM:SHIP:" + shipmentNo,
                                                                                autoConfirmPayload,
                                                                                Instant.now().plusSeconds(autoConfirmSeconds));
                                                                    })
                                                                    .compose(v -> orderRepository
                                                                            .findPayOrderByNo(conn, scope.tenantId(),
                                                                                    order.payOrderNo())
                                                                            .compose(payOrder -> {
                                                                                if (payOrder == null
                                                                                        || !"WECHAT_PAY".equalsIgnoreCase(
                                                                                                payOrder.payChannel())) {
                                                                                    return Future.succeededFuture();
                                                                                }
                                                                                String wxPayload = new JsonObject()
                                                                                        .put("tenantId", scope.tenantId())
                                                                                        .put("orderNo", order.orderNo())
                                                                                        .put("payOrderNo", order.payOrderNo())
                                                                                        .put("shipmentNo", shipmentNo)
                                                                                        .put("memberId", order.memberId())
                                                                                        .put("merchantId", order.merchantId())
                                                                                        .put("carrierCode", carrierCode)
                                                                                        .put("carrierName", carrierName)
                                                                                        .put("trackingNo", trackingNo)
                                                                                        .put("orderStatus", nextOrderStatus.name())
                                                                                        .encode();
                                                                                return outboxPort.publish(
                                                                                        conn,
                                                                                        TOPIC_WECHAT_SHIPPING_UPLOAD,
                                                                                        "WECHAT_SHIPPING:" + shipmentNo,
                                                                                        wxPayload,
                                                                                        Instant.now())
                                                                                        .mapEmpty();
                                                                            }))
                                                                    .map(v -> new ShipmentDetail(
                                                                            shipment, createdItems));
                                                        });
                                            }));
                            });
                                });
                    }));
        });
    }

    @Override
    public Future<List<ShipmentDetail>> listAdminOrderShipments(MallScope scope, String orderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);
            return merchantGuard.requireReadScope(scope).compose(resolved ->
                    orderRepository.findOrderByNo(pool, scope.tenantId(), normalizedOrderNo).compose(order -> {
                        if (order == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_NOT_FOUND, "orderNo",
                                    "Order not found: " + normalizedOrderNo));
                        }
                        if (!resolved.platformGlobalRead()
                                && !Objects.equals(resolved.scopedMerchantId(), order.merchantId())) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MERCHANT_SCOPE_DENIED, "orderNo",
                                    "Access denied for merchant " + order.merchantId()));
                        }
                        return shipmentRepository.listByOrderNo(pool, scope.tenantId(), normalizedOrderNo);
                    }));
        });
    }

    @Override
    public Future<List<ShipmentDetail>> listMemberOrderShipments(MallScope scope, long memberId, String orderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);
            return orderRepository.findOrderByNo(pool, scope.tenantId(), normalizedOrderNo).compose(order -> {
                if (order == null || order.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_NOT_FOUND, "orderNo",
                            "Order not found: " + normalizedOrderNo));
                }
                return shipmentRepository.listByOrderNo(pool, scope.tenantId(), normalizedOrderNo);
            });
        });
    }

    private static List<CreateShipmentItemInput> validateAndSortItems(List<CreateShipmentItemInput> rawItems) {
        require(rawItems != null && !rawItems.isEmpty(), "items", "Shipment items must not be empty");
        var seen = new HashSet<Long>();
        var list = new ArrayList<CreateShipmentItemInput>(rawItems.size());
        for (CreateShipmentItemInput item : rawItems) {
            require(item != null, "items", "Shipment item must not be null");
            require(item.orderItemId() > 0, "orderItemId", "orderItemId must be positive");
            require(item.quantity() > 0, "quantity", "quantity must be positive");
            require(seen.add(item.orderItemId()), "orderItemId",
                    "Duplicate orderItemId in shipment items: " + item.orderItemId());
            list.add(item);
        }
        list.sort(Comparator.comparingLong(CreateShipmentItemInput::orderItemId));
        return list;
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
}
