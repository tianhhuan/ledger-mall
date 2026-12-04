package io.ledgermall.core.command;

public record CreateCategoryCommand(long parentId, String categoryCode, String name, int sortOrder) {}
