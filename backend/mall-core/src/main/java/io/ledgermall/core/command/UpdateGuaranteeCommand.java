package io.ledgermall.core.command;

import io.ledgermall.core.model.GuaranteeServiceStatus;

public record UpdateGuaranteeCommand(
        long id,
        String name,
        String description,
        String icon,
        int sortOrder,
        GuaranteeServiceStatus status,
        long version) {
}
