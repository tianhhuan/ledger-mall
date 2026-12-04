package io.ledgermall.extension;

import io.adminplatform.api.AuthPrincipal;
import io.adminplatform.api.TenantScope;
import java.util.Objects;

/**
 * Authenticated principal for C-end mall members (realm {@code mall-member}).
 */
public record MallPrincipal(
        long id,
        String subjectName,
        String mallTenantId,
        String sessionId,
        TenantScope tenantScope,
        long tokenVersion) implements AuthPrincipal {
    public static final String REALM = "mall-member";

    public MallPrincipal {
        if (id <= 0) throw new IllegalArgumentException("id must be positive");
        Objects.requireNonNull(subjectName, "subjectName");
        Objects.requireNonNull(mallTenantId, "mallTenantId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(tenantScope, "tenantScope");
        if (tokenVersion < 1) throw new IllegalArgumentException("tokenVersion must be >= 1");
    }

    @Override
    public String realm() {
        return REALM;
    }

    @Override
    public boolean permits(String permission) {
        return false;
    }
}
