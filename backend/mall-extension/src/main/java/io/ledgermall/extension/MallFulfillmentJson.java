package io.ledgermall.extension;

import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.AfterSaleDetail;
import io.ledgermall.core.model.AfterSaleItem;
import io.ledgermall.core.model.AfterSaleLog;
import io.ledgermall.core.model.LogisticsTrackingResult;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.Shipment;
import io.ledgermall.core.model.ShipmentDetail;
import io.ledgermall.core.model.ShipmentItem;
import io.ledgermall.core.model.ShippingTemplate;
import io.ledgermall.core.model.ShippingTemplateDetail;
import io.ledgermall.core.model.ShippingTemplateRule;
import io.ledgermall.core.service.MallCoreJson;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.util.List;

final class MallFulfillmentJson {
    private MallFulfillmentJson() {}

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
                .put("createdAt", MallJson.utc(tpl.createdAt()))
                .put("updatedAt", MallJson.utc(tpl.updatedAt()));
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
        return MallJson.page(page, MallFulfillmentJson::shippingTemplateDetail);
    }

    static JsonObject shipment(Shipment s) {
        var json = new JsonObject()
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
                .put("shippedAt", MallJson.utc(s.shippedAt()))
                .put("createdAt", MallJson.utc(s.createdAt()));
        if (s.remark() != null) {
            json.put("remark", s.remark());
        }
        if (s.shippedBy() != null) {
            json.put("shippedBy", Long.toUnsignedString(s.shippedBy()));
        }
        if (s.deliveredAt() != null) {
            json.put("deliveredAt", MallJson.utc(s.deliveredAt()));
        }
        if (s.lastTrackedAt() != null) {
            json.put("lastTrackedAt", MallJson.utc(s.lastTrackedAt()));
        }
        return json;
    }

    static JsonObject shipmentItem(ShipmentItem item) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(item.id()))
                .put("shipmentId", Long.toUnsignedString(item.shipmentId()))
                .put("shipmentNo", item.shipmentNo())
                .put("orderId", Long.toUnsignedString(item.orderId()))
                .put("orderItemId", Long.toUnsignedString(item.orderItemId()))
                .put("skuId", Long.toUnsignedString(item.skuId()))
                .put("quantity", item.quantity())
                .put("createdAt", MallJson.utc(item.createdAt()));
    }

    static JsonObject shipmentDetail(ShipmentDetail detail) {
        var items = new JsonArray();
        for (ShipmentItem item : detail.items()) {
            items.add(shipmentItem(item));
        }
        return new JsonObject()
                .put("shipment", shipment(detail.shipment()))
                .put("items", items);
    }

    static JsonObject shipmentDetailList(List<ShipmentDetail> details) {
        var items = new JsonArray();
        for (ShipmentDetail detail : details) {
            items.add(shipmentDetail(detail));
        }
        return new JsonObject().put("items", items);
    }

    static JsonObject logisticsTracks(LogisticsTrackingResult res) {
        return MallCoreJson.logisticsTracks(res);
    }

    static JsonObject afterSale(AfterSale as) {
        var evidence = new JsonArray();
        for (String url : as.evidenceUrls()) {
            evidence.add(url);
        }
        var json = new JsonObject()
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
                .put("createdAt", MallJson.utc(as.createdAt()))
                .put("updatedAt", MallJson.utc(as.updatedAt()));
        if (as.refundNo() != null) {
            json.put("refundNo", as.refundNo());
        }
        if (as.refundChannel() != null) {
            json.put("refundChannel", as.refundChannel());
        }
        if (as.description() != null) {
            json.put("description", as.description());
        }
        if (as.returnCarrierCode() != null) {
            json.put("returnCarrierCode", as.returnCarrierCode());
        }
        if (as.returnTrackingNo() != null) {
            json.put("returnTrackingNo", as.returnTrackingNo());
        }
        if (as.returnShippedAt() != null) {
            json.put("returnShippedAt", MallJson.utc(as.returnShippedAt()));
        }
        if (as.merchantReviewedBy() != null) {
            json.put("merchantReviewedBy", Long.toUnsignedString(as.merchantReviewedBy()));
        }
        if (as.merchantReviewedAt() != null) {
            json.put("merchantReviewedAt", MallJson.utc(as.merchantReviewedAt()));
        }
        if (as.merchantReviewRemark() != null) {
            json.put("merchantReviewRemark", as.merchantReviewRemark());
        }
        if (as.merchantDeadlineAt() != null) {
            json.put("merchantDeadlineAt", MallJson.utc(as.merchantDeadlineAt()));
        }
        if (as.arbitratedBy() != null) {
            json.put("arbitratedBy", Long.toUnsignedString(as.arbitratedBy()));
        }
        if (as.arbitratedAt() != null) {
            json.put("arbitratedAt", MallJson.utc(as.arbitratedAt()));
        }
        if (as.arbitrationRemark() != null) {
            json.put("arbitrationRemark", as.arbitrationRemark());
        }
        if (as.gatewayRefundNo() != null) {
            json.put("gatewayRefundNo", as.gatewayRefundNo());
        }
        if (as.refundStatusDetail() != null) {
            json.put("refundStatusDetail", as.refundStatusDetail());
        }
        if (as.refundFailedReason() != null) {
            json.put("refundFailedReason", as.refundFailedReason());
        }
        if (as.lastRefundQueriedAt() != null) {
            json.put("lastRefundQueriedAt", MallJson.utc(as.lastRefundQueriedAt()));
        }
        if (as.refundLedgerTxId() != null) {
            json.put("refundLedgerTxId", Long.toUnsignedString(as.refundLedgerTxId()));
        }
        if (as.refundedAt() != null) {
            json.put("refundedAt", MallJson.utc(as.refundedAt()));
        }
        return json;
    }

    static JsonObject afterSaleItem(AfterSaleItem item) {
        return new JsonObject()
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
                .put("createdAt", MallJson.utc(item.createdAt()));
    }

    static JsonObject afterSaleLog(AfterSaleLog log) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(log.id()))
                .put("afterSaleId", Long.toUnsignedString(log.afterSaleId()))
                .put("afterSaleNo", log.afterSaleNo())
                .put("toStatus", log.toStatus().name())
                .put("action", log.action())
                .put("actorType", log.actorType().name())
                .put("createdAt", MallJson.utc(log.createdAt()));
        if (log.fromStatus() != null) {
            json.put("fromStatus", log.fromStatus().name());
        }
        if (log.actorId() != null) {
            json.put("actorId", Long.toUnsignedString(log.actorId()));
        }
        if (log.remark() != null) {
            json.put("remark", log.remark());
        }
        return json;
    }

    static JsonObject afterSaleDetail(AfterSaleDetail detail) {
        var items = new JsonArray();
        for (AfterSaleItem item : detail.items()) {
            items.add(afterSaleItem(item));
        }
        var logs = new JsonArray();
        for (AfterSaleLog log : detail.logs()) {
            logs.add(afterSaleLog(log));
        }
        return new JsonObject()
                .put("afterSale", afterSale(detail.afterSale()))
                .put("items", items)
                .put("logs", logs)
                .put("idempotentReplay", detail.idempotentReplay());
    }

    static JsonObject afterSalePage(PageResult<AfterSale> page) {
        return MallJson.page(page, MallFulfillmentJson::afterSale);
    }
}
