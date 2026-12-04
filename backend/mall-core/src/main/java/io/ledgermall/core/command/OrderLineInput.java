package io.ledgermall.core.command;

/**
 * SKU quantity line input for checkout preview or order placement.
 */
public record OrderLineInput(long skuId, int quantity) {}
