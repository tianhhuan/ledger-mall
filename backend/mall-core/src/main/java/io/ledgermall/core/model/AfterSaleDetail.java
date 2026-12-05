package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

public record AfterSaleDetail(AfterSale afterSale, List<AfterSaleItem> items, List<AfterSaleLog> logs,
                              boolean idempotentReplay) {
    public AfterSaleDetail {
        Objects.requireNonNull(afterSale, "afterSale");
        items = items == null ? List.of() : List.copyOf(items);
        logs = logs == null ? List.of() : List.copyOf(logs);
    }

    public AfterSaleDetail(AfterSale afterSale, List<AfterSaleItem> items, List<AfterSaleLog> logs) {
        this(afterSale, items, logs, false);
    }
}
