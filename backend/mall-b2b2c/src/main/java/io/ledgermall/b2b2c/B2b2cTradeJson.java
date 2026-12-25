package io.ledgermall.b2b2c;

import io.ledgermall.core.model.AdjustInventoryResult;
import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.AfterSaleDetail;
import io.ledgermall.core.model.AfterSaleItem;
import io.ledgermall.core.model.AfterSaleLog;
import io.ledgermall.core.model.CouponTemplate;
import io.ledgermall.core.model.FulfillmentType;
import io.ledgermall.core.model.Inventory;
import io.ledgermall.core.model.InventoryLog;
import io.ledgermall.core.model.LogisticsTrackingResult;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MediaAsset;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderPromoAllocation;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.Shipment;
import io.ledgermall.core.model.ShipmentDetail;
import io.ledgermall.core.model.ShipmentItem;
import io.ledgermall.core.model.ShippingTemplate;
import io.ledgermall.core.model.ShippingTemplateDetail;
import io.ledgermall.core.model.ShippingTemplateRule;
import io.ledgermall.core.model.Sku;
import io.ledgermall.core.model.SkuWithStock;
import io.ledgermall.core.model.Spu;
import io.ledgermall.core.model.SpuDetail;
import io.ledgermall.core.service.MallCoreJson;
import io.ledgermall.core.spi.ObjectStoragePort.PresignedUpload;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.util.List;

final class B2b2cTradeJson {
    private B2b2cTradeJson() {}

    static JsonObject spu(Spu spu) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(spu.id()))
                .put("tenantId", spu.tenantId())
                .put("merchantId", Long.toUnsignedString(spu.merchantId()))
                .put("spuCode", spu.spuCode())
                .put("categoryId", Long.toUnsignedString(spu.categoryId()))
                .put("title", spu.title())
                .put("itemType", spu.itemType().name())
                .put("saleStatus", spu.saleStatus().name())
                .put("auditStatus", spu.auditStatus().name())
                .put("minPriceCents", spu.minPriceCents())
                .put("maxPriceCents", spu.maxPriceCents())
                .put("version", spu.version())
                .put("createdAt", B2b2cJson.utc(spu.createdAt()))
                .put("updatedAt", B2b2cJson.utc(spu.updatedAt()));
        if (spu.subtitle() != null) json.put("subtitle", spu.subtitle());
        if (spu.mainImageUrl() != null) json.put("mainImageUrl", spu.mainImageUrl());
        if (spu.auditRemark() != null) json.put("auditRemark", spu.auditRemark());
        if (spu.auditedBy() != null) json.put("auditedBy", spu.auditedBy());
        if (spu.auditedAt() != null) json.put("auditedAt", B2b2cJson.utc(spu.auditedAt()));
        if (spu.shippingTemplateId() != null) {
            json.put("shippingTemplateId", Long.toUnsignedString(spu.shippingTemplateId()));
        }
        if (spu.attributes() != null) json.put("attributes", new JsonObject(spu.attributes()));
        json.put("guarantees", MallCoreJson.guaranteeList(spu.guarantees()));
        return json;
    }

    static JsonObject spuPage(PageResult<Spu> page) {
        return B2b2cJson.page(page, B2b2cTradeJson::spu);
    }

    static JsonObject adminSku(SkuWithStock item) {
        Sku sku = item.sku();
        return new JsonObject()
                .put("id", Long.toUnsignedString(sku.id()))
                .put("tenantId", sku.tenantId())
                .put("merchantId", Long.toUnsignedString(sku.merchantId()))
                .put("spuId", Long.toUnsignedString(sku.spuId()))
                .put("skuCode", sku.skuCode())
                .put("skuName", sku.skuName())
                .put("spec", new JsonObject(sku.spec()))
                .put("specHash", sku.specHash())
                .put("salePriceCents", sku.salePriceCents())
                .put("marketPriceCents", sku.marketPriceCents())
                .put("costPriceCents", sku.costPriceCents())
                .put("weightGrams", sku.weightGrams())
                .put("warehouseCode", sku.warehouseCode())
                .put("status", sku.status().name())
                .put("availableQty", item.availableQty())
                .put("reservedQty", item.reservedQty())
                .put("soldQty", item.soldQty())
                .put("version", sku.version())
                .put("createdAt", B2b2cJson.utc(sku.createdAt()))
                .put("updatedAt", B2b2cJson.utc(sku.updatedAt()));
    }

    static JsonObject adminSpuDetail(SpuDetail detail) {
        var skus = new JsonArray();
        for (SkuWithStock sku : detail.skus()) {
            skus.add(adminSku(sku));
        }
        return new JsonObject()
                .put("spu", spu(detail.spu()))
                .put("skus", skus);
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
                .put("createdAt", B2b2cJson.utc(order.createdAt()))
                .put("updatedAt", B2b2cJson.utc(order.updatedAt()));
        if (order.receiverAddressId() != null && order.receiverAddressId() > 0L) {
            json.put("receiverAddressId", Long.toUnsignedString(order.receiverAddressId()));
        }
        if (order.receiverProvince() != null) json.put("receiverProvince", order.receiverProvince());
        if (order.receiverCity() != null) json.put("receiverCity", order.receiverCity());
        if (order.receiverDistrict() != null) json.put("receiverDistrict", order.receiverDistrict());
        if (order.receiverRegionCode() != null) json.put("receiverRegionCode", order.receiverRegionCode());
        if (order.buyerRemark() != null) json.put("buyerRemark", order.buyerRemark());
        if (order.payLedgerTxId() != null) json.put("payLedgerTxId", Long.toUnsignedString(order.payLedgerTxId()));
        if (order.settlementLedgerTxId() != null) {
            json.put("settlementLedgerTxId", Long.toUnsignedString(order.settlementLedgerTxId()));
        }
        if (order.paidAt() != null) json.put("paidAt", B2b2cJson.utc(order.paidAt()));
        if (order.completedAt() != null) json.put("completedAt", B2b2cJson.utc(order.completedAt()));
        if (order.closedAt() != null) json.put("closedAt", B2b2cJson.utc(order.closedAt()));
        if (order.closeReason() != null) json.put("closeReason", order.closeReason());
        if (order.fulfillmentType() == FulfillmentType.PICKUP && order.pickupStoreId() != null) {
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
        return B2b2cJson.page(page, B2b2cTradeJson::order);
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
                .put("createdAt", B2b2cJson.utc(item.createdAt()));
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
                .put("createdAt", B2b2cJson.utc(alloc.createdAt()));
        if (alloc.couponNo() != null) json.put("couponNo", alloc.couponNo());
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

    static JsonObject inventory(Inventory inv) {
        return new JsonObject()
                .put("skuId", Long.toUnsignedString(inv.skuId()))
                .put("tenantId", inv.tenantId())
                .put("merchantId", Long.toUnsignedString(inv.merchantId()))
                .put("warehouseCode", inv.warehouseCode())
                .put("availableQty", inv.availableQty())
                .put("reservedQty", inv.reservedQty())
                .put("soldQty", inv.soldQty())
                .put("version", inv.version())
                .put("updatedAt", B2b2cJson.utc(inv.updatedAt()));
    }

    static JsonObject adjustInventoryResult(AdjustInventoryResult result) {
        return new JsonObject()
                .put("inventory", inventory(result.inventory()))
                .put("idempotentReplay", result.idempotentReplay());
    }

    static JsonObject inventoryLog(InventoryLog log) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(log.id()))
                .put("tenantId", log.tenantId())
                .put("merchantId", Long.toUnsignedString(log.merchantId()))
                .put("skuId", Long.toUnsignedString(log.skuId()))
                .put("changeType", log.changeType().name())
                .put("idempotencyKey", log.idempotencyKey())
                .put("deltaAvailable", log.deltaAvailable())
                .put("deltaReserved", log.deltaReserved())
                .put("createdAt", B2b2cJson.utc(log.createdAt()));
        if (log.bizNo() != null) json.put("bizNo", log.bizNo());
        if (log.operatorId() != null) json.put("operatorId", Long.toUnsignedString(log.operatorId()));
        if (log.remark() != null) json.put("remark", log.remark());
        return json;
    }

    static JsonObject inventoryLogPage(PageResult<InventoryLog> page) {
        return B2b2cJson.page(page, B2b2cTradeJson::inventoryLog);
    }

    static JsonObject shippingTemplate(ShippingTemplate tpl) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(tpl.id()))
                .put("tenantId", tpl.tenantId())
                .put("merchantId", Long.toUnsignedString(tpl.merchantId()))
                .put("templateCode", tpl.templateCode())
                .put("name", tpl.name())
                .put("chargeType", tpl.chargeType().name())
                .put("freeThresholdCents", tpl.freeThresholdCents())
                .put("status", tpl.status().name())
                .put("version", tpl.version())
                .put("createdAt", B2b2cJson.utc(tpl.createdAt()))
                .put("updatedAt", B2b2cJson.utc(tpl.updatedAt()));
    }

    static JsonObject shippingTemplateRule(ShippingTemplateRule rule) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(rule.id()))
                .put("templateId", Long.toUnsignedString(rule.templateId()))
                .put("regionCode", rule.regionCode())
                .put("firstUnit", rule.firstUnit())
                .put("firstFeeCents", rule.firstFeeCents())
                .put("extraUnit", rule.extraUnit())
                .put("extraFeeCents", rule.extraFeeCents());
    }

    static JsonObject shippingTemplateDetail(ShippingTemplateDetail detail) {
        var rules = new JsonArray();
        for (ShippingTemplateRule rule : detail.rules()) {
            rules.add(shippingTemplateRule(rule));
        }
        return new JsonObject()
                .put("template", shippingTemplate(detail.template()))
                .put("rules", rules);
    }

    static JsonObject shippingTemplatePage(PageResult<ShippingTemplateDetail> page) {
        return B2b2cJson.page(page, B2b2cTradeJson::shippingTemplateDetail);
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
                .put("validFrom", B2b2cJson.utc(tpl.validFrom()))
                .put("validTo", B2b2cJson.utc(tpl.validTo()))
                .put("status", tpl.status().name())
                .put("version", tpl.version())
                .put("createdAt", B2b2cJson.utc(tpl.createdAt()))
                .put("updatedAt", B2b2cJson.utc(tpl.updatedAt()));
    }

    static JsonObject couponTemplatePage(PageResult<CouponTemplate> page) {
        return B2b2cJson.page(page, B2b2cTradeJson::couponTemplate);
    }

    static JsonObject shipmentDetailList(List<ShipmentDetail> details) {
        var items = new JsonArray();
        for (ShipmentDetail detail : details) {
            items.add(shipmentDetail(detail));
        }
        return new JsonObject().put("items", items);
    }

    static JsonObject shipmentDetail(ShipmentDetail detail) {
        Shipment s = detail.shipment();
        var sJson = new JsonObject()
                .put("id", Long.toUnsignedString(s.id()))
                .put("tenantId", s.tenantId())
                .put("shipmentNo", s.shipmentNo())
                .put("orderId", Long.toUnsignedString(s.orderId()))
                .put("orderNo", s.orderNo())
                .put("merchantId", Long.toUnsignedString(s.merchantId()))
                .put("carrierCode", s.carrierCode())
                .put("carrierName", s.carrierName())
                .put("trackingNo", s.trackingNo())
                .put("status", s.status().name())
                .put("shippedAt", B2b2cJson.utc(s.shippedAt()))
                .put("createdAt", B2b2cJson.utc(s.createdAt()));
        if (s.remark() != null) sJson.put("remark", s.remark());
        if (s.shippedBy() != null) sJson.put("shippedBy", Long.toUnsignedString(s.shippedBy()));
        if (s.deliveredAt() != null) sJson.put("deliveredAt", B2b2cJson.utc(s.deliveredAt()));
        if (s.lastTrackedAt() != null) sJson.put("lastTrackedAt", B2b2cJson.utc(s.lastTrackedAt()));
        var items = new JsonArray();
        for (ShipmentItem item : detail.items()) {
            items.add(new JsonObject()
                    .put("id", Long.toUnsignedString(item.id()))
                    .put("shipmentId", Long.toUnsignedString(item.shipmentId()))
                    .put("shipmentNo", item.shipmentNo())
                    .put("orderId", Long.toUnsignedString(item.orderId()))
                    .put("orderItemId", Long.toUnsignedString(item.orderItemId()))
                    .put("skuId", Long.toUnsignedString(item.skuId()))
                    .put("quantity", item.quantity())
                    .put("createdAt", B2b2cJson.utc(item.createdAt())));
        }
        return new JsonObject().put("shipment", sJson).put("items", items);
    }

    static JsonObject afterSale(AfterSale as) {
        var evidence = new JsonArray();
        for (String url : as.evidenceUrls()) {
            evidence.add(url);
        }
        var asJson = new JsonObject()
                .put("id", Long.toUnsignedString(as.id()))
                .put("tenantId", as.tenantId())
                .put("afterSaleNo", as.afterSaleNo())
                .put("idempotencyKey", as.idempotencyKey())
                .put("orderId", Long.toUnsignedString(as.orderId()))
                .put("orderNo", as.orderNo())
                .put("payOrderNo", as.payOrderNo())
                .put("memberId", Long.toUnsignedString(as.memberId()))
                .put("merchantId", Long.toUnsignedString(as.merchantId()))
                .put("afterSaleType", as.afterSaleType().name())
                .put("status", as.status().name())
                .put("reasonCode", as.reasonCode())
                .put("evidenceUrls", evidence)
                .put("orderSettledSnapshot", as.orderSettledSnapshot())
                .put("refundGoodsCents", as.refundGoodsCents())
                .put("refundShippingCents", as.refundShippingCents())
                .put("refundBuyerCents", as.refundBuyerCents())
                .put("refundPlatformPromoCents", as.refundPlatformPromoCents())
                .put("refundMerchantPromoCents", as.refundMerchantPromoCents())
                .put("refundCommissionCents", as.refundCommissionCents())
                .put("payableDeductCents", as.payableDeductCents())
                .put("receivableAdvanceCents", as.receivableAdvanceCents())
                .put("receivableAdvanceFlag", as.receivableAdvanceFlag())
                .put("restockOnRefund", as.restockOnRefund())
                .put("version", as.version())
                .put("createdAt", B2b2cJson.utc(as.createdAt()))
                .put("updatedAt", B2b2cJson.utc(as.updatedAt()));
        if (as.refundNo() != null) asJson.put("refundNo", as.refundNo());
        if (as.description() != null) asJson.put("description", as.description());
        if (as.returnCarrierCode() != null) asJson.put("returnCarrierCode", as.returnCarrierCode());
        if (as.returnTrackingNo() != null) asJson.put("returnTrackingNo", as.returnTrackingNo());
        if (as.returnShippedAt() != null) asJson.put("returnShippedAt", B2b2cJson.utc(as.returnShippedAt()));
        if (as.merchantReviewedBy() != null) {
            asJson.put("merchantReviewedBy", Long.toUnsignedString(as.merchantReviewedBy()));
        }
        if (as.merchantReviewedAt() != null) asJson.put("merchantReviewedAt", B2b2cJson.utc(as.merchantReviewedAt()));
        if (as.merchantReviewRemark() != null) asJson.put("merchantReviewRemark", as.merchantReviewRemark());
        if (as.merchantDeadlineAt() != null) asJson.put("merchantDeadlineAt", B2b2cJson.utc(as.merchantDeadlineAt()));
        if (as.arbitratedBy() != null) asJson.put("arbitratedBy", Long.toUnsignedString(as.arbitratedBy()));
        if (as.arbitratedAt() != null) asJson.put("arbitratedAt", B2b2cJson.utc(as.arbitratedAt()));
        if (as.arbitrationRemark() != null) asJson.put("arbitrationRemark", as.arbitrationRemark());
        if (as.gatewayRefundNo() != null) asJson.put("gatewayRefundNo", as.gatewayRefundNo());
        if (as.refundLedgerTxId() != null) asJson.put("refundLedgerTxId", Long.toUnsignedString(as.refundLedgerTxId()));
        if (as.refundedAt() != null) asJson.put("refundedAt", B2b2cJson.utc(as.refundedAt()));
        return asJson;
    }

    static JsonObject afterSalePage(PageResult<AfterSale> page) {
        return B2b2cJson.page(page, B2b2cTradeJson::afterSale);
    }

    static JsonObject afterSaleDetail(AfterSaleDetail detail) {
        JsonObject asJson = afterSale(detail.afterSale());
        var items = new JsonArray();
        for (AfterSaleItem item : detail.items()) {
            items.add(new JsonObject()
                    .put("id", Long.toUnsignedString(item.id()))
                    .put("afterSaleId", Long.toUnsignedString(item.afterSaleId()))
                    .put("afterSaleNo", item.afterSaleNo())
                    .put("orderId", Long.toUnsignedString(item.orderId()))
                    .put("orderItemId", Long.toUnsignedString(item.orderItemId()))
                    .put("skuId", Long.toUnsignedString(item.skuId()))
                    .put("quantity", item.quantity())
                    .put("refundBuyerCents", item.refundBuyerCents())
                    .put("refundPlatformPromoCents", item.refundPlatformPromoCents())
                    .put("refundMerchantPromoCents", item.refundMerchantPromoCents())
                    .put("createdAt", B2b2cJson.utc(item.createdAt())));
        }
        var logs = new JsonArray();
        for (AfterSaleLog log : detail.logs()) {
            var logJson = new JsonObject()
                    .put("id", Long.toUnsignedString(log.id()))
                    .put("afterSaleId", Long.toUnsignedString(log.afterSaleId()))
                    .put("afterSaleNo", log.afterSaleNo())
                    .put("toStatus", log.toStatus().name())
                    .put("action", log.action())
                    .put("actorType", log.actorType().name())
                    .put("createdAt", B2b2cJson.utc(log.createdAt()));
            if (log.fromStatus() != null) logJson.put("fromStatus", log.fromStatus().name());
            if (log.actorId() != null) logJson.put("actorId", Long.toUnsignedString(log.actorId()));
            if (log.remark() != null) logJson.put("remark", log.remark());
            logs.add(logJson);
        }
        return new JsonObject()
                .put("afterSale", asJson)
                .put("items", items)
                .put("logs", logs)
                .put("idempotentReplay", detail.idempotentReplay());
    }

    static JsonObject presignedUpload(PresignedUpload upload) {
        return MallCoreJson.presignedUpload(upload);
    }

    static JsonObject mediaAsset(MediaAsset asset) {
        return MallCoreJson.mediaAsset(asset);
    }

    static JsonObject logisticsTracks(LogisticsTrackingResult res) {
        return MallCoreJson.logisticsTracks(res);
    }
}
