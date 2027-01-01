package io.ledgermall.extension;

import io.ledgermall.channels.AlipayRsa2Crypto;
import io.ledgermall.channels.AlipayRsa2Gateway;
import io.ledgermall.channels.PaymentChannelConfigLoader.AlipayConfig;
import io.ledgermall.channels.WechatPayV3Gateway;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.spi.PaymentGateway.RawPaymentCallback;
import io.ledgermall.core.spi.PaymentGatewayRegistry;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Native Vert.x root webhook routes bypassing HttpVerticle's strict application/json contract validation,
 * reading raw request payloads for WeChat Pay V3 (JSON + AEAD_AES_256_GCM) and Alipay (form-urlencoded RSA2).
 */
final class MallWebhookRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(MallWebhookRoutes.class);

    private final PaymentGatewayRegistry gatewayRegistry;
    private final AlipayConfig alipayConfig;
    private final OrderService orderService;
    private final AfterSaleService afterSaleService;
    private final MallChannelOpsService channelOpsService;

    MallWebhookRoutes(PaymentGatewayRegistry gatewayRegistry,
                      AlipayConfig alipayConfig,
                      OrderService orderService,
                      AfterSaleService afterSaleService,
                      MallChannelOpsService channelOpsService) {
        this.gatewayRegistry = Objects.requireNonNull(gatewayRegistry, "gatewayRegistry");
        this.alipayConfig = Objects.requireNonNull(alipayConfig, "alipayConfig");
        this.orderService = Objects.requireNonNull(orderService, "orderService");
        this.afterSaleService = Objects.requireNonNull(afterSaleService, "afterSaleService");
        this.channelOpsService = Objects.requireNonNull(channelOpsService, "channelOpsService");
    }

    void register(Router rootRouter) {
        BodyHandler rawBodyHandler = BodyHandler.create(false).setBodyLimit(1024 * 1024);
        rootRouter.post("/api/v1/mall/webhooks/wechat/pay")
                .handler(rawBodyHandler)
                .handler(this::handleWechatPayWebhook);
        rootRouter.post("/api/v1/mall/webhooks/wechat/refund")
                .handler(rawBodyHandler)
                .handler(this::handleWechatRefundWebhook);
        rootRouter.post("/api/v1/mall/webhooks/alipay")
                .handler(rawBodyHandler)
                .handler(this::handleAlipayWebhook);
    }

    private static MallScope resolveWebhookScope(RoutingContext ctx) {
        String tenantId = MallScope.resolveTenantId(
                ctx.get("mallTenantId"), ctx.request().getHeader("X-Tenant-Id"), 0L);
        return MallScope.system(tenantId);
    }

    private void handleWechatPayWebhook(RoutingContext ctx) {
        String rawBody = ctx.body() == null ? "" : ctx.body().asString();
        Map<String, String> headers = extractHeaders(ctx);
        MallScope scope = resolveWebhookScope(ctx);
        var gwOpt = gatewayRegistry.find(WechatPayV3Gateway.CHANNEL_CODE);
        if (gwOpt.isEmpty() || !gwOpt.get().isConfigured()) {
            replyWechat(ctx, 503, "FAIL", "WECHAT_PAY is not configured");
            return;
        }
        var gw = gwOpt.get();
        gw.verifyAndParseCallback(scope, new RawPaymentCallback(rawBody, null, headers))
                .compose(verified -> channelOpsService.recordVerifiedCallbackAndCheckReplay(
                                scope.tenantId(), WechatPayV3Gateway.CHANNEL_CODE, "PAY",
                                verified.eventId(), verified.payOrderNo(), verified.gatewayTradeNo(),
                                headers, rawBody, verified.rawPayload())
                        .compose(rec -> {
                            if (rec.duplicateIgnored()) {
                                return Future.succeededFuture();
                            }
                            return orderService.captureVerifiedPayment(scope, WechatPayV3Gateway.CHANNEL_CODE, verified)
                                    .compose(ignored -> channelOpsService.markCallbackProcessed(
                                            scope.tenantId(), rec.id(), "PROCESSED", null))
                                    .recover(err -> channelOpsService.markCallbackProcessed(
                                                    scope.tenantId(), rec.id(), "FAILED", err.getMessage())
                                            .compose(v -> Future.failedFuture(new PostVerifyWebhookException(err))));
                        }))
                .onSuccess(ignored -> replyWechat(ctx, 200, "SUCCESS", "成功"))
                .onFailure(err -> {
                    Throwable cause = err instanceof PostVerifyWebhookException ? err.getCause() : err;
                    LOG.warn("WeChat Pay webhook processing failed: {}", cause.getMessage());
                    if (!(err instanceof PostVerifyWebhookException)) {
                        recordFailedWebhook(scope.tenantId(), WechatPayV3Gateway.CHANNEL_CODE, "PAY",
                                headers, rawBody, cause.getMessage());
                    }
                    replyWechat(ctx, 400, "FAIL", cause.getMessage());
                });
    }

    private void handleWechatRefundWebhook(RoutingContext ctx) {
        String rawBody = ctx.body() == null ? "" : ctx.body().asString();
        Map<String, String> headers = extractHeaders(ctx);
        MallScope scope = resolveWebhookScope(ctx);
        var gwOpt = gatewayRegistry.find(WechatPayV3Gateway.CHANNEL_CODE);
        if (gwOpt.isEmpty() || !gwOpt.get().isConfigured()) {
            replyWechat(ctx, 503, "FAIL", "WECHAT_PAY is not configured");
            return;
        }
        var gw = gwOpt.get();
        gw.verifyAndParseRefundCallback(scope, new RawPaymentCallback(rawBody, null, headers))
                .compose(verified -> channelOpsService.recordVerifiedCallbackAndCheckReplay(
                                scope.tenantId(), WechatPayV3Gateway.CHANNEL_CODE, "REFUND",
                                verified.eventId(),
                                verified.refundNo() != null ? verified.refundNo() : verified.afterSaleNo(),
                                verified.gatewayRefundNo(),
                                headers, rawBody, verified.rawPayload())
                        .compose(rec -> {
                            if (rec.duplicateIgnored()) {
                                return Future.succeededFuture();
                            }
                            return afterSaleService.handleRefundCallback(scope, WechatPayV3Gateway.CHANNEL_CODE, verified)
                                    .compose(ignored -> channelOpsService.markCallbackProcessed(
                                            scope.tenantId(), rec.id(), "PROCESSED", null))
                                    .recover(err -> channelOpsService.markCallbackProcessed(
                                                    scope.tenantId(), rec.id(), "FAILED", err.getMessage())
                                            .compose(v -> Future.failedFuture(new PostVerifyWebhookException(err))));
                        }))
                .onSuccess(ignored -> replyWechat(ctx, 200, "SUCCESS", "成功"))
                .onFailure(err -> {
                    Throwable cause = err instanceof PostVerifyWebhookException ? err.getCause() : err;
                    LOG.warn("WeChat Refund webhook processing failed: {}", cause.getMessage());
                    if (!(err instanceof PostVerifyWebhookException)) {
                        recordFailedWebhook(scope.tenantId(), WechatPayV3Gateway.CHANNEL_CODE, "REFUND",
                                headers, rawBody, cause.getMessage());
                    }
                    replyWechat(ctx, 400, "FAIL", cause.getMessage());
                });
    }

    private void handleAlipayWebhook(RoutingContext ctx) {
        String rawBody = ctx.body() == null ? "" : ctx.body().asString();
        Map<String, String> headers = extractHeaders(ctx);
        MallScope scope = resolveWebhookScope(ctx);
        var gwOpt = gatewayRegistry.find(AlipayRsa2Gateway.CHANNEL_CODE);
        if (gwOpt.isEmpty() || !gwOpt.get().isConfigured() || !alipayConfig.isConfigured()) {
            replyAlipay(ctx, 503, "failure");
            return;
        }
        var gw = gwOpt.get();
        Map<String, String> params = AlipayRsa2Crypto.parseFormUrlEncoded(rawBody);
        // CRITICAL: Strictly execute rsaCheckV1 BEFORE inspecting refund_fee or dispatching business logic!
        if (!AlipayRsa2Crypto.rsaCheckV1(params, alipayConfig.alipayPublicKey())) {
            LOG.warn("Alipay webhook rejected by rsaCheckV1");
            recordFailedWebhook(scope.tenantId(), AlipayRsa2Gateway.CHANNEL_CODE, "PAY",
                    headers, rawBody, "Alipay rsaCheckV1 failed");
            replyAlipay(ctx, 400, "failure");
            return;
        }

        boolean isRefundNotify = params.get("refund_fee") != null && !params.get("refund_fee").isBlank();
        if (isRefundNotify) {
            gw.verifyAndParseRefundCallback(scope, new RawPaymentCallback(rawBody, null, headers))
                    .compose(verified -> channelOpsService.recordVerifiedCallbackAndCheckReplay(
                                    scope.tenantId(), AlipayRsa2Gateway.CHANNEL_CODE, "REFUND",
                                    verified.eventId(),
                                    verified.afterSaleNo() != null ? verified.afterSaleNo() : verified.payOrderNo(),
                                    verified.gatewayRefundNo(),
                                    headers, rawBody, rawBody)
                            .compose(rec -> {
                                if (rec.duplicateIgnored()) {
                                    return Future.succeededFuture();
                                }
                                return afterSaleService.handleRefundCallback(
                                                scope, AlipayRsa2Gateway.CHANNEL_CODE, verified)
                                        .compose(ignored -> channelOpsService.markCallbackProcessed(
                                                scope.tenantId(), rec.id(), "PROCESSED", null))
                                        .recover(err -> channelOpsService.markCallbackProcessed(
                                                        scope.tenantId(), rec.id(), "FAILED", err.getMessage())
                                                .compose(v -> Future.failedFuture(err)));
                            }))
                    .onSuccess(ignored -> replyAlipay(ctx, 200, "success"))
                    .onFailure(err -> {
                        LOG.warn("Alipay refund webhook failed: {}", err.getMessage());
                        replyAlipay(ctx, 400, "failure");
                    });
        } else {
            gw.verifyAndParseCallback(scope, new RawPaymentCallback(rawBody, null, headers))
                    .compose(verified -> channelOpsService.recordVerifiedCallbackAndCheckReplay(
                                    scope.tenantId(), AlipayRsa2Gateway.CHANNEL_CODE, "PAY",
                                    verified.eventId(), verified.payOrderNo(), verified.gatewayTradeNo(),
                                    headers, rawBody, rawBody)
                            .compose(rec -> {
                                if (rec.duplicateIgnored()) {
                                    return Future.succeededFuture();
                                }
                                return orderService.captureVerifiedPayment(
                                                scope, AlipayRsa2Gateway.CHANNEL_CODE, verified)
                                        .compose(ignored -> channelOpsService.markCallbackProcessed(
                                                scope.tenantId(), rec.id(), "PROCESSED", null))
                                        .recover(err -> channelOpsService.markCallbackProcessed(
                                                        scope.tenantId(), rec.id(), "FAILED", err.getMessage())
                                                .compose(v -> Future.failedFuture(err)));
                            }))
                    .onSuccess(ignored -> replyAlipay(ctx, 200, "success"))
                    .onFailure(err -> {
                        LOG.warn("Alipay pay webhook failed: {}", err.getMessage());
                        replyAlipay(ctx, 400, "failure");
                    });
        }
    }

    private static Map<String, String> extractHeaders(RoutingContext ctx) {
        var headers = new LinkedHashMap<String, String>();
        ctx.request().headers().forEach(e -> headers.put(e.getKey(), e.getValue()));
        return headers;
    }

    private static void replyWechat(RoutingContext ctx, int status, String code, String message) {
        ctx.response()
                .setStatusCode(status)
                .putHeader("Content-Type", "application/json;charset=UTF-8")
                .end(new JsonObject().put("code", code).put("message", message).encode());
    }

    private static final int MAX_FAILED_BODY_CHARS = 8_192;

    private void recordFailedWebhook(String tenantId, String channelCode, String notifyType,
                                     Map<String, String> headers, String rawBody, String errorMessage) {
        String truncatedBody = rawBody != null && rawBody.length() > MAX_FAILED_BODY_CHARS
                ? rawBody.substring(0, MAX_FAILED_BODY_CHARS) + "...[truncated]"
                : rawBody;
        channelOpsService.recordFailedCallback(
                        tenantId, channelCode, notifyType,
                        "SIGNATURE_FAILED", headers, truncatedBody, errorMessage)
                .onFailure(logErr -> LOG.warn("Failed to persist rejected {} {} webhook log: {}",
                        channelCode, notifyType, logErr.getMessage()));
    }

    private static final class PostVerifyWebhookException extends RuntimeException {
        PostVerifyWebhookException(Throwable cause) {
            super(cause == null ? "webhook processing failed" : cause.getMessage(), cause);
        }
    }

    private static void replyAlipay(RoutingContext ctx, int status, String body) {
        ctx.response()
                .setStatusCode(status)
                .putHeader("Content-Type", "text/plain;charset=UTF-8")
                .end(body);
    }
}
