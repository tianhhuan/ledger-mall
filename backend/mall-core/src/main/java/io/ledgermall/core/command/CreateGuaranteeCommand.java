package io.ledgermall.core.command;

public record CreateGuaranteeCommand(
        String serviceCode,
        String name,
        String description,
        String icon,
        int sortOrder) {
}
