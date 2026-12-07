package io.ledgermall.core.internal;

import io.ledgermall.core.spi.ElectronicInvoiceGateway;
import io.vertx.core.Future;

/**
 * Built-in mock {@link ElectronicInvoiceGateway} for automated e-invoice issuance and red-flush flows.
 */
public final class MockElectronicInvoiceGateway implements ElectronicInvoiceGateway {

    @Override
    public String gatewayCode() {
        return GATEWAY_MOCK;
    }

    @Override
    public Future<IssuedInvoiceResult> issueInvoice(IssueInvoiceCommand command) {
        String code = isBlank(command.invoiceCode()) ? "031002600111" : command.invoiceCode().strip();
        String number = isBlank(command.invoiceNumber())
                ? "MOCK" + command.invoiceNo().replaceAll("[^A-Za-z0-9]", "")
                : command.invoiceNumber().strip();
        String pdfUrl = isBlank(command.pdfUrl())
                ? "/api/v1/mall/media/objects/mock-invoices/" + command.invoiceNo() + ".pdf"
                : command.pdfUrl().strip();
        String pdfObjectKey = isBlank(command.pdfObjectKey())
                ? "mock-invoices/" + command.invoiceNo() + ".pdf"
                : command.pdfObjectKey().strip();
        return Future.succeededFuture(new IssuedInvoiceResult(
                GATEWAY_MOCK,
                "MOCK-SERIAL-" + command.invoiceNo(),
                code,
                number,
                pdfObjectKey,
                pdfUrl));
    }

    @Override
    public Future<RedFlushInvoiceResult> redFlushInvoice(RedFlushInvoiceCommand command) {
        String redCode = isBlank(command.redInvoiceCode())
                ? (isBlank(command.originalInvoiceCode()) ? "031002600111" : command.originalInvoiceCode())
                : command.redInvoiceCode().strip();
        String redNumber = isBlank(command.redInvoiceNumber())
                ? "RED-" + command.invoiceNo()
                : command.redInvoiceNumber().strip();
        String redPdfUrl = isBlank(command.redPdfUrl())
                ? "/api/v1/mall/media/objects/mock-invoices/" + command.invoiceNo() + "-red.pdf"
                : command.redPdfUrl().strip();
        String redPdfObjectKey = isBlank(command.redPdfObjectKey())
                ? "mock-invoices/" + command.invoiceNo() + "-red.pdf"
                : command.redPdfObjectKey().strip();
        return Future.succeededFuture(new RedFlushInvoiceResult(
                GATEWAY_MOCK,
                "MOCK-RED-SERIAL-" + command.invoiceNo(),
                redCode,
                redNumber,
                redPdfObjectKey,
                redPdfUrl));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
