package io.ledgermall.core.model;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import java.util.Objects;

/**
 * Explicit immutable request scope propagated across reactive Vert.x stages without ThreadLocal.
 */
public record MallScope(String tenantId, Long merchantId, MallChannel channel, Long operatorId) {
    public static final String DEFAULT_TENANT = "default";

    public MallScope {
        if (tenantId == null || tenantId.isBlank() || tenantId.length() > 64) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "tenantId", "tenantId must contain 1 to 64 characters");
        }
        if (channel == null) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "channel", "channel is required");
        }
        if (merchantId != null && merchantId <= 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "merchantId", "merchantId must be positive");
        }
        if (operatorId != null && operatorId <= 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "operatorId", "operatorId must be positive");
        }
    }

    public static MallScope customer(String tenantId, MallChannel channel) {
        return new MallScope(tenantId, null, channel, null);
    }

    public static MallScope customer(String tenantId, MallChannel channel, long memberId) {
        return new MallScope(tenantId, null, channel, memberId);
    }

    public static MallScope merchant(String tenantId, long merchantId, MallChannel channel, Long operatorId) {
        return new MallScope(tenantId, merchantId, channel, operatorId);
    }

    public static MallScope adminPlatform(String tenantId, long operatorId) {
        return new MallScope(tenantId, null, MallChannel.ADMIN_PLATFORM, operatorId);
    }

    public static MallScope defaultCustomer() {
        return new MallScope(DEFAULT_TENANT, null, MallChannel.H5, null);
    }

    public static MallScope system(String tenantId) {
        return new MallScope(tenantId, null, MallChannel.SYSTEM, null);
    }

    public boolean isAdminPlatform() {
        return channel == MallChannel.ADMIN_PLATFORM;
    }

    public MallScope withMerchantId(long targetMerchantId) {
        return new MallScope(tenantId, Objects.requireNonNull(targetMerchantId), channel, operatorId);
    }
}
