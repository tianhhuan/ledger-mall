package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

public record SeckillActivityDetail(SeckillActivity activity, List<SeckillItem> items) {
    public SeckillActivityDetail {
        Objects.requireNonNull(activity, "activity");
        items = items == null ? List.of() : List.copyOf(items);
    }
}
