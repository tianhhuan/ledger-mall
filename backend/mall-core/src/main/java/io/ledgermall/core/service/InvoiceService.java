package io.ledgermall.core.service;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.internal.DefaultInvoiceService;
import io.ledgermall.core.model.InvoiceRequest;
import io.ledgermall.core.model.InvoiceStatus;
import io.ledgermall.core.model.InvoiceTitleType;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MemberInvoiceTitle;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.spi.ElectronicInvoiceGateway;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;

/**
 * Electronic invoice management service covering buyer title book, invoice application,
 * merchant/platform issuance, full-refund red-flush marking, and rejection.
 */
public interface InvoiceService {

    String TOPIC_INVOICE_RED_FLUSH_REQUIRED = "mall.invoice.red_flush_required";

    static InvoiceService create(
            Pool pool,
            MerchantScopePolicy scopePolicy,
            MallOutboxPort outboxPort,
            BizIdGenerator idGenerator,
            List<ElectronicInvoiceGateway> gateways) {
        return new DefaultInvoiceService(pool, scopePolicy, outboxPort, idGenerator, gateways);
    }

    Future<List<MemberInvoiceTitle>> listMemberTitles(MallScope scope);

    Future<MemberInvoiceTitle> createMemberTitle(MallScope scope, SaveInvoiceTitleCommand command);

    Future<MemberInvoiceTitle> updateMemberTitle(MallScope scope, long titleId, SaveInvoiceTitleCommand command, long version);

    Future<Void> deleteMemberTitle(MallScope scope, long titleId);

    Future<MemberInvoiceTitle> setDefaultMemberTitle(MallScope scope, long titleId);

    Future<PageResult<InvoiceRequest>> listMemberInvoices(
            MallScope scope, InvoiceStatus status, String orderNo, int page, int pageSize);

    Future<InvoiceRequest> applyInvoice(MallScope scope, ApplyInvoiceCommand command);

    Future<InvoiceRequest> getMemberOrderInvoice(MallScope scope, String orderNo);

    Future<PageResult<InvoiceRequest>> listScopedInvoices(
            MallScope scope, InvoiceStatus status, Long merchantIdFilter, String orderNo, String invoiceNo,
            int page, int pageSize);

    Future<InvoiceRequest> getScopedInvoice(MallScope scope, String invoiceNo);

    Future<InvoiceRequest> issueInvoice(MallScope scope, String invoiceNo, IssueInvoiceRequestCommand command);

    Future<InvoiceRequest> redFlushInvoice(MallScope scope, String invoiceNo, RedFlushInvoiceRequestCommand command);

    Future<InvoiceRequest> rejectInvoice(MallScope scope, String invoiceNo, String reason, Long expectedVersion);

    record SaveInvoiceTitleCommand(
            InvoiceTitleType titleType,
            String titleName,
            String taxNo,
            String registerAddress,
            String registerPhone,
            String bankName,
            String bankAccount,
            boolean isDefault) {
    }

    record ApplyInvoiceCommand(
            String orderNo,
            Long titleId,
            InvoiceTitleType titleType,
            String titleName,
            String taxNo,
            String registerAddress,
            String registerPhone,
            String bankName,
            String bankAccount,
            String buyerEmail,
            Long amountCents) {
    }

    record IssueInvoiceRequestCommand(
            String gatewayCode,
            String invoiceCode,
            String invoiceNumber,
            String pdfObjectKey,
            String pdfUrl,
            Long expectedVersion) {
    }

    record RedFlushInvoiceRequestCommand(
            String redInvoiceCode,
            String redInvoiceNumber,
            String redPdfObjectKey,
            String redPdfUrl,
            Long expectedVersion) {
    }
}
