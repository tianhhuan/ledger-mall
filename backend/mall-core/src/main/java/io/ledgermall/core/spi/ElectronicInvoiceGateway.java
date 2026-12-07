package io.ledgermall.core.spi;

import io.ledgermall.core.model.InvoiceTitleType;
import io.vertx.core.Future;

/**
 * SPI for electronic invoice issuance and red-flush (credit note) channels.
 * Built-in implementations include manual PDF upload ({@code MANUAL_UPLOAD}) and mock auto-issuance
 * ({@code MOCK_E_INVOICE}); third-party digital tax-control providers can be plugged in via this SPI.
 */
public interface ElectronicInvoiceGateway {

    String GATEWAY_MANUAL_UPLOAD = "MANUAL_UPLOAD";
    String GATEWAY_MOCK = "MOCK_E_INVOICE";

    String gatewayCode();

    Future<IssuedInvoiceResult> issueInvoice(IssueInvoiceCommand command);

    Future<RedFlushInvoiceResult> redFlushInvoice(RedFlushInvoiceCommand command);

    record IssueInvoiceCommand(
            String tenantId,
            String invoiceNo,
            String orderNo,
            long merchantId,
            InvoiceTitleType titleType,
            String titleName,
            String taxNo,
            long amountCents,
            String pdfObjectKey,
            String pdfUrl,
            String invoiceCode,
            String invoiceNumber) {
    }

    record IssuedInvoiceResult(
            String gatewayCode,
            String gatewaySerialNo,
            String invoiceCode,
            String invoiceNumber,
            String pdfObjectKey,
            String pdfUrl) {
    }

    record RedFlushInvoiceCommand(
            String tenantId,
            String invoiceNo,
            String orderNo,
            long merchantId,
            long amountCents,
            String originalInvoiceCode,
            String originalInvoiceNumber,
            String redInvoiceCode,
            String redInvoiceNumber,
            String redPdfObjectKey,
            String redPdfUrl) {
    }

    record RedFlushInvoiceResult(
            String gatewayCode,
            String gatewaySerialNo,
            String redInvoiceCode,
            String redInvoiceNumber,
            String redPdfObjectKey,
            String redPdfUrl) {
    }
}
