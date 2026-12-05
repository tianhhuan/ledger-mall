package io.ledgermall.core.command;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;

public record RestockInventoryCommand(String afterSaleNo, String bizNo,
                                      List<RestockInventoryLine> lines, String remark) {
    public RestockInventoryCommand {
        if (afterSaleNo == null || afterSaleNo.isBlank()) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "afterSaleNo", "afterSaleNo is required");
        }
        if (lines == null || lines.isEmpty()) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "lines", "At least one SKU line is required");
        }
        lines = List.copyOf(lines);
    }

    public List<RestockInventoryLine> sortedMergedLines() {
        var merged = new LinkedHashMap<Long, Long>();
        for (RestockInventoryLine line : lines) {
            if (line == null) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "lines", "line must not be null");
            }
            merged.merge(line.skuId(), line.qty(), Math::addExact);
        }
        return merged.entrySet().stream()
                .sorted(Comparator.comparingLong(java.util.Map.Entry::getKey))
                .map(e -> new RestockInventoryLine(e.getKey(), e.getValue()))
                .toList();
    }
}
