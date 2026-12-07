package io.ledgermall.core.model;

import java.time.Instant;

/**
 * Member OAuth binding record linking a {@link Member} to an external WeChat OpenID/UnionID.
 */
public record MemberOAuthBinding(
        long id,
        String tenantId,
        long memberId,
        OAuthProvider provider,
        String appId,
        String openId,
        String unionId,
        String nickname,
        String avatarUrl,
        Instant createdAt,
        Instant updatedAt) {}
