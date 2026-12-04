package io.ledgermall.core.command;

/**
 * Command to insert or update a shopping cart SKU entry.
 */
public record UpsertCartItemCommand(long skuId, int quantity, boolean selected) {}
