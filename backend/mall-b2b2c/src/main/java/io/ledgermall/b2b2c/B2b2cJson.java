package io.ledgermall.b2b2c;

import io.ledgermall.b2b2c.B2b2cMerchantDebtService.MerchantDebtLog;
import io.ledgermall.b2b2c.B2b2cMerchantDebtService.MerchantDebtSummary;
import io.ledgermall.b2b2c.B2b2cMerchantDebtService.RepayDebtResult;
import io.ledgermall.b2b2c.MerchantApplication.ApplicationResult;
import io.ledgermall.b2b2c.MerchantDepositService.DepositLog;
import io.ledgermall.b2b2c.MerchantDepositService.DepositOperateResult;
import io.ledgermall.b2b2c.MerchantDepositService.DepositSummary;
import io.ledgermall.b2b2c.MerchantPortalAuthService.LoginResult;
import io.ledgermall.b2b2c.MerchantPortalAuthService.MeResult;
import io.ledgermall.b2b2c.MerchantSettlement.SettlementDetail;
import io.ledgermall.b2b2c.MerchantSettlement.SettlementItem;
import io.ledgermall.b2b2c.MerchantShopCategoryService.ShopCategory;
import io.ledgermall.b2b2c.MerchantShopCategoryService.ShopCategoryTreeNode;
import io.ledgermall.b2b2c.MerchantWithdrawal.WithdrawalDetail;
import io.ledgermall.b2b2c.MerchantWithdrawal.WithdrawalLog;
import io.ledgermall.core.model.AdjustInventoryResult;
import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.AfterSaleDetail;
import io.ledgermall.core.model.CouponTemplate;
import io.ledgermall.core.model.Inventory;
import io.ledgermall.core.model.InventoryLog;
import io.ledgermall.core.model.LogisticsTrackingResult;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MediaAsset;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderPromoAllocation;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ShipmentDetail;
import io.ledgermall.core.model.ShippingTemplate;
import io.ledgermall.core.model.ShippingTemplateDetail;
import io.ledgermall.core.model.ShippingTemplateRule;
import io.ledgermall.core.model.SkuWithStock;
import io.ledgermall.core.model.Spu;
import io.ledgermall.core.model.SpuDetail;
import io.ledgermall.core.spi.MallLedgerPort.LedgerAccountBalance;
import io.ledgermall.core.spi.ObjectStoragePort.PresignedUpload;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Function;

final class B2b2cJson {
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    private B2b2cJson() {}

    static JsonObject application(MerchantApplication app) { return B2b2cMerchantJson.application(app); }
    static JsonObject applicationResult(ApplicationResult r) { return B2b2cMerchantJson.applicationResult(r); }
    static JsonObject applicationPage(PageResult<MerchantApplication> p) { return B2b2cMerchantJson.applicationPage(p); }
    static JsonObject ledgerBalance(LedgerAccountBalance bal) { return B2b2cMerchantJson.ledgerBalance(bal); }
    static JsonObject merchant(MerchantView m) { return B2b2cMerchantJson.merchant(m); }
    static JsonObject merchantPage(PageResult<MerchantView> page) { return B2b2cMerchantJson.merchantPage(page); }
    static JsonObject operator(MerchantOperator op) { return B2b2cMerchantJson.operator(op); }
    static JsonObject loginResult(LoginResult result) { return B2b2cMerchantJson.loginResult(result); }
    static JsonObject meResult(MeResult me) { return B2b2cMerchantJson.meResult(me); }
    static JsonObject depositLog(DepositLog log) { return B2b2cMerchantJson.depositLog(log); }
    static JsonObject depositSummary(DepositSummary summary) { return B2b2cMerchantJson.depositSummary(summary); }
    static JsonObject depositOperateResult(DepositOperateResult r) { return B2b2cMerchantJson.depositOperateResult(r); }
    static JsonObject shopCategory(ShopCategory c) { return B2b2cMerchantJson.shopCategory(c); }
    static JsonObject shopCategoryNode(ShopCategoryTreeNode n) { return B2b2cMerchantJson.shopCategoryNode(n); }
    static JsonObject shopCategoryTree(List<ShopCategoryTreeNode> n) { return B2b2cMerchantJson.shopCategoryTree(n); }

    static JsonObject settlement(MerchantSettlement s) { return B2b2cFinanceJson.settlement(s); }
    static JsonObject settlementItem(SettlementItem item) { return B2b2cFinanceJson.settlementItem(item); }
    static JsonObject settlementDetail(SettlementDetail d) { return B2b2cFinanceJson.settlementDetail(d); }
    static JsonObject settlementPage(PageResult<SettlementDetail> p) { return B2b2cFinanceJson.settlementPage(p); }
    static JsonObject withdrawal(MerchantWithdrawal wd) { return B2b2cFinanceJson.withdrawal(wd); }
    static JsonObject payoutAccount(MerchantPayoutAccount acc) { return B2b2cFinanceJson.payoutAccount(acc); }
    static JsonObject payoutAccountList(List<MerchantPayoutAccount> l) { return B2b2cFinanceJson.payoutAccountList(l); }
    static JsonObject withdrawalLog(WithdrawalLog log) { return B2b2cFinanceJson.withdrawalLog(log); }
    static JsonObject withdrawalDetail(WithdrawalDetail d) { return B2b2cFinanceJson.withdrawalDetail(d); }
    static JsonObject withdrawalPage(PageResult<WithdrawalDetail> p) { return B2b2cFinanceJson.withdrawalPage(p); }
    static JsonObject categoryCommissionRule(MerchantCategoryCommissionService.CategoryCommissionRule r) {
        return B2b2cFinanceJson.categoryCommissionRule(r);
    }
    static JsonObject categoryCommissionList(List<MerchantCategoryCommissionService.CategoryCommissionRule> r) {
        return B2b2cFinanceJson.categoryCommissionList(r);
    }
    static JsonObject settlementJobRun(B2b2cSettlementBatchService.SettlementJobRun r) {
        return B2b2cFinanceJson.settlementJobRun(r);
    }
    static JsonObject settlementJobRunPage(PageResult<B2b2cSettlementBatchService.SettlementJobRun> p) {
        return B2b2cFinanceJson.settlementJobRunPage(p);
    }
    static JsonObject debtLog(MerchantDebtLog log) { return B2b2cFinanceJson.debtLog(log); }
    static JsonObject merchantDebtSummary(MerchantDebtSummary s) { return B2b2cFinanceJson.merchantDebtSummary(s); }
    static JsonObject repayDebtResult(RepayDebtResult result) { return B2b2cFinanceJson.repayDebtResult(result); }

    static JsonObject spu(Spu spu) { return B2b2cTradeJson.spu(spu); }
    static JsonObject spuPage(PageResult<Spu> page) { return B2b2cTradeJson.spuPage(page); }
    static JsonObject adminSku(SkuWithStock item) { return B2b2cTradeJson.adminSku(item); }
    static JsonObject adminSpuDetail(SpuDetail detail) { return B2b2cTradeJson.adminSpuDetail(detail); }
    static JsonObject order(MallOrder order) { return B2b2cTradeJson.order(order); }
    static JsonObject orderPage(PageResult<MallOrder> page) { return B2b2cTradeJson.orderPage(page); }
    static JsonObject orderItem(OrderItem item) { return B2b2cTradeJson.orderItem(item); }
    static JsonObject orderPromoAllocation(OrderPromoAllocation a) { return B2b2cTradeJson.orderPromoAllocation(a); }
    static JsonObject orderDetail(OrderDetail detail) { return B2b2cTradeJson.orderDetail(detail); }
    static JsonObject inventory(Inventory inv) { return B2b2cTradeJson.inventory(inv); }
    static JsonObject adjustInventoryResult(AdjustInventoryResult r) { return B2b2cTradeJson.adjustInventoryResult(r); }
    static JsonObject inventoryLog(InventoryLog log) { return B2b2cTradeJson.inventoryLog(log); }
    static JsonObject inventoryLogPage(PageResult<InventoryLog> page) { return B2b2cTradeJson.inventoryLogPage(page); }
    static JsonObject shippingTemplate(ShippingTemplate tpl) { return B2b2cTradeJson.shippingTemplate(tpl); }
    static JsonObject shippingTemplateRule(ShippingTemplateRule r) { return B2b2cTradeJson.shippingTemplateRule(r); }
    static JsonObject shippingTemplateDetail(ShippingTemplateDetail d) {
        return B2b2cTradeJson.shippingTemplateDetail(d);
    }
    static JsonObject shippingTemplatePage(PageResult<ShippingTemplateDetail> p) {
        return B2b2cTradeJson.shippingTemplatePage(p);
    }
    static JsonObject couponTemplate(CouponTemplate tpl) { return B2b2cTradeJson.couponTemplate(tpl); }
    static JsonObject couponTemplatePage(PageResult<CouponTemplate> p) { return B2b2cTradeJson.couponTemplatePage(p); }
    static JsonObject shipmentDetailList(List<ShipmentDetail> d) { return B2b2cTradeJson.shipmentDetailList(d); }
    static JsonObject shipmentDetail(ShipmentDetail detail) { return B2b2cTradeJson.shipmentDetail(detail); }
    static JsonObject afterSale(AfterSale as) { return B2b2cTradeJson.afterSale(as); }
    static JsonObject afterSalePage(PageResult<AfterSale> page) { return B2b2cTradeJson.afterSalePage(page); }
    static JsonObject afterSaleDetail(AfterSaleDetail detail) { return B2b2cTradeJson.afterSaleDetail(detail); }
    static JsonObject presignedUpload(PresignedUpload upload) { return B2b2cTradeJson.presignedUpload(upload); }
    static JsonObject mediaAsset(MediaAsset asset) { return B2b2cTradeJson.mediaAsset(asset); }
    static JsonObject logisticsTracks(LogisticsTrackingResult res) { return B2b2cTradeJson.logisticsTracks(res); }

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
