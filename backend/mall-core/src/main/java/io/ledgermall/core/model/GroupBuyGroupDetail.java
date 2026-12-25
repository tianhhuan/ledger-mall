package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

public record GroupBuyGroupDetail(GroupBuyGroup group, List<GroupBuyParticipant> participants) {
    public GroupBuyGroupDetail {
        Objects.requireNonNull(group, "group");
        participants = participants == null ? List.of() : List.copyOf(participants);
    }
}
