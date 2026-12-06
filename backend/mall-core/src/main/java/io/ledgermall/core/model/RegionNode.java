package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

public record RegionNode(
        long id,
        long parentId,
        int level,
        String areaCode,
        String name,
        List<RegionNode> children) {
    public RegionNode {
        Objects.requireNonNull(areaCode, "areaCode");
        Objects.requireNonNull(name, "name");
        children = children == null ? List.of() : List.copyOf(children);
    }
}
