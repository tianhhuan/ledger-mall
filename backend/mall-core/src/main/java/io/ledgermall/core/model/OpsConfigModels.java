package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public final class OpsConfigModels {
    private OpsConfigModels() {}

    public enum OpsSlotType {
        BANNER,
        KINGKONG,
        FEATURED,
        HOT_SEARCH
    }

    public record OpsSlot(
            long id,
            String tenantId,
            OpsSlotType slotType,
            String title,
            String subtitle,
            String imageUrl,
            String linkUrl,
            Long spuId,
            int sortOrder,
            String status,
            Instant startAt,
            Instant endAt,
            long version,
            Instant createdAt,
            Instant updatedAt) {
        public OpsSlot {
            Objects.requireNonNull(tenantId, "tenantId");
            Objects.requireNonNull(slotType, "slotType");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(createdAt, "createdAt");
            Objects.requireNonNull(updatedAt, "updatedAt");
        }
    }

    public record PlatformAgreement(
            long id,
            String tenantId,
            String agreementCode,
            String title,
            String content,
            String versionNo,
            String status,
            Instant publishedAt,
            Instant updatedAt) {
        public PlatformAgreement {
            Objects.requireNonNull(tenantId, "tenantId");
            Objects.requireNonNull(agreementCode, "agreementCode");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(content, "content");
            Objects.requireNonNull(versionNo, "versionNo");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(updatedAt, "updatedAt");
        }
    }
}
