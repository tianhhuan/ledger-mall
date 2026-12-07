package io.ledgermall.b2b2c;

import io.ledgermall.b2b2c.B2b2cMerchantDebtService.MerchantDebtLog;
import io.ledgermall.b2b2c.B2b2cMerchantDebtService.MerchantDebtSummary;
import io.ledgermall.b2b2c.B2b2cMerchantDebtService.RepayDebtResult;
import io.ledgermall.b2b2c.MerchantSettlement.SettlementDetail;
import io.ledgermall.b2b2c.MerchantSettlement.SettlementItem;
import io.ledgermall.b2b2c.MerchantWithdrawal.WithdrawalDetail;
import io.ledgermall.b2b2c.MerchantWithdrawal.WithdrawalLog;
import io.ledgermall.core.model.PageResult;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.util.List;

final class B2b2cFinanceJson {
    private B2b2cFinanceJson() {}

    static JsonObject settlement(MerchantSettlement s) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(s.id()))
                .put("tenantId", s.tenantId())
                .put("settlementNo", s.settlementNo())
                .put("merchantId", Long.toUnsignedString(s.merchantId()))
                .put("periodStart", B2b2cJson.utc(s.periodStart()))
                .put("periodEnd", B2b2cJson.utc(s.periodEnd()))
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
                .put("createdAt", B2b2cJson.utc(s.createdAt()))
                .put("updatedAt", B2b2cJson.utc(s.updatedAt()));
        if (s.withdrawalNo() != null) json.put("withdrawalNo", s.withdrawalNo());
        if (s.confirmedBy() != null) json.put("confirmedBy", Long.toUnsignedString(s.confirmedBy()));
        if (s.confirmedAt() != null) json.put("confirmedAt", B2b2cJson.utc(s.confirmedAt()));
        if (s.paidAt() != null) json.put("paidAt", B2b2cJson.utc(s.paidAt()));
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
                .put("bizSettledAt", B2b2cJson.utc(item.bizSettledAt()))
                .put("createdAt", B2b2cJson.utc(item.createdAt()));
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
        return B2b2cJson.page(page, B2b2cFinanceJson::settlementDetail);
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
                .put("createdAt", B2b2cJson.utc(wd.createdAt()))
                .put("updatedAt", B2b2cJson.utc(wd.updatedAt()));
        if (wd.settlementNo() != null) json.put("settlementNo", wd.settlementNo());
        if (wd.payoutAccountNo() != null) json.put("payoutAccountNo", wd.payoutAccountNo());
        if (wd.ledgerHoldId() != null) json.put("ledgerHoldId", wd.ledgerHoldId());
        if (wd.payoutChannel() != null) json.put("payoutChannel", wd.payoutChannel());
        if (wd.payoutRequestNo() != null) json.put("payoutRequestNo", wd.payoutRequestNo());
        if (wd.gatewayPayoutNo() != null) json.put("gatewayPayoutNo", wd.gatewayPayoutNo());
        if (wd.payoutOutcomeStatus() != null) json.put("payoutOutcomeStatus", wd.payoutOutcomeStatus());
        if (wd.payoutLedgerTxId() != null) json.put("payoutLedgerTxId", wd.payoutLedgerTxId());
        if (wd.failedReason() != null) json.put("failedReason", wd.failedReason());
        if (wd.reviewedBy() != null) json.put("reviewedBy", Long.toUnsignedString(wd.reviewedBy()));
        if (wd.reviewedAt() != null) json.put("reviewedAt", B2b2cJson.utc(wd.reviewedAt()));
        if (wd.paidAt() != null) json.put("paidAt", B2b2cJson.utc(wd.paidAt()));
        if (wd.lastQueriedAt() != null) json.put("lastQueriedAt", B2b2cJson.utc(wd.lastQueriedAt()));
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
                .put("createdAt", B2b2cJson.utc(acc.createdAt()))
                .put("updatedAt", B2b2cJson.utc(acc.updatedAt()));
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
                .put("createdAt", B2b2cJson.utc(log.createdAt()));
        if (log.fromStatus() != null) json.put("fromStatus", log.fromStatus());
        if (log.actorId() != null) json.put("actorId", Long.toUnsignedString(log.actorId()));
        if (log.remark() != null) json.put("remark", log.remark());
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
        return B2b2cJson.page(page, B2b2cFinanceJson::withdrawalDetail);
    }

    static JsonObject categoryCommissionRule(MerchantCategoryCommissionService.CategoryCommissionRule rule) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(rule.id()))
                .put("tenantId", rule.tenantId())
                .put("merchantId", Long.toUnsignedString(rule.merchantId()))
                .put("categoryId", Long.toUnsignedString(rule.categoryId()))
                .put("commissionBps", rule.commissionBps())
                .put("status", rule.status())
                .put("createdAt", B2b2cJson.utc(rule.createdAt()))
                .put("updatedAt", B2b2cJson.utc(rule.updatedAt()));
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
                .put("periodStart", B2b2cJson.utc(run.periodStart()))
                .put("periodEnd", B2b2cJson.utc(run.periodEnd()))
                .put("totalMerchants", run.totalMerchants())
                .put("generatedCount", run.generatedCount())
                .put("skippedEmptyCount", run.skippedEmptyCount())
                .put("failedCount", run.failedCount())
                .put("startedAt", B2b2cJson.utc(run.startedAt()))
                .put("finishedAt", B2b2cJson.utc(run.finishedAt()))
                .put("createdAt", B2b2cJson.utc(run.createdAt()));
        if (run.detailJson() != null) {
            json.put("detail", run.detailJson());
        }
        return json;
    }

    static JsonObject settlementJobRunPage(PageResult<B2b2cSettlementBatchService.SettlementJobRun> page) {
        return B2b2cJson.page(page, B2b2cFinanceJson::settlementJobRun);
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
                .put("createdAt", B2b2cJson.utc(log.createdAt()));
        if (log.operatorId() != null) json.put("operatorId", Long.toUnsignedString(log.operatorId()));
        if (log.remark() != null) json.put("remark", log.remark());
        return json;
    }

    static JsonObject merchantDebtSummary(MerchantDebtSummary summary) {
        return new JsonObject()
                .put("merchantId", Long.toUnsignedString(summary.merchantId()))
                .put("debtBalanceCents", summary.debtBalanceCents())
                .put("payableAvailableCents", summary.payableAvailableCents())
                .put("logs", B2b2cJson.page(summary.logs(), B2b2cFinanceJson::debtLog));
    }

    static JsonObject repayDebtResult(RepayDebtResult result) {
        return new JsonObject()
                .put("merchantId", Long.toUnsignedString(result.merchantId()))
                .put("debtBalanceCents", result.debtBalanceCents())
                .put("payableAvailableCents", result.payableAvailableCents())
                .put("log", debtLog(result.log()))
                .put("idempotentReplay", result.idempotentReplay());
    }
}
