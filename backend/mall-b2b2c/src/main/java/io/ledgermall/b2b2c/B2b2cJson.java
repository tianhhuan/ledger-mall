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
import io.ledgermall.core.model.AfterSaleItem;
import io.ledgermall.core.model.AfterSaleLog;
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

    static JsonObject application(MerchantApplication app) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(app.id()))
                .put("tenantId", app.tenantId())
                .put("applicationNo", app.applicationNo())
                .put("idempotencyKey", app.idempotencyKey())
                .put("merchantCode", app.merchantCode())
                .put("merchantName", app.merchantName())
                .put("businessLicenseNo", app.businessLicenseNo())
                .put("contactName", app.contactName())
                .put("contactMobile", app.contactMobile())
                .put("settlementBankName", app.settlementBankName())
                .put("settlementBankAccountHolder", app.settlementBankAccountHolder())
                .put("settlementBankAccountMasked", app.settlementBankAccountMasked())
                .put("ownerUsername", app.ownerUsername())
                .put("requestedCommissionBps", app.requestedCommissionBps())
                .put("status", app.status())
                .put("version", app.version())
                .put("createdAt", utc(app.createdAt()))
                .put("updatedAt", utc(app.updatedAt()));
        if (app.approvedMerchantId() != null) {
            json.put("approvedMerchantId", Long.toUnsignedString(app.approvedMerchantId()));
        }
        if (app.reviewedBy() != null) {
            json.put("reviewedBy", Long.toUnsignedString(app.reviewedBy()));
        }
        if (app.reviewedAt() != null) {
            json.put("reviewedAt", utc(app.reviewedAt()));
        }
        if (app.reviewRemark() != null) {
            json.put("reviewRemark", app.reviewRemark());
        }
        return json;
    }

    static JsonObject applicationResult(ApplicationResult result) {
        return new JsonObject()
                .put("application", application(result.application()))
                .put("idempotentReplay", result.idempotentReplay());
    }

    static JsonObject applicationPage(PageResult<MerchantApplication> page) {
        return page(page, B2b2cJson::application);
    }

    static JsonObject ledgerBalance(LedgerAccountBalance bal) {
        return new JsonObject()
                .put("totalBalanceCents", bal.totalBalanceCents())
                .put("frozenBalanceCents", bal.frozenBalanceCents())
                .put("availableBalanceCents", bal.availableBalanceCents());
    }

    static JsonObject merchant(MerchantView m) {
        var json = new JsonObject()
                .put("merchantId", Long.toUnsignedString(m.merchantId()))
                .put("tenantId", m.tenantId())
                .put("merchantCode", m.merchantCode())
                .put("merchantName", m.merchantName())
                .put("merchantType", m.merchantType())
                .put("status", m.status())
                .put("version", m.version())
                .put("createdAt", utc(m.createdAt()))
                .put("updatedAt", utc(m.updatedAt()));
        if (m.operateStatus() != null) {
            json.put("operateStatus", m.operateStatus());
        }
        if (m.applicationNo() != null) {
            json.put("applicationNo", m.applicationNo());
        }
        if (m.businessLicenseNo() != null) {
            json.put("businessLicenseNo", m.businessLicenseNo());
        }
        if (m.contactName() != null) {
            json.put("contactName", m.contactName());
        }
        if (m.contactMobile() != null) {
            json.put("contactMobile", m.contactMobile());
        }
        if (m.settlementBankName() != null) {
            json.put("settlementBankName", m.settlementBankName());
        }
        if (m.settlementBankAccountHolder() != null) {
            json.put("settlementBankAccountHolder", m.settlementBankAccountHolder());
        }
        if (m.settlementBankAccountMasked() != null) {
            json.put("settlementBankAccountMasked", m.settlementBankAccountMasked());
        }
        if (m.defaultCommissionBps() != null) {
            json.put("defaultCommissionBps", m.defaultCommissionBps());
        }
        if (m.minWithdrawCents() != null) {
            json.put("minWithdrawCents", m.minWithdrawCents());
        }
        if (m.profileVersion() != null) {
            json.put("profileVersion", m.profileVersion());
        }
        json.put("productAuditExempt", m.productAuditExempt());
        if (m.settlementDelayDays() != null) {
            json.put("settlementDelayDays", m.settlementDelayDays());
        }
        if (m.settlementBalance() != null) {
            json.put("settlementBalance", ledgerBalance(m.settlementBalance()));
        }
        if (m.depositBalance() != null) {
            json.put("depositBalance", ledgerBalance(m.depositBalance()));
        }
        return json;
    }

    static JsonObject merchantPage(PageResult<MerchantView> page) {
        return page(page, B2b2cJson::merchant);
    }

    static JsonObject operator(MerchantOperator op) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(op.id()))
                .put("tenantId", op.tenantId())
                .put("operatorNo", op.operatorNo())
                .put("merchantId", Long.toUnsignedString(op.merchantId()))
                .put("username", op.username())
                .put("displayName", op.displayName())
                .put("roleCode", op.roleCode().name())
                .put("status", op.status())
                .put("tokenVersion", op.tokenVersion())
                .put("version", op.version())
                .put("createdAt", utc(op.createdAt()))
                .put("updatedAt", utc(op.updatedAt()));
        if (op.mobile() != null) {
            json.put("mobile", op.mobile());
        }
        if (op.lastLoginAt() != null) {
            json.put("lastLoginAt", utc(op.lastLoginAt()));
        }
        return json;
    }

    static JsonObject loginResult(LoginResult result) {
        return new JsonObject()
                .put("tokenType", "Bearer")
                .put("accessToken", result.token().accessToken())
                .put("expiresIn", result.token().expiresInSeconds())
                .put("operator", operator(result.operator()));
    }

    static JsonObject meResult(MeResult me) {
        return new JsonObject()
                .put("operator", operator(me.operator()))
                .put("merchant", merchant(me.merchant()));
    }

    static JsonObject settlement(MerchantSettlement s) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(s.id()))
                .put("tenantId", s.tenantId())
                .put("settlementNo", s.settlementNo())
                .put("merchantId", Long.toUnsignedString(s.merchantId()))
                .put("periodStart", utc(s.periodStart()))
                .put("periodEnd", utc(s.periodEnd()))
                .put("orderCount", s.orderCount())
                .put("afterSaleCount", s.afterSaleCount())
                .put("grossOrderAmountCents", s.grossOrderAmountCents())
                .put("commissionCents", s.commissionCents())
                .put("refundClawbackCents", s.refundClawbackCents())
                .put("debtAdvanceCents", s.debtAdvanceCents())
                .put("debtOffsetCents", s.debtOffsetCents())
                .put("netSettlementCents", s.netSettlementCents())
                .put("ledgerBalanceSnapshotCents", s.ledgerBalanceSnapshotCents())
                .put("debtBalanceSnapshotCents", s.debtBalanceSnapshotCents())
                .put("status", s.status())
                .put("version", s.version())
                .put("createdAt", utc(s.createdAt()))
                .put("updatedAt", utc(s.updatedAt()));
        if (s.withdrawalNo() != null) {
            json.put("withdrawalNo", s.withdrawalNo());
        }
        if (s.confirmedBy() != null) {
            json.put("confirmedBy", Long.toUnsignedString(s.confirmedBy()));
        }
        if (s.confirmedAt() != null) {
            json.put("confirmedAt", utc(s.confirmedAt()));
        }
        if (s.paidAt() != null) {
            json.put("paidAt", utc(s.paidAt()));
        }
        return json;
    }

    static JsonObject settlementItem(SettlementItem item) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(item.id()))
                .put("settlementId", Long.toUnsignedString(item.settlementId()))
                .put("settlementNo", item.settlementNo())
                .put("merchantId", Long.toUnsignedString(item.merchantId()))
                .put("itemType", item.itemType())
                .put("bizNo", item.bizNo())
                .put("orderNo", item.orderNo())
                .put("grossAmountCents", item.grossAmountCents())
                .put("platformPromoCents", item.platformPromoCents())
                .put("commissionCents", item.commissionCents())
                .put("netImpactCents", item.netImpactCents())
                .put("bizSettledAt", utc(item.bizSettledAt()))
                .put("createdAt", utc(item.createdAt()));
    }

    static JsonObject settlementDetail(SettlementDetail detail) {
        var items = new JsonArray();
        for (SettlementItem item : detail.items()) {
            items.add(settlementItem(item));
        }
        return new JsonObject()
                .put("settlement", settlement(detail.settlement()))
                .put("items", items);
    }

    static JsonObject settlementPage(PageResult<SettlementDetail> page) {
        return page(page, B2b2cJson::settlementDetail);
    }

    static JsonObject withdrawal(MerchantWithdrawal wd) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(wd.id()))
                .put("tenantId", wd.tenantId())
                .put("withdrawalNo", wd.withdrawalNo())
                .put("idempotencyKey", wd.idempotencyKey())
                .put("merchantId", Long.toUnsignedString(wd.merchantId()))
                .put("amountCents", wd.amountCents())
                .put("currency", wd.currency())
                .put("bankName", wd.bankName())
                .put("bankAccountHolder", wd.bankAccountHolder())
                .put("bankAccountMasked", wd.bankAccountMasked())
                .put("status", wd.status())
                .put("appliedBy", Long.toUnsignedString(wd.appliedBy()))
                .put("version", wd.version())
                .put("createdAt", utc(wd.createdAt()))
                .put("updatedAt", utc(wd.updatedAt()));
        if (wd.settlementNo() != null) {
            json.put("settlementNo", wd.settlementNo());
        }
        if (wd.payoutAccountNo() != null) {
            json.put("payoutAccountNo", wd.payoutAccountNo());
        }
        if (wd.ledgerHoldId() != null) {
            json.put("ledgerHoldId", wd.ledgerHoldId());
        }
        if (wd.payoutChannel() != null) {
            json.put("payoutChannel", wd.payoutChannel());
        }
        if (wd.payoutRequestNo() != null) {
            json.put("payoutRequestNo", wd.payoutRequestNo());
        }
        if (wd.gatewayPayoutNo() != null) {
            json.put("gatewayPayoutNo", wd.gatewayPayoutNo());
        }
        if (wd.payoutOutcomeStatus() != null) {
            json.put("payoutOutcomeStatus", wd.payoutOutcomeStatus());
        }
        if (wd.payoutLedgerTxId() != null) {
            json.put("payoutLedgerTxId", wd.payoutLedgerTxId());
        }
        if (wd.failedReason() != null) {
            json.put("failedReason", wd.failedReason());
        }
        if (wd.reviewedBy() != null) {
            json.put("reviewedBy", Long.toUnsignedString(wd.reviewedBy()));
        }
        if (wd.reviewedAt() != null) {
            json.put("reviewedAt", utc(wd.reviewedAt()));
        }
        if (wd.paidAt() != null) {
            json.put("paidAt", utc(wd.paidAt()));
        }
        if (wd.lastQueriedAt() != null) {
            json.put("lastQueriedAt", utc(wd.lastQueriedAt()));
        }
        return json;
    }

    static JsonObject payoutAccount(MerchantPayoutAccount acc) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(acc.id()))
                .put("accountNo", acc.accountNo())
                .put("merchantId", Long.toUnsignedString(acc.merchantId()))
                .put("channelType", acc.channelType())
                .put("accountName", acc.accountName())
                .put("accountHolder", acc.accountHolder())
                .put("accountIdentifierMasked", acc.accountIdentifierMasked())
                .put("isDefault", acc.isDefault())
                .put("status", acc.status())
                .put("version", acc.version())
                .put("createdAt", utc(acc.createdAt()))
                .put("updatedAt", utc(acc.updatedAt()));
        if (acc.extraMetaJson() != null && !acc.extraMetaJson().isBlank()) {
            json.put("extraMeta", new JsonObject(acc.extraMetaJson()));
        }
        return json;
    }

    static JsonObject payoutAccountList(List<MerchantPayoutAccount> list) {
        var items = new JsonArray();
        for (MerchantPayoutAccount acc : list) {
            items.add(payoutAccount(acc));
        }
        return new JsonObject().put("items", items);
    }

    static JsonObject withdrawalLog(WithdrawalLog log) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(log.id()))
                .put("withdrawalId", Long.toUnsignedString(log.withdrawalId()))
                .put("withdrawalNo", log.withdrawalNo())
                .put("toStatus", log.toStatus())
                .put("action", log.action())
                .put("actorType", log.actorType())
                .put("createdAt", utc(log.createdAt()));
        if (log.fromStatus() != null) {
            json.put("fromStatus", log.fromStatus());
        }
        if (log.actorId() != null) {
            json.put("actorId", Long.toUnsignedString(log.actorId()));
        }
        if (log.remark() != null) {
            json.put("remark", log.remark());
        }
        return json;
    }

    static JsonObject withdrawalDetail(WithdrawalDetail detail) {
        var logs = new JsonArray();
        for (WithdrawalLog log : detail.logs()) {
            logs.add(withdrawalLog(log));
        }
        return new JsonObject()
                .put("withdrawal", withdrawal(detail.withdrawal()))
                .put("logs", logs)
                .put("idempotentReplay", detail.idempotentReplay());
    }

    static JsonObject withdrawalPage(PageResult<WithdrawalDetail> page) {
        return page(page, B2b2cJson::withdrawalDetail);
    }

    // ---- Core domain views adapted for merchant portal endpoints ----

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
        if (spu.subtitle() != null) json.put("subtitle", spu.subtitle());
        if (spu.mainImageUrl() != null) json.put("mainImageUrl", spu.mainImageUrl());
        if (spu.auditRemark() != null) json.put("auditRemark", spu.auditRemark());
        if (spu.auditedBy() != null) json.put("auditedBy", spu.auditedBy());
        if (spu.auditedAt() != null) json.put("auditedAt", utc(spu.auditedAt()));
        if (spu.shippingTemplateId() != null) json.put("shippingTemplateId", Long.toUnsignedString(spu.shippingTemplateId()));
        if (spu.attributes() != null) json.put("attributes", new JsonObject(spu.attributes()));
        json.put("guarantees", MallCoreJson.guaranteeList(spu.guarantees()));
        return json;
    }

    static JsonObject spuPage(PageResult<Spu> page) {
        return page(page, B2b2cJson::spu);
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
        if (order.receiverProvince() != null) json.put("receiverProvince", order.receiverProvince());
        if (order.receiverCity() != null) json.put("receiverCity", order.receiverCity());
        if (order.receiverDistrict() != null) json.put("receiverDistrict", order.receiverDistrict());
        if (order.receiverRegionCode() != null) json.put("receiverRegionCode", order.receiverRegionCode());
        if (order.buyerRemark() != null) json.put("buyerRemark", order.buyerRemark());
        if (order.payLedgerTxId() != null) json.put("payLedgerTxId", Long.toUnsignedString(order.payLedgerTxId()));
        if (order.settlementLedgerTxId() != null) json.put("settlementLedgerTxId", Long.toUnsignedString(order.settlementLedgerTxId()));
        if (order.paidAt() != null) json.put("paidAt", utc(order.paidAt()));
        if (order.completedAt() != null) json.put("completedAt", utc(order.completedAt()));
        if (order.closedAt() != null) json.put("closedAt", utc(order.closedAt()));
        if (order.closeReason() != null) json.put("closeReason", order.closeReason());
        return json;
    }

    static JsonObject orderPage(PageResult<MallOrder> page) {
        return page(page, B2b2cJson::order);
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
        return page(page, B2b2cJson::inventoryLog);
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
        return page(page, B2b2cJson::shippingTemplateDetail);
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
        return page(page, B2b2cJson::couponTemplate);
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
                .put("shippedAt", utc(s.shippedAt()))
                .put("createdAt", utc(s.createdAt()));
        if (s.remark() != null) sJson.put("remark", s.remark());
        if (s.shippedBy() != null) sJson.put("shippedBy", Long.toUnsignedString(s.shippedBy()));
        if (s.deliveredAt() != null) sJson.put("deliveredAt", utc(s.deliveredAt()));
        if (s.lastTrackedAt() != null) sJson.put("lastTrackedAt", utc(s.lastTrackedAt()));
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
                    .put("createdAt", utc(item.createdAt())));
        }
        return new JsonObject().put("shipment", sJson).put("items", items);
    }

    static JsonObject afterSale(AfterSale as) {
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
        if (as.refundNo() != null) asJson.put("refundNo", as.refundNo());
        if (as.description() != null) asJson.put("description", as.description());
        if (as.returnCarrierCode() != null) asJson.put("returnCarrierCode", as.returnCarrierCode());
        if (as.returnTrackingNo() != null) asJson.put("returnTrackingNo", as.returnTrackingNo());
        if (as.returnShippedAt() != null) asJson.put("returnShippedAt", utc(as.returnShippedAt()));
        if (as.merchantReviewedBy() != null) asJson.put("merchantReviewedBy", Long.toUnsignedString(as.merchantReviewedBy()));
        if (as.merchantReviewedAt() != null) asJson.put("merchantReviewedAt", utc(as.merchantReviewedAt()));
        if (as.merchantReviewRemark() != null) asJson.put("merchantReviewRemark", as.merchantReviewRemark());
        if (as.merchantDeadlineAt() != null) asJson.put("merchantDeadlineAt", utc(as.merchantDeadlineAt()));
        if (as.arbitratedBy() != null) asJson.put("arbitratedBy", Long.toUnsignedString(as.arbitratedBy()));
        if (as.arbitratedAt() != null) asJson.put("arbitratedAt", utc(as.arbitratedAt()));
        if (as.arbitrationRemark() != null) asJson.put("arbitrationRemark", as.arbitrationRemark());
        if (as.gatewayRefundNo() != null) asJson.put("gatewayRefundNo", as.gatewayRefundNo());
        if (as.refundLedgerTxId() != null) asJson.put("refundLedgerTxId", Long.toUnsignedString(as.refundLedgerTxId()));
        if (as.refundedAt() != null) asJson.put("refundedAt", utc(as.refundedAt()));
        return asJson;
    }

    static JsonObject afterSalePage(PageResult<AfterSale> page) {
        return page(page, B2b2cJson::afterSale);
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
                    .put("createdAt", utc(item.createdAt())));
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
                    .put("createdAt", utc(log.createdAt()));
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

    static JsonObject categoryCommissionRule(MerchantCategoryCommissionService.CategoryCommissionRule rule) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(rule.id()))
                .put("tenantId", rule.tenantId())
                .put("merchantId", Long.toUnsignedString(rule.merchantId()))
                .put("categoryId", Long.toUnsignedString(rule.categoryId()))
                .put("commissionBps", rule.commissionBps())
                .put("status", rule.status())
                .put("createdAt", utc(rule.createdAt()))
                .put("updatedAt", utc(rule.updatedAt()));
        if (rule.remark() != null) {
            json.put("remark", rule.remark());
        }
        return json;
    }

    static JsonObject categoryCommissionList(List<MerchantCategoryCommissionService.CategoryCommissionRule> rules) {
        var items = new JsonArray();
        for (MerchantCategoryCommissionService.CategoryCommissionRule rule : rules) {
            items.add(categoryCommissionRule(rule));
        }
        return new JsonObject().put("items", items);
    }

    static JsonObject settlementJobRun(B2b2cSettlementBatchService.SettlementJobRun run) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(run.id()))
                .put("tenantId", run.tenantId())
                .put("runNo", run.runNo())
                .put("triggerType", run.triggerType())
                .put("periodStart", utc(run.periodStart()))
                .put("periodEnd", utc(run.periodEnd()))
                .put("totalMerchants", run.totalMerchants())
                .put("generatedCount", run.generatedCount())
                .put("skippedEmptyCount", run.skippedEmptyCount())
                .put("failedCount", run.failedCount())
                .put("startedAt", utc(run.startedAt()))
                .put("finishedAt", utc(run.finishedAt()))
                .put("createdAt", utc(run.createdAt()));
        if (run.detailJson() != null) {
            json.put("detail", run.detailJson());
        }
        return json;
    }

    static JsonObject settlementJobRunPage(PageResult<B2b2cSettlementBatchService.SettlementJobRun> page) {
        return page(page, B2b2cJson::settlementJobRun);
    }

    static JsonObject debtLog(MerchantDebtLog log) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(log.id()))
                .put("tenantId", log.tenantId())
                .put("merchantId", Long.toUnsignedString(log.merchantId()))
                .put("changeType", log.changeType())
                .put("deltaCents", log.deltaCents())
                .put("balanceAfterCents", log.balanceAfterCents())
                .put("refType", log.refType())
                .put("refNo", log.refNo())
                .put("idempotencyKey", log.idempotencyKey())
                .put("createdAt", utc(log.createdAt()));
        if (log.operatorId() != null) {
            json.put("operatorId", Long.toUnsignedString(log.operatorId()));
        }
        if (log.remark() != null) {
            json.put("remark", log.remark());
        }
        return json;
    }

    static JsonObject merchantDebtSummary(MerchantDebtSummary summary) {
        return new JsonObject()
                .put("merchantId", Long.toUnsignedString(summary.merchantId()))
                .put("debtBalanceCents", summary.debtBalanceCents())
                .put("payableAvailableCents", summary.payableAvailableCents())
                .put("logs", page(summary.logs(), B2b2cJson::debtLog));
    }

    static JsonObject repayDebtResult(RepayDebtResult result) {
        return new JsonObject()
                .put("merchantId", Long.toUnsignedString(result.merchantId()))
                .put("debtBalanceCents", result.debtBalanceCents())
                .put("payableAvailableCents", result.payableAvailableCents())
                .put("log", debtLog(result.log()))
                .put("idempotentReplay", result.idempotentReplay());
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

    static JsonObject depositLog(DepositLog log) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(log.id()))
                .put("merchantId", Long.toUnsignedString(log.merchantId()))
                .put("changeType", log.changeType())
                .put("deltaCents", log.deltaCents())
                .put("balanceAfterCents", log.balanceAfterCents())
                .put("ledgerTxId", log.ledgerTxId() == null ? null : Long.toUnsignedString(log.ledgerTxId()))
                .put("idempotencyKey", log.idempotencyKey())
                .put("operatorId", log.operatorId() == null ? null : Long.toUnsignedString(log.operatorId()))
                .put("remark", log.remark())
                .put("createdAt", utc(log.createdAt()));
    }

    static JsonObject depositSummary(DepositSummary summary) {
        return new JsonObject()
                .put("merchantId", Long.toUnsignedString(summary.merchantId()))
                .put("depositBalanceCents", summary.depositBalanceCents())
                .put("logs", page(summary.logs(), B2b2cJson::depositLog));
    }

    static JsonObject depositOperateResult(DepositOperateResult res) {
        return new JsonObject()
                .put("merchantId", Long.toUnsignedString(res.merchantId()))
                .put("changeType", res.changeType())
                .put("amountCents", res.amountCents())
                .put("depositBalanceAfterCents", res.depositBalanceAfterCents())
                .put("ledgerTxId", res.ledgerTxId() == null ? null : Long.toUnsignedString(res.ledgerTxId()))
                .put("idempotentReplay", res.idempotentReplay());
    }

    static JsonObject shopCategory(ShopCategory c) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(c.id()))
                .put("merchantId", Long.toUnsignedString(c.merchantId()))
                .put("parentId", Long.toUnsignedString(c.parentId()))
                .put("name", c.name())
                .put("level", c.level())
                .put("sortOrder", c.sortOrder())
                .put("status", c.status())
                .put("version", c.version())
                .put("createdAt", utc(c.createdAt()))
                .put("updatedAt", utc(c.updatedAt()));
    }

    static JsonObject shopCategoryNode(ShopCategoryTreeNode node) {
        var children = new JsonArray();
        for (ShopCategoryTreeNode child : node.children()) {
            children.add(shopCategoryNode(child));
        }
        ShopCategory c = node.category();
        return new JsonObject()
                .put("id", Long.toUnsignedString(c.id()))
                .put("merchantId", Long.toUnsignedString(c.merchantId()))
                .put("parentId", Long.toUnsignedString(c.parentId()))
                .put("name", c.name())
                .put("level", c.level())
                .put("sortOrder", c.sortOrder())
                .put("status", c.status())
                .put("version", c.version())
                .put("children", children);
    }

    static JsonObject shopCategoryTree(List<ShopCategoryTreeNode> nodes) {
        var items = new JsonArray();
        for (ShopCategoryTreeNode node : nodes) {
            items.add(shopCategoryNode(node));
        }
        return new JsonObject().put("items", items);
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

    private static String utc(Instant instant) {
        return UTC_MILLIS.format(instant.truncatedTo(ChronoUnit.MILLIS));
    }
}
