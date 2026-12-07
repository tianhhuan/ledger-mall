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
import io.ledgermall.core.model.LogisticsTrackingResult;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MediaAsset;
import io.ledgermall.core.model.Member;
import io.ledgermall.core.model.MemberAddress;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderPreviewResult;
import io.ledgermall.core.model.OrderPromoAllocation;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.model.PayOrderDetail;
import io.ledgermall.core.model.PaymentCallbackResult;
import io.ledgermall.core.model.PlaceOrderResult;
import io.ledgermall.core.model.Shipment;
import io.ledgermall.core.model.ShipmentDetail;
import io.ledgermall.core.model.ShipmentItem;
import io.ledgermall.core.model.ShippingTemplate;
import io.ledgermall.core.model.ShippingTemplateDetail;
import io.ledgermall.core.model.ShippingTemplateRule;
import io.ledgermall.core.model.SkuWithStock;
import io.ledgermall.core.model.Spu;
import io.ledgermall.core.model.SpuDetail;
import io.ledgermall.core.model.StoreShop;
import io.ledgermall.core.model.UserCoupon;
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

    static JsonObject member(Member member) { return MallCatalogJson.member(member); }
    static JsonObject memberPage(PageResult<Member> page) { return MallCatalogJson.memberPage(page); }
    static JsonObject category(Category category) { return MallCatalogJson.category(category); }
    static JsonObject categoryList(List<Category> categories) { return MallCatalogJson.categoryList(categories); }
    static JsonObject categoryTree(List<CategoryTreeNode> roots) { return MallCatalogJson.categoryTree(roots); }
    static JsonObject spu(Spu spu) { return MallCatalogJson.spu(spu); }
    static JsonObject spuPage(PageResult<Spu> page) { return MallCatalogJson.spuPage(page); }
    static JsonObject adminSku(SkuWithStock item) { return MallCatalogJson.adminSku(item); }
    static JsonObject storeSku(SkuWithStock item) { return MallCatalogJson.storeSku(item); }
    static JsonObject adminSpuDetail(SpuDetail detail) { return MallCatalogJson.adminSpuDetail(detail); }
    static JsonObject storeSpuDetail(SpuDetail detail) { return MallCatalogJson.storeSpuDetail(detail); }
    static JsonObject inventory(Inventory inv) { return MallCatalogJson.inventory(inv); }
    static JsonObject adjustInventoryResult(AdjustInventoryResult r) { return MallCatalogJson.adjustInventoryResult(r); }
    static JsonObject inventoryLog(InventoryLog log) { return MallCatalogJson.inventoryLog(log); }
    static JsonObject inventoryLogPage(PageResult<InventoryLog> page) { return MallCatalogJson.inventoryLogPage(page); }

    static JsonObject cartView(CartView cart) { return MallTradeJson.cartView(cart); }
    static JsonObject cartItem(CartItem item) { return MallTradeJson.cartItem(item); }
    static JsonObject couponTemplate(CouponTemplate tpl) { return MallTradeJson.couponTemplate(tpl); }
    static JsonObject couponTemplatePage(PageResult<CouponTemplate> p) { return MallTradeJson.couponTemplatePage(p); }
    static JsonObject userCoupon(UserCoupon uc) { return MallTradeJson.userCoupon(uc); }
    static JsonObject userCouponList(List<UserCoupon> list) { return MallTradeJson.userCouponList(list); }
    static JsonObject orderPreview(OrderPreviewResult preview) { return MallTradeJson.orderPreview(preview); }
    static JsonObject payOrder(PayOrder payOrder) { return MallTradeJson.payOrder(payOrder); }
    static JsonObject payOrderDetail(PayOrderDetail detail) { return MallTradeJson.payOrderDetail(detail); }
    static JsonObject order(MallOrder order) { return MallTradeJson.order(order); }
    static JsonObject orderPage(PageResult<MallOrder> page) { return MallTradeJson.orderPage(page); }
    static JsonObject orderItem(OrderItem item) { return MallTradeJson.orderItem(item); }
    static JsonObject orderPromoAllocation(OrderPromoAllocation a) { return MallTradeJson.orderPromoAllocation(a); }
    static JsonObject orderDetail(OrderDetail detail) { return MallTradeJson.orderDetail(detail); }
    static JsonObject paymentInitiation(PaymentGateway.PaymentInitiation i) { return MallTradeJson.paymentInitiation(i); }
    static JsonObject placeOrderResult(PlaceOrderResult result) { return MallTradeJson.placeOrderResult(result); }
    static JsonObject paymentCallbackResult(PaymentCallbackResult r) { return MallTradeJson.paymentCallbackResult(r); }

    static JsonObject shippingTemplate(ShippingTemplate tpl) { return MallFulfillmentJson.shippingTemplate(tpl); }
    static JsonObject shippingTemplateRule(ShippingTemplateRule r) { return MallFulfillmentJson.shippingTemplateRule(r); }
    static JsonObject shippingTemplateDetail(ShippingTemplateDetail d) {
        return MallFulfillmentJson.shippingTemplateDetail(d);
    }
    static JsonObject shippingTemplatePage(PageResult<ShippingTemplateDetail> p) {
        return MallFulfillmentJson.shippingTemplatePage(p);
    }
    static JsonObject shipment(Shipment s) { return MallFulfillmentJson.shipment(s); }
    static JsonObject shipmentItem(ShipmentItem item) { return MallFulfillmentJson.shipmentItem(item); }
    static JsonObject shipmentDetail(ShipmentDetail detail) { return MallFulfillmentJson.shipmentDetail(detail); }
    static JsonObject shipmentDetailList(List<ShipmentDetail> d) { return MallFulfillmentJson.shipmentDetailList(d); }
    static JsonObject afterSale(AfterSale as) { return MallFulfillmentJson.afterSale(as); }
    static JsonObject afterSaleItem(AfterSaleItem item) { return MallFulfillmentJson.afterSaleItem(item); }
    static JsonObject afterSaleLog(AfterSaleLog log) { return MallFulfillmentJson.afterSaleLog(log); }
    static JsonObject afterSaleDetail(AfterSaleDetail detail) { return MallFulfillmentJson.afterSaleDetail(detail); }
    static JsonObject afterSalePage(PageResult<AfterSale> page) { return MallFulfillmentJson.afterSalePage(page); }

    static JsonObject reconcileLog(MallOpsReconcileService.ReconcileLogRecord log) {
        return MallOpsJson.reconcileLog(log);
    }
    static JsonObject reconcileLogPage(PageResult<MallOpsReconcileService.ReconcileLogRecord> page) {
        return MallOpsJson.reconcileLogPage(page);
    }
    static JsonObject publicPaymentChannel(MallChannelOpsService.ChannelStatusView v) {
        return MallOpsJson.publicPaymentChannel(v);
    }
    static JsonObject publicPaymentChannelList(List<MallChannelOpsService.ChannelStatusView> list) {
        return MallOpsJson.publicPaymentChannelList(list);
    }
    static JsonObject adminPaymentChannel(MallChannelOpsService.ChannelStatusView v) {
        return MallOpsJson.adminPaymentChannel(v);
    }
    static JsonObject adminPaymentChannelList(List<MallChannelOpsService.ChannelStatusView> list) {
        return MallOpsJson.adminPaymentChannelList(list);
    }
    static JsonObject callbackLog(MallChannelOpsService.CallbackLogRecord log) {
        return MallOpsJson.callbackLog(log);
    }
    static JsonObject callbackLogPage(PageResult<MallChannelOpsService.CallbackLogRecord> page) {
        return MallOpsJson.callbackLogPage(page);
    }
    static JsonObject compensateResult(MallPaymentCompensatorService.CompensateResult r) {
        return MallOpsJson.compensateResult(r);
    }
    static JsonObject channelBillBatch(MallChannelOpsService.ChannelBillBatchRecord b) {
        return MallOpsJson.channelBillBatch(b);
    }
    static JsonObject channelBillBatchPage(PageResult<MallChannelOpsService.ChannelBillBatchRecord> page) {
        return MallOpsJson.channelBillBatchPage(page);
    }
    static JsonObject channelBillItem(MallChannelOpsService.ChannelBillItemRecord item) {
        return MallOpsJson.channelBillItem(item);
    }
    static JsonObject channelBillItemPage(PageResult<MallChannelOpsService.ChannelBillItemRecord> page) {
        return MallOpsJson.channelBillItemPage(page);
    }

    public static JsonObject presignedUpload(PresignedUpload upload) { return MallCatalogJson.presignedUpload(upload); }
    public static JsonObject mediaAsset(MediaAsset asset) { return MallCatalogJson.mediaAsset(asset); }
    static JsonObject regionTree(RegionTreeResult tree) { return MallCatalogJson.regionTree(tree); }
    static JsonObject expressCarriers(List<ExpressCarrier> carriers) { return MallCatalogJson.expressCarriers(carriers); }
    static JsonObject memberAddress(MemberAddress addr) { return MallCatalogJson.memberAddress(addr); }
    static JsonObject memberAddressList(List<MemberAddress> addrs) { return MallCatalogJson.memberAddressList(addrs); }
    public static JsonObject logisticsTracks(LogisticsTrackingResult res) {
        return MallFulfillmentJson.logisticsTracks(res);
    }
    static JsonObject storeShop(StoreShop shop) { return MallCatalogJson.storeShop(shop); }
    static JsonObject favoriteStatus(long spuId, boolean favorited) {
        return MallCatalogJson.favoriteStatus(spuId, favorited);
    }

    static <T> JsonObject page(PageResult<T> page, Function<T, JsonObject> mapper) {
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
