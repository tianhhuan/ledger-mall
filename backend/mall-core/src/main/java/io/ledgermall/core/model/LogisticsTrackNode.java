package io.ledgermall.core.model;

import java.util.Objects;

public record LogisticsTrackNode(
        String occurredAt,
        String context,
        String location,
        String statusCode) {
    public LogisticsTrackNode {
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(statusCode, "statusCode");
    }
}
