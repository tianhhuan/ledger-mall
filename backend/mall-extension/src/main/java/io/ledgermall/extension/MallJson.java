package io.ledgermall.extension;

import io.ledgermall.core.model.AdjustInventoryResult;
import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.AfterSaleDetail;
import io.ledgermall.core.model.AfterSaleItem;
import io.ledgermall.core.model.AfterSaleLog;
import io.ledgermall.core.model.CartItem;
import io.ledgermall.core.model.CartView;
import io.ledgermall.core.model.Category;
import io.ledgermall.core.model.CategoryTreeNode;
import io.ledgermall.core.model.CouponTemplate;
import io.ledgermall.core.model.ExpressCarrier;
import io.ledgermall.core.model.Inventory;
import io.ledgermall.core.model.InventoryLog;
import io.ledgermall.core.model.LogisticsTrackNode;
import io.ledgermall.core.model.LogisticsTrackingResult;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MediaAsset;
import io.ledgermall.core.model.Member;
import io.ledgermall.core.model.MemberAddress;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderPreviewGroup;
import io.ledgermall.core.model.OrderPreviewLine;
import io.ledgermall.core.model.OrderPreviewResult;
import io.ledgermall.core.model.OrderPromoAllocation;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.model.PayOrderDetail;
import io.ledgermall.core.model.PaymentCallbackResult;
import io.ledgermall.core.model.PlaceOrderResult;
import io.ledgermall.core.model.RegionNode;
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
import io.ledgermall.core.model.StoreShop;
import io.ledgermall.core.model.UserCoupon;
import io.ledgermall.core.service.MallCoreJson;
import io.ledgermall.core.service.MemberAddressService;
import io.ledgermall.core.service.RegionService.RegionTreeResult;
import io.ledgermall.core.spi.ObjectStoragePort.PresignedUpload;
import io.ledgermall.core.spi.PaymentGateway;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Function;

public final class MallJson {
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    private MallJson() {}

    static JsonObject member(Member member) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(member.id()))
                .put("tenantId", member.tenantId())
                .put("memberNo", member.memberNo())
                .put("mobile", member.mobile())
                .put("nickname", member.nickname())
                .put("status", member.status().name())
                .put("registerChannel", member.registerChannel().name())
                .put("tokenVersion", member.tokenVersion())
                .put("version", member.version())
                .put("createdAt", utc(member.createdAt()))
                .put("updatedAt", utc(member.updatedAt()));
        if (member.avatarUrl() != null) {
            json.put("avatarUrl", member.avatarUrl());
        }
        if (member.ledgerAccountNo() != null) {
            json.put("ledgerAccountNo", member.ledgerAccountNo());
        }
        if (member.lastLoginAt() != null) {
            json.put("lastLoginAt", utc(member.lastLoginAt()));
        }
        return json;
    }

    static JsonObject memberPage(PageResult<Member> page) {
        return page(page, MallJson::member);
    }

    static JsonObject category(Category category) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(category.id()))
                .put("tenantId", category.tenantId())
                .put("parentId", Long.toUnsignedString(category.parentId()))
                .put("categoryCode", category.categoryCode())
                .put("name", category.name())
                .put("level", category.level())
                .put("path", category.path())
                .put("sortOrder", category.sortOrder())
                .put("status", category.status().name())
                .put("version", category.version())
                .put("createdAt", utc(category.createdAt()))
                .put("updatedAt", utc(category.updatedAt()));
    }

    static JsonObject categoryList(List<Category> categories) {
        var items = new JsonArray();
        for (Category category : categories) {
            items.add(category(category));
        }
        return new JsonObject().put("items", items);
    }

    static JsonObject categoryTree(List<CategoryTreeNode> roots) {
        var items = new JsonArray();
        for (CategoryTreeNode root : roots) {
            items.add(categoryTreeNode(root));
        }
        return new JsonObject().put("items", items);
    }

    private static JsonObject categoryTreeNode(CategoryTreeNode node) {
        Category c = node.category();
        var children = new JsonArray();
        for (CategoryTreeNode child : node.children()) {
            children.add(categoryTreeNode(child));
        }
        return new JsonObject()
                .put("id", Long.toUnsignedString(c.id()))
                .put("parentId", Long.toUnsignedString(c.parentId()))
                .put("categoryCode", c.categoryCode())
                .put("name", c.name())
                .put("level", c.level())
                .put("path", c.path())
                .put("sortOrder", c.sortOrder())
                .put("children", children);
    }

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
                .put("createdAt", utc(spu.createdAt()))
                .put("updatedAt", utc(spu.updatedAt()));
        if (spu.subtitle() != null) {
            json.put("subtitle", spu.subtitle());
        }
        if (spu.mainImageUrl() != null) {
            json.put("mainImageUrl", spu.mainImageUrl());
        }
        if (spu.auditRemark() != null) {
            json.put("auditRemark", spu.auditRemark());
        }
        if (spu.auditedBy() != null) {
            json.put("auditedBy", spu.auditedBy());
        }
        if (spu.auditedAt() != null) {
            json.put("auditedAt", utc(spu.auditedAt()));
        }
        if (spu.shippingTemplateId() != null) {
            json.put("shippingTemplateId", Long.toUnsignedString(spu.shippingTemplateId()));
        }
        if (spu.attributes() != null) {
            json.put("attributes", new JsonObject(spu.attributes()));
        }
        json.put("guarantees", MallCoreJson.guaranteeList(spu.guarantees()));
        return json;
    }

    static JsonObject spuPage(PageResult<Spu> page) {
        return page(page, MallJson::spu);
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
                .put("createdAt", utc(sku.createdAt()))
                .put("updatedAt", utc(sku.updatedAt()));
    }

    static JsonObject storeSku(SkuWithStock item) {
        Sku sku = item.sku();
        return new JsonObject()
                .put("id", Long.toUnsignedString(sku.id()))
                .put("spuId", Long.toUnsignedString(sku.spuId()))
                .put("skuCode", sku.skuCode())
                .put("skuName", sku.skuName())
                .put("spec", new JsonObject(sku.spec()))
                .put("salePriceCents", sku.salePriceCents())
                .put("marketPriceCents", sku.marketPriceCents())
                .put("weightGrams", sku.weightGrams())
                .put("status", sku.status().name())
                .put("availableQty", item.availableQty());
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

    static JsonObject storeSpuDetail(SpuDetail detail) {
        var skus = new JsonArray();
        for (SkuWithStock sku : detail.skus()) {
            skus.add(storeSku(sku));
        }
        return new JsonObject()
                .put("spu", spu(detail.spu()))
                .put("skus", skus);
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
                .put("updatedAt", utc(inv.updatedAt()));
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
                .put("createdAt", utc(log.createdAt()));
        if (log.bizNo() != null) {
            json.put("bizNo", log.bizNo());
        }
        if (log.operatorId() != null) {
            json.put("operatorId", Long.toUnsignedString(log.operatorId()));
        }
        if (log.remark() != null) {
            json.put("remark", log.remark());
        }
        return json;
    }

    static JsonObject inventoryLogPage(PageResult<InventoryLog> page) {
        return page(page, MallJson::inventoryLog);
    }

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
                .put("createdAt", utc(item.createdAt()))
                .put("updatedAt", utc(item.updatedAt()));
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
                .put("validFrom", utc(tpl.validFrom()))
                .put("validTo", utc(tpl.validTo()))
                .put("status", tpl.status().name())
                .put("version", tpl.version())
                .put("createdAt", utc(tpl.createdAt()))
                .put("updatedAt", utc(tpl.updatedAt()));
    }

    static JsonObject couponTemplatePage(PageResult<CouponTemplate> page) {
        return page(page, MallJson::couponTemplate);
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
                .put("validFrom", utc(uc.validFrom()))
                .put("validTo", utc(uc.validTo()))
                .put("version", uc.version())
                .put("createdAt", utc(uc.createdAt()))
                .put("updatedAt", utc(uc.updatedAt()));
        if (uc.lockedPayOrderNo() != null) {
            json.put("lockedPayOrderNo", uc.lockedPayOrderNo());
        }
        if (uc.usedPayOrderNo() != null) {
            json.put("usedPayOrderNo", uc.usedPayOrderNo());
        }
        if (uc.lockedAt() != null) {
            json.put("lockedAt", utc(uc.lockedAt()));
        }
        if (uc.usedAt() != null) {
            json.put("usedAt", utc(uc.usedAt()));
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
                .put("groups", groups);
        if (preview.couponNo() != null) {
            json.put("couponNo", preview.couponNo());
        }
        return json;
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
                .put("expiresAt", utc(payOrder.expiresAt()))
                .put("version", payOrder.version())
                .put("createdAt", utc(payOrder.createdAt()))
                .put("updatedAt", utc(payOrder.updatedAt()));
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
            json.put("paidAt", utc(payOrder.paidAt()));
        }
        if (payOrder.closedAt() != null) {
            json.put("closedAt", utc(payOrder.closedAt()));
        }
        if (payOrder.closeReason() != null) {
            json.put("closeReason", payOrder.closeReason());
        }
        if (payOrder.lastQueriedAt() != null) {
            json.put("lastQueriedAt", utc(payOrder.lastQueriedAt()));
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
                .put("createdAt", utc(order.createdAt()))
                .put("updatedAt", utc(order.updatedAt()));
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
            json.put("paidAt", utc(order.paidAt()));
        }
        if (order.completedAt() != null) {
            json.put("completedAt", utc(order.completedAt()));
        }
        if (order.closedAt() != null) {
            json.put("closedAt", utc(order.closedAt()));
        }
        if (order.closeReason() != null) {
            json.put("closeReason", order.closeReason());
        }
        return json;
    }

    static JsonObject orderPage(PageResult<MallOrder> page) {
        return page(page, MallJson::order);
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
                .put("createdAt", utc(item.createdAt()));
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
                .put("createdAt", utc(alloc.createdAt()));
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

    // ---- Slice 1.4 Shipping templates, Shipments & After-sales ----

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
                .put("createdAt", utc(tpl.createdAt()))
                .put("updatedAt", utc(tpl.updatedAt()));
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
        return page(page, MallJson::shippingTemplateDetail);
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
                .put("shippedAt", utc(s.shippedAt()))
                .put("createdAt", utc(s.createdAt()));
        if (s.remark() != null) {
            json.put("remark", s.remark());
        }
        if (s.shippedBy() != null) {
            json.put("shippedBy", Long.toUnsignedString(s.shippedBy()));
        }
        if (s.deliveredAt() != null) {
            json.put("deliveredAt", utc(s.deliveredAt()));
        }
        if (s.lastTrackedAt() != null) {
            json.put("lastTrackedAt", utc(s.lastTrackedAt()));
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
                .put("createdAt", utc(item.createdAt()));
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

    static JsonObject afterSale(AfterSale as) {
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
                .put("createdAt", utc(as.createdAt()))
                .put("updatedAt", utc(as.updatedAt()));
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
            json.put("returnShippedAt", utc(as.returnShippedAt()));
        }
        if (as.merchantReviewedBy() != null) {
            json.put("merchantReviewedBy", Long.toUnsignedString(as.merchantReviewedBy()));
        }
        if (as.merchantReviewedAt() != null) {
            json.put("merchantReviewedAt", utc(as.merchantReviewedAt()));
        }
        if (as.merchantReviewRemark() != null) {
            json.put("merchantReviewRemark", as.merchantReviewRemark());
        }
        if (as.merchantDeadlineAt() != null) {
            json.put("merchantDeadlineAt", utc(as.merchantDeadlineAt()));
        }
        if (as.arbitratedBy() != null) {
            json.put("arbitratedBy", Long.toUnsignedString(as.arbitratedBy()));
        }
        if (as.arbitratedAt() != null) {
            json.put("arbitratedAt", utc(as.arbitratedAt()));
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
            json.put("lastRefundQueriedAt", utc(as.lastRefundQueriedAt()));
        }
        if (as.refundLedgerTxId() != null) {
            json.put("refundLedgerTxId", Long.toUnsignedString(as.refundLedgerTxId()));
        }
        if (as.refundedAt() != null) {
            json.put("refundedAt", utc(as.refundedAt()));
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
                .put("createdAt", utc(item.createdAt()));
    }

    static JsonObject afterSaleLog(AfterSaleLog log) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(log.id()))
                .put("afterSaleId", Long.toUnsignedString(log.afterSaleId()))
                .put("afterSaleNo", log.afterSaleNo())
                .put("toStatus", log.toStatus().name())
                .put("action", log.action())
                .put("actorType", log.actorType().name())
                .put("createdAt", utc(log.createdAt()));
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
        return page(page, MallJson::afterSale);
    }

    static JsonObject reconcileLog(MallOpsReconcileService.ReconcileLogRecord log) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(log.id()))
                .put("runNo", log.runNo())
                .put("triggerType", log.triggerType())
                .put("ledgerCode", log.ledgerCode())
                .put("balanced", log.balanced())
                .put("accountCount", log.accountCount())
                .put("discrepancyCount", log.discrepancyCount())
                .put("startedAt", utc(log.startedAt()))
                .put("finishedAt", utc(log.finishedAt()))
                .put("createdAt", utc(log.createdAt()));
        if (log.detailJson() != null) {
            json.put("detail", log.detailJson());
        }
        return json;
    }

    static JsonObject reconcileLogPage(PageResult<MallOpsReconcileService.ReconcileLogRecord> page) {
        return page(page, MallJson::reconcileLog);
    }

    static JsonObject publicPaymentChannel(MallChannelOpsService.ChannelStatusView v) {
        return new JsonObject()
                .put("channelCode", v.channelCode())
                .put("displayName", v.displayName())
                .put("enabled", v.enabled())
                .put("configured", v.configured())
                .put("supportedTradeTypes", new JsonArray(v.supportedTradeTypes()));
    }

    static JsonObject publicPaymentChannelList(List<MallChannelOpsService.ChannelStatusView> list) {
        var items = new JsonArray();
        for (var v : list) {
            items.add(publicPaymentChannel(v));
        }
        return new JsonObject().put("items", items);
    }

    static JsonObject adminPaymentChannel(MallChannelOpsService.ChannelStatusView v) {
        var json = new JsonObject()
                .put("channelCode", v.channelCode())
                .put("displayName", v.displayName())
                .put("enabled", v.enabled())
                .put("configured", v.configured())
                .put("healthy", v.healthy())
                .put("supportedTradeTypes", new JsonArray(v.supportedTradeTypes()));
        if (v.credentialMode() != null) {
            json.put("credentialMode", v.credentialMode());
        }
        if (v.remark() != null) {
            json.put("remark", v.remark());
        }
        if (v.updatedAt() != null) {
            json.put("updatedAt", utc(v.updatedAt()));
        }
        return json;
    }

    static JsonObject adminPaymentChannelList(List<MallChannelOpsService.ChannelStatusView> list) {
        var items = new JsonArray();
        for (var v : list) {
            items.add(adminPaymentChannel(v));
        }
        return new JsonObject().put("items", items);
    }

    static JsonObject callbackLog(MallChannelOpsService.CallbackLogRecord log) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(log.id()))
                .put("callbackNo", log.callbackNo())
                .put("channelCode", log.channelCode())
                .put("eventType", log.eventType())
                .put("verifyStatus", log.verifyStatus())
                .put("processStatus", log.processStatus())
                .put("receivedAt", utc(log.receivedAt()))
                .put("createdAt", utc(log.createdAt()));
        if (log.eventId() != null) json.put("eventId", log.eventId());
        if (log.bizNo() != null) json.put("bizNo", log.bizNo());
        if (log.gatewayTradeNo() != null) json.put("gatewayTradeNo", log.gatewayTradeNo());
        if (log.errorMessage() != null) json.put("errorMessage", log.errorMessage());
        if (log.processedAt() != null) json.put("processedAt", utc(log.processedAt()));
        return json;
    }

    static JsonObject callbackLogPage(PageResult<MallChannelOpsService.CallbackLogRecord> page) {
        return page(page, MallJson::callbackLog);
    }

    static JsonObject compensateResult(MallPaymentCompensatorService.CompensateResult r) {
        return new JsonObject()
                .put("checkedUnpaidCount", r.checkedUnpaidCount())
                .put("recoveredPaidCount", r.recoveredPaidCount())
                .put("closedTimeoutCount", r.closedTimeoutCount())
                .put("checkedRefundingCount", r.checkedRefundingCount())
                .put("convergedRefundCount", r.convergedRefundCount())
                .put("checkedPayoutCount", r.checkedPayoutCount())
                .put("convergedPayoutCount", r.convergedPayoutCount());
    }

    static JsonObject channelBillBatch(MallChannelOpsService.ChannelBillBatchRecord b) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(b.id()))
                .put("batchNo", b.batchNo())
                .put("channelCode", b.channelCode())
                .put("billDate", b.billDate())
                .put("billType", b.billType())
                .put("status", b.status())
                .put("channelTradeCount", b.channelTradeCount())
                .put("channelPaidTotalCents", b.channelPaidTotalCents())
                .put("channelRefundTotalCents", b.channelRefundTotalCents())
                .put("channelFeeTotalCents", b.channelFeeTotalCents())
                .put("ledgerClearingTotalCents", b.ledgerClearingTotalCents())
                .put("ledgerRefundTotalCents", b.ledgerRefundTotalCents())
                .put("matchedCount", b.matchedCount())
                .put("discrepancyCount", b.discrepancyCount())
                .put("reconciledAt", utc(b.reconciledAt()))
                .put("createdAt", utc(b.createdAt()));
        if (b.errorMessage() != null) {
            json.put("errorMessage", b.errorMessage());
        }
        return json;
    }

    static JsonObject channelBillBatchPage(PageResult<MallChannelOpsService.ChannelBillBatchRecord> page) {
        return page(page, MallJson::channelBillBatch);
    }

    static JsonObject channelBillItem(MallChannelOpsService.ChannelBillItemRecord item) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(item.id()))
                .put("batchNo", item.batchNo())
                .put("channelCode", item.channelCode())
                .put("billDate", item.billDate())
                .put("tradeType", item.tradeType())
                .put("channelAmountCents", item.channelAmountCents())
                .put("channelFeeCents", item.channelFeeCents())
                .put("localAmountCents", item.localAmountCents())
                .put("reconcileStatus", item.reconcileStatus())
                .put("createdAt", utc(item.createdAt()));
        if (item.bizNo() != null) json.put("bizNo", item.bizNo());
        if (item.gatewayTradeNo() != null) json.put("gatewayTradeNo", item.gatewayTradeNo());
        if (item.discrepancyReason() != null) json.put("discrepancyReason", item.discrepancyReason());
        if (item.tradeTime() != null) json.put("tradeTime", utc(item.tradeTime()));
        return json;
    }

    static JsonObject channelBillItemPage(PageResult<MallChannelOpsService.ChannelBillItemRecord> page) {
        return page(page, MallJson::channelBillItem);
    }

    // ---- Slice S1-B Media, Regions, Addresses, Express, Logistics, Shops & Favorites ----

    public static JsonObject presignedUpload(PresignedUpload upload) {
        return MallCoreJson.presignedUpload(upload);
    }

    public static JsonObject mediaAsset(MediaAsset asset) {
        return MallCoreJson.mediaAsset(asset);
    }

    static JsonObject regionTree(RegionTreeResult tree) {
        var items = new JsonArray();
        for (RegionNode node : tree.items()) {
            items.add(regionNode(node));
        }
        return new JsonObject()
                .put("items", items)
                .put("totalNodes", tree.totalNodes());
    }

    private static JsonObject regionNode(RegionNode node) {
        var children = new JsonArray();
        for (RegionNode child : node.children()) {
            children.add(regionNode(child));
        }
        return new JsonObject()
                .put("id", Long.toUnsignedString(node.id()))
                .put("parentId", node.parentId() == 0L ? "0" : Long.toUnsignedString(node.parentId()))
                .put("level", node.level())
                .put("areaCode", node.areaCode())
                .put("name", node.name())
                .put("children", children);
    }

    static JsonObject expressCarriers(List<ExpressCarrier> carriers) {
        var items = new JsonArray();
        for (ExpressCarrier c : carriers) {
            items.add(new JsonObject()
                    .put("id", Long.toUnsignedString(c.id()))
                    .put("code", c.code())
                    .put("name", c.name())
                    .put("requiresPhoneTail4", c.requiresPhoneTail4())
                    .put("isShow", c.isShow())
                    .put("enabled", c.enabled()));
        }
        return new JsonObject().put("items", items);
    }

    static JsonObject memberAddress(MemberAddress addr) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(addr.id()))
                .put("memberId", Long.toUnsignedString(addr.memberId()))
                .put("receiverName", addr.receiverName())
                .put("receiverMobile", addr.receiverMobile())
                .put("provinceId", Long.toUnsignedString(addr.provinceId()))
                .put("provinceName", addr.provinceName())
                .put("provinceCode", addr.provinceCode())
                .put("cityId", Long.toUnsignedString(addr.cityId()))
                .put("cityName", addr.cityName())
                .put("cityCode", addr.cityCode())
                .put("districtId", Long.toUnsignedString(addr.districtId()))
                .put("districtName", addr.districtName())
                .put("districtCode", addr.districtCode())
                .put("detailAddress", addr.detailAddress())
                .put("fullAddress", addr.fullAddress())
                .put("isDefault", addr.isDefault())
                .put("version", addr.version())
                .put("createdAt", utc(addr.createdAt()))
                .put("updatedAt", utc(addr.updatedAt()));
        if (addr.postalCode() != null) {
            json.put("postalCode", addr.postalCode());
        }
        return json;
    }

    static JsonObject memberAddressList(List<MemberAddress> addresses) {
        var items = new JsonArray();
        for (MemberAddress addr : addresses) {
            items.add(memberAddress(addr));
        }
        return new JsonObject()
                .put("items", items)
                .put("maxLimit", MemberAddressService.MAX_ADDRESSES_PER_MEMBER);
    }

    public static JsonObject logisticsTracks(LogisticsTrackingResult res) {
        return MallCoreJson.logisticsTracks(res);
    }

    static JsonObject storeShop(StoreShop shop) {
        var json = new JsonObject()
                .put("merchantId", Long.toUnsignedString(shop.merchantId()))
                .put("merchantCode", shop.merchantCode())
                .put("merchantName", shop.merchantName())
                .put("merchantType", shop.merchantType())
                .put("status", shop.status())
                .put("onSaleSpuCount", shop.onSaleSpuCount())
                .put("totalSoldQty", shop.totalSoldQty());
        if (shop.logoUrl() != null) {
            json.put("logoUrl", shop.logoUrl());
        }
        if (shop.bannerUrl() != null) {
            json.put("bannerUrl", shop.bannerUrl());
        }
        if (shop.shopDescription() != null) {
            json.put("shopDescription", shop.shopDescription());
        }
        return json;
    }

    static JsonObject favoriteStatus(long spuId, boolean favorited) {
        return new JsonObject()
                .put("spuId", Long.toUnsignedString(spuId))
                .put("favorited", favorited);
    }

    private static <T> JsonObject page(PageResult<T> page, Function<T, JsonObject> mapper) {
        var items = new JsonArray();
        for (T item : page.items()) {
            items.add(mapper.apply(item));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
    }

    static String utc(Instant instant) {
        return UTC_MILLIS.format(instant.truncatedTo(ChronoUnit.MILLIS));
    }
}
