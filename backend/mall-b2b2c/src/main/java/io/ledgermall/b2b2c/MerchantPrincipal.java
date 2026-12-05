package io.ledgermall.b2b2c;

import io.adminplatform.api.AuthPrincipal;
import io.adminplatform.api.TenantScope;
import java.util.Objects;

/**
 * Authenticated principal for B2B2C merchant portal operators (realm {@code mall-merchant}).
 */
public record MerchantPrincipal(
        long operatorId,
        String operatorNo,
        long merchantId,
        String tenantId,
        MerchantRole roleCode,
        String sessionId,
        TenantScope tenantScope,
        long tokenVersion) implements AuthPrincipal {
    public static final String REALM = "mall-merchant";

    public MerchantPrincipal {
        if (operatorId <= 0) {
            throw new IllegalArgumentException("operatorId must be positive");
        }
        if (merchantId <= 0) {
            throw new IllegalArgumentException("merchantId must be positive");
        }
        Objects.requireNonNull(operatorNo, "operatorNo");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(roleCode, "roleCode");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(tenantScope, "tenantScope");
        if (tokenVersion < 1) {
            throw new IllegalArgumentException("tokenVersion must be >= 1");
        }
    }

    @Override
    public long id() {
        return operatorId;
    }

    @Override
    public String realm() {
        return REALM;
    }

    @Override
    public String subjectName() {
        return operatorNo;
    }

    @Override
    public boolean permits(String permission) {
        return false;
    }
}
