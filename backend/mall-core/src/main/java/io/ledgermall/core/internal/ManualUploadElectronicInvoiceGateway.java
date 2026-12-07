package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.spi.ElectronicInvoiceGateway;
import io.vertx.core.Future;

/**
 * Built-in {@link ElectronicInvoiceGateway} for manual PDF upload issuance and red-flush registration.
 */
public final class ManualUploadElectronicInvoiceGateway implements ElectronicInvoiceGateway {

    @Override
    public String gatewayCode() {
        return GATEWAY_MANUAL_UPLOAD;
    }

    @Override
    public Future<IssuedInvoiceResult> issueInvoice(IssueInvoiceCommand command) {
        if (command.pdfUrl() == null || command.pdfUrl().isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "pdfUrl", "Electronic invoice PDF URL is required"));
        }
        if (command.invoiceNumber() == null || command.invoiceNumber().isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "invoiceNumber", "Invoice number is required"));
        }
        return Future.succeededFuture(new IssuedInvoiceResult(
                GATEWAY_MANUAL_UPLOAD,
                "MANUAL-" + command.invoiceNo(),
                blankToNull(command.invoiceCode()),
                command.invoiceNumber().strip(),
                blankToNull(command.pdfObjectKey()),
                command.pdfUrl().strip()));
    }

    @Override
    public Future<RedFlushInvoiceResult> redFlushInvoice(RedFlushInvoiceCommand command) {
        return Future.succeededFuture(new RedFlushInvoiceResult(
                GATEWAY_MANUAL_UPLOAD,
                "MANUAL-RED-" + command.invoiceNo(),
                blankToNull(command.redInvoiceCode()),
                blankToNull(command.redInvoiceNumber()),
                blankToNull(command.redPdfObjectKey()),
                blankToNull(command.redPdfUrl())));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
