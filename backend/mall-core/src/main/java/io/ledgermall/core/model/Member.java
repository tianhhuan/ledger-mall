package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Immutable mall member projection (never exposes password hash).
 */
public record Member(
        long id,
        String tenantId,
        String memberNo,
        String mobile,
        String nickname,
        String avatarUrl,
        MemberStatus status,
        MallChannel registerChannel,
        String ledgerAccountNo,
        long tokenVersion,
        Instant lastLoginAt,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public Member {
        if (id <= 0) throw new IllegalArgumentException("id must be positive");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(memberNo, "memberNo");
        Objects.requireNonNull(mobile, "mobile");
        Objects.requireNonNull(nickname, "nickname");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(registerChannel, "registerChannel");
        if (tokenVersion < 1) throw new IllegalArgumentException("tokenVersion must be >= 1");
        if (version < 1) throw new IllegalArgumentException("version must be >= 1");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
