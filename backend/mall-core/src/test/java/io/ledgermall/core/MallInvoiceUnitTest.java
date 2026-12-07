package io.ledgermall.core;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.internal.ManualUploadElectronicInvoiceGateway;
import io.ledgermall.core.internal.MockElectronicInvoiceGateway;
import io.ledgermall.core.model.InvoiceTitleType;
import io.ledgermall.core.service.MediaMagicValidator;
import io.ledgermall.core.spi.ElectronicInvoiceGateway.IssueInvoiceCommand;
import io.ledgermall.core.spi.ElectronicInvoiceGateway.RedFlushInvoiceCommand;
import io.vertx.core.buffer.Buffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class MallInvoiceUnitTest {

    @Test
    void mediaMagicValidatorAcceptsPdfAndRejectsSpoofedPdf() {
        byte[] pdfBytes = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n".getBytes();
        var detected = MediaMagicValidator.validateBytes(Buffer.buffer(pdfBytes), "application/pdf", 1024);
        assertEquals("application/pdf", detected.contentType());
        assertEquals("pdf", detected.extension());

        byte[] spoofed = "<html>not a pdf</html>".getBytes();
        MallException ex = assertThrows(MallException.class, () ->
                MediaMagicValidator.validateBytes(Buffer.buffer(spoofed), "application/pdf", 1024));
        assertEquals(MallErrorCode.MEDIA_TYPE_UNSUPPORTED, ex.code());
    }

    @Test
    void manualAndMockInvoiceGatewaysWorkAsExpected() {
        var manual = new ManualUploadElectronicInvoiceGateway();
        assertEquals("MANUAL_UPLOAD", manual.gatewayCode());

        var missingPdf = manual.issueInvoice(new IssueInvoiceCommand(
                "default", "INV1", "ORD1", 2L, InvoiceTitleType.ENTERPRISE,
                "Acme Corp", "91310000123456789X", 10000L, null, null, null, "123456"));
        assertTrue(missingPdf.failed());

        var manualIssued = manual.issueInvoice(new IssueInvoiceCommand(
                "default", "INV1", "ORD1", 2L, InvoiceTitleType.ENTERPRISE,
                "Acme Corp", "91310000123456789X", 10000L,
                "invoices/inv1.pdf", "/api/v1/mall/media/objects/invoices/inv1.pdf", "03100", "88990011"));
        assertTrue(manualIssued.succeeded());
        assertEquals("88990011", manualIssued.result().invoiceNumber());

        var mock = new MockElectronicInvoiceGateway();
        assertEquals("MOCK_E_INVOICE", mock.gatewayCode());
        var mockIssued = mock.issueInvoice(new IssueInvoiceCommand(
                "default", "INV2", "ORD2", 1L, InvoiceTitleType.PERSONAL,
                "Alice", null, 5000L, null, null, null, null));
        assertTrue(mockIssued.succeeded());
        assertNotNull(mockIssued.result().invoiceNumber());
        assertTrue(mockIssued.result().pdfUrl().contains("INV2.pdf"));

        var mockRed = mock.redFlushInvoice(new RedFlushInvoiceCommand(
                "default", "INV2", "ORD2", 1L, 5000L,
                mockIssued.result().invoiceCode(), mockIssued.result().invoiceNumber(),
                null, null, null, null));
        assertTrue(mockRed.succeeded());
        assertEquals("RED-INV2", mockRed.result().redInvoiceNumber());
    }
}
