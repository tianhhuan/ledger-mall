package io.ledgermall.channels;

import io.ledgermall.channels.ChannelTransferOutcome.Status;
import io.ledgermall.channels.PaymentChannelConfigLoader.AlipayConfig;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import java.util.Locale;
import java.util.Objects;

/**
 * Pure non-blocking Alipay single-account transfer client
 * ({@code alipay.fund.trans.uni.transfer} &amp; {@code alipay.fund.trans.common.query}).
 */
public final class AlipayTransferClient {
    private final AlipayRsa2Gateway alipayGateway;
    private final AlipayConfig config;

    public AlipayTransferClient(Vertx vertx, AlipayConfig config) {
        Objects.requireNonNull(vertx, "vertx");
        this.config = Objects.requireNonNull(config, "config");
        this.alipayGateway = new AlipayRsa2Gateway(vertx, config);
    }

    public boolean isConfigured() {
        return config.isConfigured();
    }

    public Future<ChannelTransferOutcome> transfer(String outBizNo, long amountCents,
                                                   String identity, String identityType,
                                                   String payeeName, String remark) {
        if (!isConfigured()) {
            return Future.succeededFuture(new ChannelTransferOutcome(
                    Status.FAILED, null, null, "CHANNEL_UNCONFIGURED",
                    "ALIPAY_TRANSFER is not configured", null));
        }
        if (identity == null || identity.isBlank()) {
            return Future.succeededFuture(new ChannelTransferOutcome(
                    Status.FAILED, null, null, "MISSING_PAYEE",
                    "Alipay payee identity is required", null));
        }
        String effectiveIdentityType = (identityType == null || identityType.isBlank())
                ? "ALIPAY_LOGON_ID" : identityType.strip().toUpperCase(Locale.ROOT);
        var payeeInfo = new JsonObject()
                .put("identity", identity.strip())
                .put("identity_type", effectiveIdentityType);
        if (payeeName != null && !payeeName.isBlank()) {
            payeeInfo.put("name", payeeName.strip());
        }
        var biz = new JsonObject()
                .put("out_biz_no", outBizNo)
                .put("trans_amount", AlipayRsa2Crypto.centsToYuanString(amountCents))
                .put("product_code", "TRANS_ACCOUNT_NO_PWD")
                .put("biz_scene", "DIRECT_TRANSFER")
                .put("order_title", "商户结算打款 " + outBizNo)
                .put("payee_info", payeeInfo);
        if (remark != null && !remark.isBlank()) {
            biz.put("remark", remark);
        }
        return alipayGateway.executeGatewayMethod("alipay.fund.trans.uni.transfer", biz, null, null)
                .map(resp -> {
                    JsonObject node = AlipayRsa2Gateway.extractResponseNode(
                            resp, "alipay_fund_trans_uni_transfer_response");
                    return mapTransferNode(node, resp.encode());
                })
                .recover(cause -> Future.succeededFuture(new ChannelTransferOutcome(
                        Status.UNKNOWN, null, null, "NETWORK_OR_TIMEOUT", cause.getMessage(), null)));
    }

    public Future<ChannelTransferOutcome> queryTransfer(String outBizNo) {
        if (!isConfigured()) {
            return Future.succeededFuture(new ChannelTransferOutcome(
                    Status.UNKNOWN, null, null, "CHANNEL_UNCONFIGURED",
                    "ALIPAY_TRANSFER is not configured", null));
        }
        var biz = new JsonObject()
                .put("product_code", "TRANS_ACCOUNT_NO_PWD")
                .put("biz_scene", "DIRECT_TRANSFER")
                .put("out_biz_no", outBizNo);
        return alipayGateway.executeGatewayMethod("alipay.fund.trans.common.query", biz, null, null)
                .map(resp -> {
                    JsonObject node = AlipayRsa2Gateway.extractResponseNode(
                            resp, "alipay_fund_trans_common_query_response");
                    return mapTransferNode(node, resp.encode());
                })
                .recover(cause -> Future.succeededFuture(new ChannelTransferOutcome(
                        Status.UNKNOWN, null, null, "NETWORK_OR_TIMEOUT", cause.getMessage(), null)));
    }

    private static ChannelTransferOutcome mapTransferNode(JsonObject node, String raw) {
        String code = node.getString("code", "");
        if (!"10000".equals(code)) {
            String subCode = node.getString("sub_code", code);
            if ("SYSTEM_ERROR".equals(subCode) || "ISP.UNKNOWN_ERROR".equals(subCode)) {
                return new ChannelTransferOutcome(Status.UNKNOWN, null, null, subCode,
                        node.getString("sub_msg", node.getString("msg")), raw);
            }
            return new ChannelTransferOutcome(Status.FAILED, null, null, subCode,
                    node.getString("sub_msg", node.getString("msg", "Alipay transfer failed")), raw);
        }
        String orderId = node.getString("order_id");
        String statusStr = node.getString("status", "SUCCESS").toUpperCase(Locale.ROOT);
        Status status = switch (statusStr) {
            case "SUCCESS" -> Status.SUCCEEDED;
            case "DEALING", "INIT" -> Status.PENDING;
            case "FAIL", "REFUND" -> Status.FAILED;
            default -> Status.UNKNOWN;
        };
        return new ChannelTransferOutcome(
                status, orderId, null,
                status == Status.FAILED ? statusStr : null,
                node.getString("fail_reason"), raw);
    }
}
