package io.ledgermall.core.command;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

public record ReserveInventoryCommand(
        String reservationNo,
        String bizType,
        String bizNo,
        Instant expiresAt,
        List<ReserveInventoryLine> lines) {
    public ReserveInventoryCommand {
        if (reservationNo == null || reservationNo.isBlank()) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "reservationNo", "reservationNo is required");
        }
        if (bizType == null || bizType.isBlank()) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "bizType", "bizType is required");
        }
        if (bizNo == null || bizNo.isBlank()) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "bizNo", "bizNo is required");
        }
        if (lines == null || lines.isEmpty()) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "lines", "lines must not be empty");
        }
        var seen = new HashSet<Long>(lines.size());
        for (ReserveInventoryLine line : lines) {
            if (line == null) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "lines", "line must not be null");
            }
            if (!seen.add(line.skuId())) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "lines",
                        "Duplicate skuId in reservation request: " + line.skuId());
            }
        }
        lines = List.copyOf(lines);
    }

    /**
     * Returns reservation lines deterministically ordered by {@code skuId ASC} for deadlock-free locking.
     */
    public List<ReserveInventoryLine> sortedLines() {
        return lines.stream().sorted(Comparator.comparingLong(ReserveInventoryLine::skuId)).toList();
    }
}
