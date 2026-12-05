package io.ledgermall.core.command;

public record ConfirmReturnReceiptCommand(Boolean restockOnRefund, String remark) {}
