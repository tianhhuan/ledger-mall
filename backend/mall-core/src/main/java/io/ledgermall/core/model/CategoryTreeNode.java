package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

/**
 * Immutable nested category tree node.
 */
public record CategoryTreeNode(Category category, List<CategoryTreeNode> children) {
    public CategoryTreeNode {
        Objects.requireNonNull(category, "category");
        children = List.copyOf(Objects.requireNonNull(children, "children"));
    }
}
