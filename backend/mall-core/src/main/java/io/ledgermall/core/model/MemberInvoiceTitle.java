package io.ledgermall.core.model;

import java.time.Instant;

public record MemberInvoiceTitle(
        long id,
        String tenantId,
        long memberId,
        InvoiceTitleType titleType,
        String titleName,
        String taxNo,
        String registerAddress,
        String registerPhone,
        String bankName,
        String bankAccount,
        boolean isDefault,
        long version,
        Instant createdAt,
        Instant updatedAt) {
}
