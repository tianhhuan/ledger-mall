package io.ledgermall.core.command;

import io.ledgermall.core.model.MemberStatus;

/**
 * Paged filter query for listing mall members.
 */
public record ListMembersQuery(MemberStatus status, String mobile, int page, int pageSize) {
    public ListMembersQuery {
        if (page < 1) throw new IllegalArgumentException("page must be >= 1");
        if (pageSize < 1 || pageSize > 100) throw new IllegalArgumentException("pageSize must be between 1 and 100");
    }
}
