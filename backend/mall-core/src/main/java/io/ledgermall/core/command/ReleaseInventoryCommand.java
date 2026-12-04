package io.ledgermall.core.command;

public record ReleaseInventoryCommand(String reservationNo, String bizNo, String releaseReason) {}
