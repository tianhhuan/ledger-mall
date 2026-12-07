package io.ledgermall.b2b2c;

import io.adminplatform.api.ApiException;
import io.ledgermall.core.model.InvoiceStatus;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.service.InvoiceService;
import io.ledgermall.core.service.InvoiceService.IssueInvoiceRequestCommand;
import io.ledgermall.core.service.InvoiceService.RedFlushInvoiceRequestCommand;
import io.ledgermall.core.service.MallCoreJson;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class B2b2cInvoiceHandlers {

    private final InvoiceService invoiceService;

    B2b2cInvoiceHandlers(InvoiceService invoiceService) {
        this.invoiceService = Objects.requireNonNull(invoiceService, "invoiceService");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallMerchantListInvoices", this::listInvoices),
                Map.entry("mallMerchantGetInvoice", this::getInvoice),
                Map.entry("mallMerchantIssueInvoice", this::issueInvoice),
                Map.entry("mallMerchantRedFlushInvoice", this::redFlushInvoice),
                Map.entry("mallMerchantRejectInvoice", this::rejectInvoice)
        );
    }

    private Future<JsonObject> listInvoices(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        InvoiceStatus status = parseOptionalStatus(params.get("status"));
        String orderNo = params.get("orderNo") == null ? null : params.get("orderNo").toString();
        String invoiceNo = params.get("invoiceNo") == null ? null : params.get("invoiceNo").toString();
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return invoiceService.listScopedInvoices(scope, status, null, orderNo, invoiceNo, page, pageSize)
                .map(MallCoreJson::invoiceRequestPage)
                .recover(B2b2cHttpSupport::mapFailure);
    }

    private Future<JsonObject> getInvoice(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        return invoiceService.getScopedInvoice(scope, ctx.pathParam("invoiceNo"))
                .map(MallCoreJson::invoiceRequest)
                .recover(B2b2cHttpSupport::mapFailure);
    }

    private Future<JsonObject> issueInvoice(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(
                ctx, B2b2cHttpSupport.OPS_ROLES);
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        if (body == null) {
            return Future.failedFuture(ApiException.invalid("body", "Request body is required"));
        }
        IssueInvoiceRequestCommand cmd = new IssueInvoiceRequestCommand(
                body.getString("gatewayCode"),
                body.getString("invoiceCode"),
                body.getString("invoiceNumber"),
                body.getString("pdfObjectKey"),
                body.getString("pdfUrl"),
                body.getLong("version"));
        return invoiceService.issueInvoice(scope, ctx.pathParam("invoiceNo"), cmd)
                .map(MallCoreJson::invoiceRequest)
                .recover(B2b2cHttpSupport::mapFailure);
    }

    private Future<JsonObject> redFlushInvoice(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(
                ctx, B2b2cHttpSupport.OPS_ROLES);
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        RedFlushInvoiceRequestCommand cmd = body == null
                ? new RedFlushInvoiceRequestCommand(null, null, null, null, null)
                : new RedFlushInvoiceRequestCommand(
                        body.getString("redInvoiceCode"),
                        body.getString("redInvoiceNumber"),
                        body.getString("redPdfObjectKey"),
                        body.getString("redPdfUrl"),
                        body.getLong("version"));
        return invoiceService.redFlushInvoice(scope, ctx.pathParam("invoiceNo"), cmd)
                .map(MallCoreJson::invoiceRequest)
                .recover(B2b2cHttpSupport::mapFailure);
    }

    private Future<JsonObject> rejectInvoice(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(
                ctx, B2b2cHttpSupport.OPS_ROLES);
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        if (body == null) {
            return Future.failedFuture(ApiException.invalid("body", "Request body is required"));
        }
        return invoiceService.rejectInvoice(
                        scope, ctx.pathParam("invoiceNo"), body.getString("reason"), body.getLong("version"))
                .map(MallCoreJson::invoiceRequest)
                .recover(B2b2cHttpSupport::mapFailure);
    }

    private static InvoiceStatus parseOptionalStatus(Object raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.toString().strip();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return InvoiceStatus.valueOf(s.toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw ApiException.invalid("status", "Invalid invoice status: " + s);
        }
    }
}
