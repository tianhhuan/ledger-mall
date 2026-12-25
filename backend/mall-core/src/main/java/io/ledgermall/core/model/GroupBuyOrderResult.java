package io.ledgermall.core.model;

import java.util.Objects;

public record GroupBuyOrderResult(GroupBuyGroup group, GroupBuyParticipant participant,
                                  PlaceOrderResult order) {
    public GroupBuyOrderResult {
        Objects.requireNonNull(group, "group");
        Objects.requireNonNull(participant, "participant");
        Objects.requireNonNull(order, "order");
    }
}
