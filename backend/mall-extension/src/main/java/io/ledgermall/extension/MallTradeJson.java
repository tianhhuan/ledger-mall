package io.ledgermall.extension;

import io.ledgermall.core.model.CartItem;
import io.ledgermall.core.model.CartView;
import io.ledgermall.core.model.CouponTemplate;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderPreviewGroup;
import io.ledgermall.core.model.OrderPreviewLine;
import io.ledgermall.core.model.OrderPreviewResult;
import io.ledgermall.core.model.OrderPromoAllocation;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.model.PayOrderDetail;
import io.ledgermall.core.model.PickupModels;
import io.ledgermall.core.model.PaymentCallbackResult;
import io.ledgermall.core.model.PlaceOrderResult;
import io.ledgermall.core.model.UserCoupon;
import io.ledgermall.core.spi.PaymentGateway;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.util.List;

final class MallTradeJson {
    private MallTradeJson() {}

    static JsonObject cartView(CartView cart) {
        var items = new JsonArray();
        for (CartItem item : cart.items()) {
            items.add(cartItem(item));
        }
        return new JsonObject()
                .put("memberId", Long.toUnsignedString(cart.memberId()))
                .put("items", items)
                .put("selectedSubtotalCents", cart.selectedSubtotalCents())
                .put("selectedTotalQty", cart.selectedTotalQty());
    }

    static JsonObject cartItem(CartItem item) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(item.id()))
                .put("skuId", Long.toUnsignedString(item.skuId()))
                .put("spuId", Long.toUnsignedString(item.spuId()))
                .put("merchantId", Long.toUnsignedString(item.merchantId()))
                .put("spuTitle", item.spuTitle())
                .put("skuName", item.skuName())
                .put("spec", new JsonObject(item.spec()))
                .put("unitPriceCents", item.unitPriceCents())
                .put("quantity", item.quantity())
                .put("selected", item.selected())
                .put("availableQty", item.availableQty())
                .put("available", item.available())
                .put("version", item.version())
                .put("createdAt", MallJson.utc(item.createdAt()))
                .put("updatedAt", MallJson.utc(item.updatedAt()));
    }

    static JsonObject couponTemplate(CouponTemplate tpl) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(tpl.id()))
                .put("tenantId", tpl.tenantId())
                .put("merchantId", Long.toUnsignedString(tpl.merchantId()))
                .put("templateCode", tpl.templateCode())
                .put("name", tpl.name())
                .put("discountType", tpl.discountType().name())
                .put("fundingParty", tpl.fundingParty().name())
                .put("platformShareBps", tpl.platformShareBps())
                .put("thresholdCents", tpl.thresholdCents())
                .put("discountValue", tpl.discountValue())
                .put("maxDiscountCents", tpl.maxDiscountCents())
                .put("totalQuota", tpl.totalQuota())
                .put("issuedQty", tpl.issuedQty())
                .put("perMemberLimit", tpl.perMemberLimit())
                .put("validFrom", MallJson.utc(tpl.validFrom()))
                .put("validTo", MallJson.utc(tpl.validTo()))
                .put("status", tpl.status().name())
                .put("version", tpl.version())
                .put("createdAt", MallJson.utc(tpl.createdAt()))
                .put("updatedAt", MallJson.utc(tpl.updatedAt()));
    }

    static JsonObject couponTemplatePage(PageResult<CouponTemplate> page) {
        return MallJson.page(page, MallTradeJson::couponTemplate);
    }

    static JsonObject userCoupon(UserCoupon uc) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(uc.id()))
                .put("tenantId", uc.tenantId())
                .put("couponNo", uc.couponNo())
                .put("templateId", Long.toUnsignedString(uc.templateId()))
                .put("memberId", Long.toUnsignedString(uc.memberId()))
                .put("merchantId", Long.toUnsignedString(uc.merchantId()))
                .put("fundingParty", uc.fundingParty().name())
                .put("platformShareBps", uc.platformShareBps())
                .put("discountType", uc.discountType().name())
                .put("thresholdCents", uc.thresholdCents())
                .put("discountValue", uc.discountValue())
                .put("maxDiscountCents", uc.maxDiscountCents())
                .put("templateName", uc.templateName())
                .put("status", uc.status().name())
                .put("validFrom", MallJson.utc(uc.validFrom()))
                .put("validTo", MallJson.utc(uc.validTo()))
                .put("version", uc.version())
                .put("createdAt", MallJson.utc(uc.createdAt()))
                .put("updatedAt", MallJson.utc(uc.updatedAt()));
        if (uc.lockedPayOrderNo() != null) {
            json.put("lockedPayOrderNo", uc.lockedPayOrderNo());
        }
        if (uc.usedPayOrderNo() != null) {
            json.put("usedPayOrderNo", uc.usedPayOrderNo());
        }
        if (uc.lockedAt() != null) {
            json.put("lockedAt", MallJson.utc(uc.lockedAt()));
        }
        if (uc.usedAt() != null) {
            json.put("usedAt", MallJson.utc(uc.usedAt()));
        }
        return json;
    }

    static JsonObject userCouponList(List<UserCoupon> list) {
        var items = new JsonArray();
        for (UserCoupon uc : list) {
            items.add(userCoupon(uc));
        }
        return new JsonObject().put("items", items);
    }

    static JsonObject orderPreview(OrderPreviewResult preview) {
        var groups = new JsonArray();
        for (OrderPreviewGroup group : preview.groups()) {
            var lines = new JsonArray();
            for (OrderPreviewLine line : group.lines()) {
                lines.add(new JsonObject()
                        .put("skuId", Long.toUnsignedString(line.skuId()))
                        .put("spuId", Long.toUnsignedString(line.spuId()))
                        .put("merchantId", Long.toUnsignedString(line.merchantId()))
                        .put("spuTitle", line.spuTitle())
                        .put("skuName", line.skuName())
                        .put("spec", new JsonObject(line.spec()))
                        .put("itemType", line.itemType().name())
                        .put("warehouseCode", line.warehouseCode())
                        .put("unitPriceCents", line.unitPriceCents())
                        .put("quantity", line.quantity())
                        .put("lineSubtotalCents", line.lineSubtotalCents())
                        .put("totalDiscountCents", line.totalDiscountCents())
                        .put("platformDiscountCents", line.platformDiscountCents())
                        .put("merchantDiscountCents", line.merchantDiscountCents())
                        .put("payableAmountCents", line.payableAmountCents()));
            }
            groups.add(new JsonObject()
                    .put("merchantId", Long.toUnsignedString(group.merchantId()))
                    .put("goodsAmountCents", group.goodsAmountCents())
                    .put("shippingAmountCents", group.shippingAmountCents())
                    .put("totalDiscountCents", group.totalDiscountCents())
                    .put("platformDiscountCents", group.platformDiscountCents())
                    .put("merchantDiscountCents", group.merchantDiscountCents())
                    .put("payableAmountCents", group.payableAmountCents())
                    .put("lines", lines));
        }
        var json = new JsonObject()
                .put("currency", preview.currency())
                .put("goodsAmountCents", preview.goodsAmountCents())
                .put("shippingAmountCents", preview.shippingAmountCents())
                .put("totalDiscountCents", preview.totalDiscountCents())
                .put("platformDiscountCents", preview.platformDiscountCents())
                .put("merchantDiscountCents", preview.merchantDiscountCents())
                .put("payAmountCents", preview.payAmountCents())
                .put("couponNos", new JsonArray(preview.couponNos()))
                .put("pointsUsed", preview.pointsUsed())
                .put("pointsDiscountCents", preview.pointsDiscountCents())
                .put("fulfillmentType", preview.fulfillmentType())
                .put("groups", groups);
        if (preview.couponNo() != null) {
            json.put("couponNo", preview.couponNo());
        }
        if (preview.pickupStore() != null) {
            json.put("pickupStore", pickupStoreSnapshot(preview.pickupStore()));
        }
        return json;
    }

    static JsonObject pickupStoreSnapshot(PickupModels.StoreSnapshot snapshot) {
        var hours = new JsonArray();
        for (PickupModels.BusinessHours h : snapshot.businessHours()) {
            hours.add(new JsonObject()
                    .put("dayOfWeek", h.dayOfWeek())
                    .put("openTime", h.openTime())
                    .put("closeTime", h.closeTime())
                    .put("closed", h.closed()));
        }
        return new JsonObject()
                .put("storeId", Long.toUnsignedString(snapshot.storeId()))
                .put("storeNo", snapshot.storeNo())
                .put("merchantId", Long.toUnsignedString(snapshot.merchantId()))
                .put("name", snapshot.name())
                .put("contactName", snapshot.contactName())
                .put("contactMobile", snapshot.contactMobile())
                .put("provinceName", snapshot.provinceName())
                .put("cityName", snapshot.cityName())
                .put("districtName", snapshot.districtName())
                .put("detailAddress", snapshot.detailAddress())
                .put("regionCode", snapshot.regionCode())
                .put("businessHours", hours);
    }

    static JsonObject payOrder(PayOrder payOrder) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(payOrder.id()))
                .put("tenantId", payOrder.tenantId())
                .put("payOrderNo", payOrder.payOrderNo())
                .put("idempotencyKey", payOrder.idempotencyKey())
                .put("memberId", Long.toUnsignedString(payOrder.memberId()))
                .put("currency", payOrder.currency())
                .put("goodsAmountCents", payOrder.goodsAmountCents())
                .put("shippingAmountCents", payOrder.shippingAmountCents())
                .put("totalDiscountCents", payOrder.totalDiscountCents())
                .put("platformDiscountCents", payOrder.platformDiscountCents())
                .put("merchantDiscountCents", payOrder.merchantDiscountCents())
                .put("payAmountCents", payOrder.payAmountCents())
                .put("payChannel", payOrder.payChannel())
                .put("orderType", payOrder.orderType())
                .put("couponNos", new JsonArray(payOrder.couponNos()))
                .put("pointsUsed", payOrder.pointsUsed())
                .put("pointsDiscountCents", payOrder.pointsDiscountCents())
                .put("status", payOrder.status().name())
                .put("expiresAt", MallJson.utc(payOrder.expiresAt()))
                .put("version", payOrder.version())
                .put("createdAt", MallJson.utc(payOrder.createdAt()))
                .put("updatedAt", MallJson.utc(payOrder.updatedAt()));
        if (payOrder.tradeType() != null) {
            json.put("tradeType", payOrder.tradeType());
        }
        if (payOrder.gatewayTradeNo() != null) {
            json.put("gatewayTradeNo", payOrder.gatewayTradeNo());
        }
        if (payOrder.gatewayOrderNo() != null) {
            json.put("gatewayOrderNo", payOrder.gatewayOrderNo());
        }
        if (payOrder.payUrl() != null) {
            json.put("payUrl", payOrder.payUrl());
        }
        if (payOrder.paymentParams() != null) {
            json.put("paymentParams", new JsonObject(payOrder.paymentParams()));
        }
        if (payOrder.ledgerHoldId() != null) {
            json.put("ledgerHoldId", payOrder.ledgerHoldId());
        }
        if (payOrder.ledgerTxId() != null) {
            json.put("ledgerTxId", Long.toUnsignedString(payOrder.ledgerTxId()));
        }
        if (payOrder.couponNo() != null) {
            json.put("couponNo", payOrder.couponNo());
        }
        if (payOrder.seckillActivityId() != null) {
            json.put("seckillActivityId", Long.toUnsignedString(payOrder.seckillActivityId()));
        }
        if (payOrder.paidAt() != null) {
            json.put("paidAt", MallJson.utc(payOrder.paidAt()));
        }
        if (payOrder.closedAt() != null) {
            json.put("closedAt", MallJson.utc(payOrder.closedAt()));
        }
        if (payOrder.closeReason() != null) {
            json.put("closeReason", payOrder.closeReason());
        }
        if (payOrder.lastQueriedAt() != null) {
            json.put("lastQueriedAt", MallJson.utc(payOrder.lastQueriedAt()));
        }
        return json;
    }

    static JsonObject payOrderDetail(PayOrderDetail detail) {
        var orders = new JsonArray();
        for (MallOrder o : detail.orders()) {
            orders.add(order(o));
        }
        var json = new JsonObject()
                .put("payOrder", payOrder(detail.payOrder()))
                .put("orders", orders);
        if (detail.paymentInitiation() != null) {
            json.put("paymentInitiation", paymentInitiation(detail.paymentInitiation()));
        }
        return json;
    }

    static JsonObject order(MallOrder order) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(order.id()))
                .put("tenantId", order.tenantId())
                .put("orderNo", order.orderNo())
                .put("payOrderId", Long.toUnsignedString(order.payOrderId()))
                .put("payOrderNo", order.payOrderNo())
                .put("memberId", Long.toUnsignedString(order.memberId()))
                .put("merchantId", Long.toUnsignedString(order.merchantId()))
                .put("fulfillmentType", order.fulfillmentType().name())
                .put("goodsAmountCents", order.goodsAmountCents())
                .put("shippingAmountCents", order.shippingAmountCents())
                .put("totalDiscountCents", order.totalDiscountCents())
                .put("platformDiscountCents", order.platformDiscountCents())
                .put("merchantDiscountCents", order.merchantDiscountCents())
                .put("payableAmountCents", order.payableAmountCents())
                .put("refundedAmountCents", order.refundedAmountCents())
                .put("shippingRefundedCents", order.shippingRefundedCents())
                .put("settledPlatformPromoCents", order.settledPlatformPromoCents())
                .put("settledCommissionCents", order.settledCommissionCents())
                .put("refundedPlatformPromoCents", order.refundedPlatformPromoCents())
                .put("refundedCommissionCents", order.refundedCommissionCents())
                .put("status", order.status().name())
                .put("receiverName", order.receiverName())
                .put("receiverMobile", order.receiverMobile())
                .put("receiverAddress", order.receiverAddress())
                .put("version", order.version())
                .put("createdAt", MallJson.utc(order.createdAt()))
                .put("updatedAt", MallJson.utc(order.updatedAt()));
        if (order.receiverAddressId() != null && order.receiverAddressId() > 0L) {
            json.put("receiverAddressId", Long.toUnsignedString(order.receiverAddressId()));
        }
        if (order.receiverProvince() != null) {
            json.put("receiverProvince", order.receiverProvince());
        }
        if (order.receiverCity() != null) {
            json.put("receiverCity", order.receiverCity());
        }
        if (order.receiverDistrict() != null) {
            json.put("receiverDistrict", order.receiverDistrict());
        }
        if (order.receiverRegionCode() != null) {
            json.put("receiverRegionCode", order.receiverRegionCode());
        }
        if (order.buyerRemark() != null) {
            json.put("buyerRemark", order.buyerRemark());
        }
        if (order.payLedgerTxId() != null) {
            json.put("payLedgerTxId", Long.toUnsignedString(order.payLedgerTxId()));
        }
        if (order.settlementLedgerTxId() != null) {
            json.put("settlementLedgerTxId", Long.toUnsignedString(order.settlementLedgerTxId()));
        }
        if (order.paidAt() != null) {
            json.put("paidAt", MallJson.utc(order.paidAt()));
        }
        if (order.completedAt() != null) {
            json.put("completedAt", MallJson.utc(order.completedAt()));
        }
        if (order.closedAt() != null) {
            json.put("closedAt", MallJson.utc(order.closedAt()));
        }
        if (order.closeReason() != null) {
            json.put("closeReason", order.closeReason());
        }
        if (order.fulfillmentType() == io.ledgermall.core.model.FulfillmentType.PICKUP
                && order.pickupStoreId() != null) {
            var hours = new JsonArray();
            if (order.pickupStoreBusinessHoursJson() != null
                    && !order.pickupStoreBusinessHoursJson().isBlank()) {
                try {
                    hours = new JsonArray(order.pickupStoreBusinessHoursJson());
                } catch (RuntimeException ignored) {
                    hours = new JsonArray();
                }
            }
            json.put("pickupStore", new JsonObject()
                    .put("storeId", Long.toUnsignedString(order.pickupStoreId()))
                    .put("storeNo", order.pickupStoreNo())
                    .put("merchantId", Long.toUnsignedString(
                            order.pickupStoreMerchantId() == null ? 0L : order.pickupStoreMerchantId()))
                    .put("name", order.pickupStoreName())
                    .put("contactName", order.pickupStoreContactName())
                    .put("contactMobile", order.pickupStoreContactMobile())
                    .put("provinceName", order.receiverProvince() == null ? "" : order.receiverProvince())
                    .put("cityName", order.receiverCity() == null ? "" : order.receiverCity())
                    .put("districtName", order.receiverDistrict() == null ? "" : order.receiverDistrict())
                    .put("detailAddress", order.receiverAddress() == null ? order.pickupStoreAddress() : order.receiverAddress())
                    .put("regionCode", order.pickupStoreRegionCode() == null ? "DEFAULT" : order.pickupStoreRegionCode())
                    .put("businessHours", hours));
        }
        return json;
    }

    static JsonObject orderPage(PageResult<MallOrder> page) {
        return MallJson.page(page, MallTradeJson::order);
    }

    static JsonObject orderItem(OrderItem item) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(item.id()))
                .put("orderId", Long.toUnsignedString(item.orderId()))
                .put("orderNo", item.orderNo())
                .put("payOrderNo", item.payOrderNo())
                .put("merchantId", Long.toUnsignedString(item.merchantId()))
                .put("spuId", Long.toUnsignedString(item.spuId()))
                .put("skuId", Long.toUnsignedString(item.skuId()))
                .put("spuTitle", item.spuTitle())
                .put("skuName", item.skuName())
                .put("specSnapshot", new JsonObject(item.specSnapshot()))
                .put("itemType", item.itemType().name())
                .put("warehouseCode", item.warehouseCode())
                .put("unitPriceCents", item.unitPriceCents())
                .put("quantity", item.quantity())
                .put("lineSubtotalCents", item.lineSubtotalCents())
                .put("totalDiscountCents", item.totalDiscountCents())
                .put("platformDiscountCents", item.platformDiscountCents())
                .put("merchantDiscountCents", item.merchantDiscountCents())
                .put("payableAmountCents", item.payableAmountCents())
                .put("shippedQty", item.shippedQty())
                .put("refundedQty", item.refundedQty())
                .put("refundedAmountCents", item.refundedAmountCents())
                .put("refundedPlatformDiscountCents", item.refundedPlatformDiscountCents())
                .put("refundedMerchantDiscountCents", item.refundedMerchantDiscountCents())
                .put("createdAt", MallJson.utc(item.createdAt()));
    }

    static JsonObject orderPromoAllocation(OrderPromoAllocation alloc) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(alloc.id()))
                .put("payOrderNo", alloc.payOrderNo())
                .put("orderNo", alloc.orderNo())
                .put("orderItemId", Long.toUnsignedString(alloc.orderItemId()))
                .put("merchantId", Long.toUnsignedString(alloc.merchantId()))
                .put("promoType", alloc.promoType())
                .put("promoId", Long.toUnsignedString(alloc.promoId()))
                .put("fundingParty", alloc.fundingParty().name())
                .put("platformShareBps", alloc.platformShareBps())
                .put("totalDiscountCents", alloc.totalDiscountCents())
                .put("platformBearCents", alloc.platformBearCents())
                .put("merchantBearCents", alloc.merchantBearCents())
                .put("createdAt", MallJson.utc(alloc.createdAt()));
        if (alloc.couponNo() != null) {
            json.put("couponNo", alloc.couponNo());
        }
        return json;
    }

    static JsonObject orderDetail(OrderDetail detail) {
        var items = new JsonArray();
        for (OrderItem item : detail.items()) {
            items.add(orderItem(item));
        }
        var promos = new JsonArray();
        for (OrderPromoAllocation alloc : detail.promoAllocations()) {
            promos.add(orderPromoAllocation(alloc));
        }
        return new JsonObject()
                .put("order", order(detail.order()))
                .put("items", items)
                .put("promoAllocations", promos);
    }

    static JsonObject paymentInitiation(PaymentGateway.PaymentInitiation init) {
        return new JsonObject()
                .put("payChannel", init.payChannel())
                .put("gatewayOrderNo", init.gatewayOrderNo())
                .put("payUrl", init.payUrl())
                .put("extraParams", new JsonObject(init.extraParams()));
    }

    static JsonObject placeOrderResult(PlaceOrderResult result) {
        var orders = new JsonArray();
        for (OrderDetail detail : result.orders()) {
            orders.add(orderDetail(detail));
        }
        var json = new JsonObject()
                .put("payOrder", payOrder(result.payOrder()))
                .put("orders", orders)
                .put("idempotentReplay", result.idempotentReplay());
        if (result.paymentInitiation() != null) {
            json.put("paymentInitiation", paymentInitiation(result.paymentInitiation()));
        }
        return json;
    }

    static JsonObject paymentCallbackResult(PaymentCallbackResult result) {
        var orders = new JsonArray();
        for (MallOrder o : result.orders()) {
            orders.add(order(o));
        }
        return new JsonObject()
                .put("payOrder", payOrder(result.payOrder()))
                .put("orders", orders)
                .put("idempotentReplay", result.idempotentReplay());
    }
}
