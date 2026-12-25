package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.GroupBuyCheckoutPlan;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MemberAddress;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderPreviewResult;
import io.ledgermall.core.model.OrderPromoAllocation;
import io.ledgermall.core.model.PickupModels;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.model.PayOrderStatus;
import io.ledgermall.core.model.SeckillActivity;
import io.ledgermall.core.model.SeckillItem;
import io.ledgermall.core.model.UserCoupon;
import io.ledgermall.core.service.ShippingFeeCalculator;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.PaymentGateway.PaymentInitiation;
import io.ledgermall.core.spi.PromoAllocationStrategy.StackedLayerAllocation;
import io.ledgermall.core.spi.SettlementStrategy.SettlementLeg;
import io.ledgermall.core.spi.SettlementStrategy.SettlementPlan;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.ledgermall.core.internal.MallSql.require;
import static io.ledgermall.core.internal.MallSql.requireNonBlank;

/**
 * Package-private shared queries, validation helpers, and planning records for {@link DefaultOrderService}.
 */
final class OrderSupport {

    private final Pool pool;
    private final OrderRepository repository;
    private final MemberAddressRepository addressRepository;
    private final MallOutboxPort outboxPort;

    OrderSupport(Pool pool,
                 OrderRepository repository,
                 MemberAddressRepository addressRepository,
                 MallOutboxPort outboxPort) {
        this.pool = pool;
        this.repository = repository;
        this.addressRepository = addressRepository;
        this.outboxPort = outboxPort;
    }

    Future<PayOrderAndOrders> loadPayOrderAndOrders(String tenantId, String payOrderNo) {
        return repository.findPayOrderByNo(pool, tenantId, payOrderNo).compose(payOrder -> {
            if (payOrder == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo", "PayOrder not found: " + payOrderNo));
            }
            return repository.findOrdersByPayOrderNo(pool, tenantId, payOrderNo)
                    .map(orders -> new PayOrderAndOrders(payOrder, orders));
        });
    }

    Future<PayOrderAndDetails> loadPayOrderAndDetails(String tenantId, String payOrderNo) {
        return repository.findPayOrderByNo(pool, tenantId, payOrderNo).compose(payOrder -> {
            if (payOrder == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.PAY_ORDER_NOT_FOUND, "payOrderNo", "PayOrder not found: " + payOrderNo));
            }
            return loadPayOrderDetails(tenantId, payOrder)
                    .map(details -> new PayOrderAndDetails(payOrder, details));
        });
    }

    Future<List<OrderDetail>> loadPayOrderDetails(String tenantId, PayOrder payOrder) {
        return repository.findOrdersByPayOrderNo(pool, tenantId, payOrder.payOrderNo()).compose(orders -> {
            if (orders.isEmpty()) {
                return Future.succeededFuture(List.of());
            }
            List<Long> orderIds = orders.stream().map(MallOrder::id).toList();
            return Future.all(
                            repository.findItemsByOrderIds(pool, tenantId, orderIds),
                            repository.findPromosByPayOrderNo(pool, tenantId, payOrder.payOrderNo()))
                    .map(all -> {
                        Map<Long, List<OrderItem>> itemsByOrder = all.resultAt(0);
                        Map<String, List<OrderPromoAllocation>> promosByOrderNo = all.resultAt(1);
                        var details = new ArrayList<OrderDetail>(orders.size());
                        for (MallOrder order : orders) {
                            details.add(new OrderDetail(
                                    order,
                                    itemsByOrder.getOrDefault(order.id(), List.of()),
                                    promosByOrderNo.getOrDefault(order.orderNo(), List.of())));
                        }
                        return details;
                    });
        });
    }

    Future<OrderDetail> loadOrderDetail(String tenantId, MallOrder order) {
        return loadOrderDetail(pool, tenantId, order);
    }

    Future<OrderDetail> loadOrderDetail(SqlClient client, String tenantId, MallOrder order) {
        return Future.all(
                        repository.findItemsByOrderId(client, tenantId, order.id()),
                        repository.findPromosByOrderNo(client, tenantId, order.orderNo()))
                .map(all -> new OrderDetail(order, all.resultAt(0), all.resultAt(1)));
    }

    Future<AddressSnapshot> resolveAddressSnapshot(String tenantId, long memberId, Long addressId,
                                                   String rawName, String rawMobile, String rawAddress,
                                                   String rawProvince, String rawCity, String rawDistrict,
                                                   String explicitRegionCode, boolean requireAddressFields) {
        if (addressId != null) {
            if (addressId <= 0L) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "addressId", "addressId must be positive"));
            }
            return addressRepository.findActiveById(pool, tenantId, memberId, addressId).map(addr -> {
                if (addr == null) {
                    throw new MallException(MallErrorCode.ADDRESS_NOT_FOUND, "addressId",
                            "Shipping address not found: " + addressId);
                }
                var candidates = new ArrayList<String>();
                if (explicitRegionCode != null) {
                    candidates.add(explicitRegionCode);
                }
                if (!addr.districtCode().isBlank()) candidates.add(addr.districtCode());
                if (!addr.cityCode().isBlank()) candidates.add(addr.cityCode());
                if (!addr.provinceCode().isBlank()) candidates.add(addr.provinceCode());
                String effectiveRegion = explicitRegionCode != null
                        ? explicitRegionCode
                        : addr.preferredRegionCode();
                return new AddressSnapshot(
                        addr.id(),
                        addr.receiverName(),
                        addr.receiverMobile(),
                        addr.fullAddress(),
                        addr.provinceName(),
                        addr.cityName(),
                        addr.districtName(),
                        effectiveRegion,
                        List.copyOf(candidates));
            });
        }
        List<String> candidates = explicitRegionCode == null ? List.of() : List.of(explicitRegionCode);
        if (!requireAddressFields) {
            return Future.succeededFuture(new AddressSnapshot(
                    null, null, null, null, null, null, null, explicitRegionCode, candidates));
        }
        String receiverName = requireNonBlank(rawName, "receiverName", 64);
        String receiverMobile = requireNonBlank(rawMobile, "receiverMobile", 32);
        String receiverAddress = requireNonBlank(rawAddress, "receiverAddress", 512);
        String province = normalizeOptional(rawProvince, "receiverProvince", 100);
        String city = normalizeOptional(rawCity, "receiverCity", 100);
        String district = normalizeOptional(rawDistrict, "receiverDistrict", 100);
        return Future.succeededFuture(new AddressSnapshot(
                null, receiverName, receiverMobile, receiverAddress,
                province, city, district, explicitRegionCode, candidates));
    }

    Future<Void> publishPaidOutbox(SqlConnection conn, String tenantId, PayOrder payOrder) {
        String payloadJson = new JsonObject()
                .put("tenantId", tenantId)
                .put("payOrderNo", payOrder.payOrderNo())
                .put("payChannel", payOrder.payChannel())
                .put("payAmountCents", payOrder.payAmountCents())
                .encode();
        return outboxPort.publish(conn, DefaultOrderService.TOPIC_ORDER_PAID,
                "ORDER_PAID:" + payOrder.payOrderNo(), payloadJson, Instant.now()).mapEmpty();
    }

    static PaymentInitiation reconstructInitiation(PayOrder payOrder) {
        if (payOrder.status() != PayOrderStatus.UNPAID) {
            return null;
        }
        if (payOrder.payUrl() == null && payOrder.paymentParams() == null) {
            return null;
        }
        String gwOrderNo = (payOrder.gatewayOrderNo() != null && !payOrder.gatewayOrderNo().isBlank())
                ? payOrder.gatewayOrderNo()
                : payOrder.payOrderNo();
        String payUrl = payOrder.payUrl() != null ? payOrder.payUrl() : "";
        return new PaymentInitiation(payOrder.payChannel(), gwOrderNo, payUrl, payOrder.paymentParams());
    }

    static List<AccountSpec> collectAccountSpecs(List<SettlementPlan> plans, String currency,
                                                 Long buyerMemberIdForHold) {
        var unique = new LinkedHashMap<String, AccountSpec>();
        if (buyerMemberIdForHold != null) {
            var buyerSpec = new AccountSpec("BUYER_BALANCE", buyerMemberIdForHold, currency);
            unique.put(buyerSpec.key(), buyerSpec);
        }
        for (SettlementPlan plan : plans) {
            for (SettlementLeg leg : plan.legs()) {
                var spec = new AccountSpec(leg.accountRole(), leg.ledgerOwnerId(), currency);
                unique.putIfAbsent(spec.key(), spec);
            }
        }
        return List.copyOf(unique.values());
    }

    static String normalizeRegionCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return ShippingFeeCalculator.DEFAULT_REGION;
        }
        String trimmed = raw.strip();
        require(trimmed.codePointCount(0, trimmed.length()) <= 32,
                "receiverRegionCode", "receiverRegionCode exceeds 32 characters");
        return trimmed;
    }

    static String normalizePayChannel(String raw) {
        if (raw == null || raw.isBlank()) {
            return DefaultOrderService.DEFAULT_PAY_CHANNEL;
        }
        String trimmed = raw.strip();
        require(trimmed.length() <= 32, "payChannel", "payChannel exceeds 32 characters");
        return trimmed;
    }

    static String normalizeOptional(String value, String field, int maxLength) {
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

    record SeckillLinePlan(SeckillActivity activity, SeckillItem item, int quantity) {}

    record SeckillCheckoutPlan(SeckillActivity activity, List<SeckillLinePlan> lines) {}

    record CheckoutPlan(OrderPreviewResult preview, List<UserCoupon> coupons,
                        Map<Long, List<StackedLayerAllocation>> layerAllocationsBySku,
                        SeckillCheckoutPlan seckillPlan,
                        GroupBuyCheckoutPlan groupBuyPlan,
                        PickupModels.StoreSnapshot pickupStore) {}

    record AddressSnapshot(
            Long addressId,
            String receiverName,
            String receiverMobile,
            String receiverAddress,
            String province,
            String city,
            String district,
            String regionCode,
            List<String> candidateRegionCodes) {}

    record PayOrderAndOrders(PayOrder payOrder, List<MallOrder> orders) {}

    record PayOrderAndDetails(PayOrder payOrder, List<OrderDetail> details) {}
}
