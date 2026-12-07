package io.ledgermall.b2b2c;

import io.ledgermall.b2b2c.MerchantApplication.ApplicationResult;
import io.ledgermall.b2b2c.MerchantDepositService.DepositLog;
import io.ledgermall.b2b2c.MerchantDepositService.DepositOperateResult;
import io.ledgermall.b2b2c.MerchantDepositService.DepositSummary;
import io.ledgermall.b2b2c.MerchantPortalAuthService.LoginResult;
import io.ledgermall.b2b2c.MerchantPortalAuthService.MeResult;
import io.ledgermall.b2b2c.MerchantShopCategoryService.ShopCategory;
import io.ledgermall.b2b2c.MerchantShopCategoryService.ShopCategoryTreeNode;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.spi.MallLedgerPort.LedgerAccountBalance;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.util.List;

final class B2b2cMerchantJson {
    private B2b2cMerchantJson() {}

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
                .put("createdAt", B2b2cJson.utc(app.createdAt()))
                .put("updatedAt", B2b2cJson.utc(app.updatedAt()));
        if (app.approvedMerchantId() != null) {
            json.put("approvedMerchantId", Long.toUnsignedString(app.approvedMerchantId()));
        }
        if (app.reviewedBy() != null) {
            json.put("reviewedBy", Long.toUnsignedString(app.reviewedBy()));
        }
        if (app.reviewedAt() != null) {
            json.put("reviewedAt", B2b2cJson.utc(app.reviewedAt()));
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
        return B2b2cJson.page(page, B2b2cMerchantJson::application);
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
                .put("createdAt", B2b2cJson.utc(m.createdAt()))
                .put("updatedAt", B2b2cJson.utc(m.updatedAt()));
        if (m.operateStatus() != null) json.put("operateStatus", m.operateStatus());
        if (m.applicationNo() != null) json.put("applicationNo", m.applicationNo());
        if (m.businessLicenseNo() != null) json.put("businessLicenseNo", m.businessLicenseNo());
        if (m.contactName() != null) json.put("contactName", m.contactName());
        if (m.contactMobile() != null) json.put("contactMobile", m.contactMobile());
        if (m.settlementBankName() != null) json.put("settlementBankName", m.settlementBankName());
        if (m.settlementBankAccountHolder() != null) {
            json.put("settlementBankAccountHolder", m.settlementBankAccountHolder());
        }
        if (m.settlementBankAccountMasked() != null) {
            json.put("settlementBankAccountMasked", m.settlementBankAccountMasked());
        }
        if (m.defaultCommissionBps() != null) json.put("defaultCommissionBps", m.defaultCommissionBps());
        if (m.minWithdrawCents() != null) json.put("minWithdrawCents", m.minWithdrawCents());
        if (m.profileVersion() != null) json.put("profileVersion", m.profileVersion());
        json.put("productAuditExempt", m.productAuditExempt());
        if (m.settlementDelayDays() != null) json.put("settlementDelayDays", m.settlementDelayDays());
        if (m.settlementBalance() != null) json.put("settlementBalance", ledgerBalance(m.settlementBalance()));
        if (m.depositBalance() != null) json.put("depositBalance", ledgerBalance(m.depositBalance()));
        return json;
    }

    static JsonObject merchantPage(PageResult<MerchantView> page) {
        return B2b2cJson.page(page, B2b2cMerchantJson::merchant);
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
                .put("createdAt", B2b2cJson.utc(op.createdAt()))
                .put("updatedAt", B2b2cJson.utc(op.updatedAt()));
        if (op.mobile() != null) json.put("mobile", op.mobile());
        if (op.lastLoginAt() != null) json.put("lastLoginAt", B2b2cJson.utc(op.lastLoginAt()));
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
                .put("createdAt", B2b2cJson.utc(log.createdAt()));
    }

    static JsonObject depositSummary(DepositSummary summary) {
        return new JsonObject()
                .put("merchantId", Long.toUnsignedString(summary.merchantId()))
                .put("depositBalanceCents", summary.depositBalanceCents())
                .put("logs", B2b2cJson.page(summary.logs(), B2b2cMerchantJson::depositLog));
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
                .put("createdAt", B2b2cJson.utc(c.createdAt()))
                .put("updatedAt", B2b2cJson.utc(c.updatedAt()));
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
}
