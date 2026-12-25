package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

public record GroupBuyActivityDetail(GroupBuyActivity activity, List<GroupBuyItem> items) {
    public GroupBuyActivityDetail {
        Objects.requireNonNull(activity, "activity");
        items = items == null ? List.of() : List.copyOf(items);
    }
}
