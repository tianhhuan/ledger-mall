package io.ledgermall.core.command;

public record AddSkuCommand(long spuId, CreateSkuSpec sku) {}
