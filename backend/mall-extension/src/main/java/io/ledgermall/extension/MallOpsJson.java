package io.ledgermall.extension;

import io.ledgermall.core.model.PageResult;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.util.List;

final class MallOpsJson {
    private MallOpsJson() {}

    static JsonObject reconcileLog(MallOpsReconcileService.ReconcileLogRecord log) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(log.id()))
                .put("runNo", log.runNo())
                .put("triggerType", log.triggerType())
                .put("ledgerCode", log.ledgerCode())
                .put("balanced", log.balanced())
                .put("accountCount", log.accountCount())
                .put("discrepancyCount", log.discrepancyCount())
                .put("startedAt", MallJson.utc(log.startedAt()))
                .put("finishedAt", MallJson.utc(log.finishedAt()))
                .put("createdAt", MallJson.utc(log.createdAt()));
        if (log.detailJson() != null) {
            json.put("detail", log.detailJson());
        }
        return json;
    }

    static JsonObject reconcileLogPage(PageResult<MallOpsReconcileService.ReconcileLogRecord> page) {
        return MallJson.page(page, MallOpsJson::reconcileLog);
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
            json.put("updatedAt", MallJson.utc(v.updatedAt()));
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
                .put("receivedAt", MallJson.utc(log.receivedAt()))
                .put("createdAt", MallJson.utc(log.createdAt()));
        if (log.eventId() != null) json.put("eventId", log.eventId());
        if (log.bizNo() != null) json.put("bizNo", log.bizNo());
        if (log.gatewayTradeNo() != null) json.put("gatewayTradeNo", log.gatewayTradeNo());
        if (log.errorMessage() != null) json.put("errorMessage", log.errorMessage());
        if (log.processedAt() != null) json.put("processedAt", MallJson.utc(log.processedAt()));
        return json;
    }

    static JsonObject callbackLogPage(PageResult<MallChannelOpsService.CallbackLogRecord> page) {
        return MallJson.page(page, MallOpsJson::callbackLog);
    }

    static JsonObject compensateResult(MallPaymentCompensatorService.CompensateResult r) {
        return new JsonObject()
                .put("checkedUnpaidCount", r.checkedUnpaidCount())
                .put("recoveredPaidCount", r.recoveredPaidCount())
                .put("closedTimeoutCount", r.closedTimeoutCount())
                .put("checkedRefundingCount", r.checkedRefundingCount())
                .put("convergedRefundCount", r.convergedRefundCount())
                .put("checkedPayoutCount", r.checkedPayoutCount())
                .put("convergedPayoutCount", r.convergedPayoutCount())
                .put("checkedExpiredGroupCount", r.checkedExpiredGroupCount())
                .put("failedGroupCount", r.failedGroupCount())
                .put("checkedFailedGroupCount", r.checkedFailedGroupCount())
                .put("refundedParticipantCount", r.refundedParticipantCount())
                .put("failedRefundCount", r.failedRefundCount());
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
                .put("reconciledAt", MallJson.utc(b.reconciledAt()))
                .put("createdAt", MallJson.utc(b.createdAt()));
        if (b.errorMessage() != null) {
            json.put("errorMessage", b.errorMessage());
        }
        return json;
    }

    static JsonObject channelBillBatchPage(PageResult<MallChannelOpsService.ChannelBillBatchRecord> page) {
        return MallJson.page(page, MallOpsJson::channelBillBatch);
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
                .put("createdAt", MallJson.utc(item.createdAt()));
        if (item.bizNo() != null) json.put("bizNo", item.bizNo());
        if (item.gatewayTradeNo() != null) json.put("gatewayTradeNo", item.gatewayTradeNo());
        if (item.discrepancyReason() != null) json.put("discrepancyReason", item.discrepancyReason());
        if (item.tradeTime() != null) json.put("tradeTime", MallJson.utc(item.tradeTime()));
        return json;
    }

    static JsonObject channelBillItemPage(PageResult<MallChannelOpsService.ChannelBillItemRecord> page) {
        return MallJson.page(page, MallOpsJson::channelBillItem);
    }
}
