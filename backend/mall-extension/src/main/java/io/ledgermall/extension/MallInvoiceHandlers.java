package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.core.model.InvoiceStatus;
import io.ledgermall.core.model.InvoiceTitleType;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.service.InvoiceService;
import io.ledgermall.core.service.InvoiceService.ApplyInvoiceCommand;
import io.ledgermall.core.service.InvoiceService.IssueInvoiceRequestCommand;
import io.ledgermall.core.service.InvoiceService.RedFlushInvoiceRequestCommand;
import io.ledgermall.core.service.InvoiceService.SaveInvoiceTitleCommand;
import io.ledgermall.core.service.MallCoreJson;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class MallInvoiceHandlers {

    private final InvoiceService invoiceService;

    MallInvoiceHandlers(InvoiceService invoiceService) {
        this.invoiceService = Objects.requireNonNull(invoiceService, "invoiceService");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallListInvoiceTitles", this::listTitles),
                Map.entry("mallCreateInvoiceTitle", this::createTitle),
                Map.entry("mallUpdateInvoiceTitle", this::updateTitle),
                Map.entry("mallDeleteInvoiceTitle", this::deleteTitle),
                Map.entry("mallSetDefaultInvoiceTitle", this::setDefaultTitle),
                Map.entry("mallListMyInvoices", this::listMyInvoices),
                Map.entry("mallApplyInvoice", this::applyInvoice),
                Map.entry("mallGetOrderInvoice", this::getOrderInvoice),
                Map.entry("mallAdminListInvoices", this::adminListInvoices),
                Map.entry("mallAdminGetInvoice", this::adminGetInvoice),
                Map.entry("mallAdminIssueInvoice", this::adminIssueInvoice),
                Map.entry("mallAdminRedFlushInvoice", this::adminRedFlushInvoice),
                Map.entry("mallAdminRejectInvoice", this::adminRejectInvoice)
        );
    }

    private Future<JsonObject> listTitles(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        return invoiceService.listMemberTitles(MallHttpSupport.memberScope(principal))
                .map(MallCoreJson::invoiceTitleList)
                .recover(MallHttpSupport::mapFailure);
    }

    private Future<JsonObject> createTitle(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        return invoiceService.createMemberTitle(
                        MallHttpSupport.memberScope(principal), parseTitleCommand(body))
                .map(MallCoreJson::invoiceTitle)
                .recover(MallHttpSupport::mapFailure);
    }

    private Future<JsonObject> updateTitle(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        long id = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        long version = body == null || body.getLong("version") == null ? 0L : body.getLong("version");
        return invoiceService.updateMemberTitle(
                        MallHttpSupport.memberScope(principal), id, parseTitleCommand(body), version)
                .map(MallCoreJson::invoiceTitle)
                .recover(MallHttpSupport::mapFailure);
    }

    private Future<Void> deleteTitle(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        long id = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return invoiceService.deleteMemberTitle(MallHttpSupport.memberScope(principal), id)
                .recover(MallHttpSupport::mapFailure);
    }

    private Future<JsonObject> setDefaultTitle(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        long id = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return invoiceService.setDefaultMemberTitle(MallHttpSupport.memberScope(principal), id)
                .map(MallCoreJson::invoiceTitle)
                .recover(MallHttpSupport::mapFailure);
    }

    private Future<JsonObject> listMyInvoices(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        InvoiceStatus status = parseOptionalStatus(params.get("status"));
        String orderNo = stringParam(params.get("orderNo"));
        int page = intParam(params.get("page"), 1);
        int pageSize = intParam(params.get("pageSize"), 20);
        return invoiceService.listMemberInvoices(
                        MallHttpSupport.memberScope(principal), status, orderNo, page, pageSize)
                .map(MallCoreJson::invoiceRequestPage)
                .recover(MallHttpSupport::mapFailure);
    }

    private Future<JsonObject> applyInvoice(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        if (body == null) {
            return Future.failedFuture(ApiException.invalid("body", "Request body is required"));
        }
        Long titleId = parseOptionalId(body.getValue("titleId"), "titleId");
        InvoiceTitleType titleType = parseOptionalTitleType(body.getString("titleType"));
        ApplyInvoiceCommand cmd = new ApplyInvoiceCommand(
                body.getString("orderNo"),
                titleId,
                titleType,
                body.getString("titleName"),
                body.getString("taxNo"),
                body.getString("registerAddress"),
                body.getString("registerPhone"),
                body.getString("bankName"),
                body.getString("bankAccount"),
                body.getString("buyerEmail"),
                body.getLong("amountCents"));
        return invoiceService.applyInvoice(MallHttpSupport.memberScope(principal), cmd)
                .map(MallCoreJson::invoiceRequest)
                .recover(MallHttpSupport::mapFailure);
    }

    private Future<JsonObject> getOrderInvoice(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return invoiceService.getMemberOrderInvoice(MallHttpSupport.memberScope(principal), orderNo)
                .map(MallCoreJson::invoiceRequest)
                .recover(MallHttpSupport::mapFailure);
    }

    private Future<JsonObject> adminListInvoices(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        MallScope scope = MallHttpSupport.adminScope(ctx, principal);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        InvoiceStatus status = parseOptionalStatus(params.get("status"));
        Long merchantId = parseOptionalId(params.get("merchantId"), "merchantId");
        String orderNo = stringParam(params.get("orderNo"));
        String invoiceNo = stringParam(params.get("invoiceNo"));
        int page = intParam(params.get("page"), 1);
        int pageSize = intParam(params.get("pageSize"), 20);
        return invoiceService.listScopedInvoices(scope, status, merchantId, orderNo, invoiceNo, page, pageSize)
                .map(MallCoreJson::invoiceRequestPage)
                .recover(MallHttpSupport::mapFailure);
    }

    private Future<JsonObject> adminGetInvoice(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        MallScope scope = MallHttpSupport.adminScope(ctx, principal);
        return invoiceService.getScopedInvoice(scope, ctx.pathParam("invoiceNo"))
                .map(MallCoreJson::invoiceRequest)
                .recover(MallHttpSupport::mapFailure);
    }

    private Future<JsonObject> adminIssueInvoice(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        MallScope scope = MallHttpSupport.adminScope(ctx, principal);
        JsonObject body = MallHttpSupport.body(ctx);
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
                .recover(MallHttpSupport::mapFailure);
    }

    private Future<JsonObject> adminRedFlushInvoice(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        MallScope scope = MallHttpSupport.adminScope(ctx, principal);
        JsonObject body = MallHttpSupport.body(ctx);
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
                .recover(MallHttpSupport::mapFailure);
    }

    private Future<JsonObject> adminRejectInvoice(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        MallScope scope = MallHttpSupport.adminScope(ctx, principal);
        JsonObject body = MallHttpSupport.body(ctx);
        if (body == null) {
            return Future.failedFuture(ApiException.invalid("body", "Request body is required"));
        }
        return invoiceService.rejectInvoice(
                        scope, ctx.pathParam("invoiceNo"), body.getString("reason"), body.getLong("version"))
                .map(MallCoreJson::invoiceRequest)
                .recover(MallHttpSupport::mapFailure);
    }

    private static SaveInvoiceTitleCommand parseTitleCommand(JsonObject body) {
        if (body == null) {
            throw ApiException.invalid("body", "Request body is required");
        }
        InvoiceTitleType titleType = parseOptionalTitleType(body.getString("titleType"));
        boolean isDefault = Boolean.TRUE.equals(body.getBoolean("isDefault"));
        return new SaveInvoiceTitleCommand(
                titleType,
                body.getString("titleName"),
                body.getString("taxNo"),
                body.getString("registerAddress"),
                body.getString("registerPhone"),
                body.getString("bankName"),
                body.getString("bankAccount"),
                isDefault);
    }

    private static InvoiceTitleType parseOptionalTitleType(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return InvoiceTitleType.valueOf(raw.strip().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw ApiException.invalid("titleType", "Invalid titleType: " + raw);
        }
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

    private static Long parseOptionalId(Object raw, String field) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number n) {
            long val = n.longValue();
            if (val <= 0L) {
                throw ApiException.invalid(field, field + " must be positive");
            }
            return val;
        }
        String s = raw.toString().strip();
        if (s.isEmpty()) {
            return null;
        }
        try {
            long val = Long.parseUnsignedLong(s);
            if (val <= 0L) {
                throw ApiException.invalid(field, field + " must be positive");
            }
            return val;
        } catch (NumberFormatException ex) {
            throw ApiException.invalid(field, "Invalid " + field + ": " + s);
        }
    }

    private static String stringParam(Object raw) {
        return raw == null ? null : raw.toString();
    }

    private static int intParam(Object raw, int fallback) {
        if (raw instanceof Number n) {
            return n.intValue();
        }
        if (raw == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.toString().strip());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
