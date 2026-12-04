package io.ledgermall.core.command;

import io.ledgermall.core.model.CategoryStatus;

public record UpdateCategoryCommand(
        long categoryId,
        String name,
        int sortOrder,
        CategoryStatus status,
        long version) {}
